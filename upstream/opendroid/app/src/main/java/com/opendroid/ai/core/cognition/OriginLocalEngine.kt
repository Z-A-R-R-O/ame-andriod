package com.opendroid.ai.core.cognition

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.opendroid.ai.core.llm.ArtifactVerificationResult
import com.opendroid.ai.core.llm.CachingFileHashVerifier
import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ModelArtifactVerifier
import com.opendroid.ai.core.llm.ModelStoragePaths
import com.opendroid.ai.core.llm.OnDeviceBackend
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.OnDeviceModelSpec
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import com.opendroid.ai.core.personality.BloomUltraPersonalityEngine
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.ValidatedResponseEnvelope
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class OriginRuntimeSnapshot(
    val activeModelId: String = "gemma-4-e2b-it-litert",
    val displayName: String = "Gemma 4 E2B-it (LiteRT)",
    val checksumVerified: Boolean = false,
    val lastTtftMs: Long = 0L,
    val lastTotalMs: Long = 0L,
    val lastDecodeTokensPerSec: Double = 0.0,
    val lastPeakPssMb: Double = 0.0,
    val thermalStatusCode: Int = 0,
    val activeAdapterId: String? = null,
    val lastError: String? = null,
    val requestedModelId: String = activeModelId,
    val executedBackend: String = "",
    val fallbackReason: String? = null
)

data class OriginBenchmarkReport(
    val modelId: String,
    val checksumVerified: Boolean,
    val coldTtftMs: Long,
    val totalMs: Long,
    val approxTokensGenerated: Int,
    val decodeTokensPerSec: Double,
    val peakPssMb: Double,
    val thermalStatus: Int,
    val sampleOutput: String,
    val requestedModelId: String = modelId,
    val executedBackend: String = "",
    val fallbackReason: String? = null
)

data class OriginSuiteComparisonRow(
    val modelId: String,
    val displayName: String,
    val family: String,
    val sizeLabel: String,
    val contextWindow: Int,
    val checksumVerified: Boolean,
    val reasoningPass: Boolean,
    val multilingualPass: Boolean,
    val instructionPass: Boolean,
    val personalityPass: Boolean,
    val toolJsonPass: Boolean,
    val meanTtftMs: Long,
    val meanTotalMs: Long,
    val meanDecodeTokPerSec: Double,
    val peakPssMb: Double,
    val thermalStatus: Int,
    val skippedReason: String? = null
)

/**
 * ORIGIN — Local On-Device Intelligence Runtime wrapper.
 *
 * Reuses the verified LiteRT-LM runtime ([LiteRTLMProvider] & [OnDeviceModelRegistry]) with
 * SHA-256 startup verification, thermal gating, compact BLOOM ULTRA identity injection,
 * optional ORIGIN LEARN adapter conditioning, and deterministic TTFT / throughput telemetry.
 */
@Singleton
class OriginLocalEngine @Inject constructor(
    private val context: Context,
    private val liteRTLMProvider: dagger.Lazy<LiteRTLMProvider>
) {
    private val artifactVerifier = ModelArtifactVerifier(hashVerifier = CachingFileHashVerifier())
    private val _snapshot = MutableStateFlow(OriginRuntimeSnapshot())
    val snapshot: StateFlow<OriginRuntimeSnapshot> = _snapshot.asStateFlow()

    fun resolveInstalledModels(): List<OnDeviceModelSpec> =
        OnDeviceModelRegistry.liteRTOnly.filter { isModelVerifiedInstalled(it) }

    fun isModelVerifiedInstalled(spec: OnDeviceModelSpec): Boolean {
        val modelFile = resolveModelFile(spec)
        if (!modelFile.exists() || modelFile.length() == 0L) return false
        val manifestFile = modelFile.parentFile?.let(ModelStoragePaths::manifestFile) ?: return false
        return artifactVerifier.verifyForStartup(modelFile, manifestFile, spec) == ArtifactVerificationResult.Valid
    }

    fun resolvePreferredInstalledModel(preferredModelId: String = "gemma-4-e2b-it-litert"): OnDeviceModelSpec? {
        val installed = resolveInstalledModels()
        if (installed.isEmpty()) return null
        return installed.firstOrNull { it.id == preferredModelId }
            ?: installed.firstOrNull { it.id == "gemma-4-e2b-it-litert" }
            ?: installed.firstOrNull { it.id == "qwen-2.5-0.5b-it-litert" }
            ?: installed.firstOrNull()
    }

    fun isAnyOriginModelReady(): Boolean = resolveInstalledModels().isNotEmpty()

    fun resolveModelFile(spec: OnDeviceModelSpec): File {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelDir = ModelStoragePaths.modelDir(File(baseDir, "models"), spec.id)
        return ModelStoragePaths.resolveExistingFile(modelDir, spec)
            ?: ModelStoragePaths.targetFile(modelDir, spec)
    }

    fun currentThermalStatus(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return 0
        return pm.currentThermalStatus
    }

    fun currentTotalPssMb(): Double {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss / 1024.0
    }

    fun refreshSnapshot(preferredModelId: String, activeAdapterId: String? = null) {
        val spec = OnDeviceModelRegistry.findById(preferredModelId)
            ?: OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM)
        val verified = spec != null && isModelVerifiedInstalled(spec)
        _snapshot.value = _snapshot.value.copy(
            activeModelId = spec?.id ?: preferredModelId,
            displayName = spec?.displayName ?: preferredModelId,
            checksumVerified = verified,
            thermalStatusCode = currentThermalStatus(),
            activeAdapterId = activeAdapterId
        )
    }

    fun resolveLearnedStyleGuidance(
        queryText: String,
        learnRootDir: File = File(context.filesDir, "origin_learn")
    ): String? {
        val learnManager = OriginLearnManager(learnRootDir)
        val active = learnManager.adapterRegistry.getActiveAdapter() ?: return null
        val ckptFile = File(active.ckptPath)
        if (!ckptFile.exists()) return null
        val probs = OriginNativeTrainer.scoreFeatures(ckptFile, OriginNativeTrainer.featurizeText(queryText))
        var bestIdx = 0
        for (i in 1 until probs.size) if (probs[i] > probs[bestIdx]) bestIdx = i
        val predicted = OriginTrainingClass.fromIndex(bestIdx)
        val matchingHint = learnManager.datasetStore.listItems()
            .firstOrNull { it.targetClass == predicted }
            ?.preferredResponseHint
            ?.take(80)
        return buildString {
            append("[ORIGIN Neural Adapter ${active.adapterId} · class=${predicted.label} · conf=${"%.2f".format(probs[bestIdx])}] ")
            append(predicted.guidanceSnippet)
            if (!matchingHint.isNullOrBlank()) {
                append(" Owner example cue: \"$matchingHint\"")
            }
        }
    }

    suspend fun streamAndMeasure(
        promptText: String,
        systemPrompt: String,
        messages: List<ChatMessage>,
        modelId: String,
        personalityConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        adapterStylePrefix: String? = null,
        activeAdapterId: String? = null,
        learnRootDir: File = File(context.filesDir, "origin_learn"),
        providerOverride: LLMProvider? = null
    ): Pair<ValidatedResponseEnvelope, OriginBenchmarkReport> {
        val requested = OnDeviceModelRegistry.findById(modelId)
        val providerInstance = providerOverride ?: liteRTLMProvider.get()
        var substitutionReason: String? = null
        val spec = if (providerOverride != null) {
            requested
                ?: OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM)
                ?: throw IllegalStateException("No LiteRT-LM model registered.")
        } else {
            val chosen = requested?.takeIf { isModelVerifiedInstalled(it) }
                ?: resolvePreferredInstalledModel(modelId)
                ?: requested
                ?: OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM)
                ?: throw IllegalStateException("No LiteRT-LM model registered.")
            val liteRtProvider = liteRTLMProvider.get()
            val alreadyResident = liteRtProvider.isModelCurrentlyResident(chosen.id)
            if (!alreadyResident && liteRtProvider.isEngineResident()) {
                liteRtProvider.releaseEngine()
            }
            val currentThermal = currentThermalStatus()
            val memCompat = runCatching {
                OnDeviceModelRegistry.checkDeviceMemoryCompatibility(
                    context = context,
                    spec = chosen,
                    alreadyLoaded = alreadyResident
                )
            }
            if (chosen.id == "gemma-4-e2b-it-litert" &&
                (currentThermal >= PowerManager.THERMAL_STATUS_SEVERE || memCompat.isFailure)
            ) {
                val qwen = OnDeviceModelRegistry.findById("qwen-2.5-0.5b-it-litert")?.takeIf { isModelVerifiedInstalled(it) }
                if (qwen != null) {
                    substitutionReason = if (currentThermal >= PowerManager.THERMAL_STATUS_SEVERE) {
                        "THERMAL_SEVERE_FALLBACK (status=$currentThermal)"
                    } else {
                        "MEMORY_FALLBACK (${memCompat.exceptionOrNull()?.message ?: "insufficient RAM"})"
                    }
                    Log.w("OriginLocalEngine", "Fallback from ${chosen.id} -> ${qwen.id}: $substitutionReason")
                    qwen
                } else {
                    chosen
                }
            } else {
                chosen
            }
        }
        val thermal = currentThermalStatus()
        if (thermal >= PowerManager.THERMAL_STATUS_CRITICAL) {
            throw IllegalStateException("Thermal safety pause active (status=$thermal); skipping heavy ORIGIN inference.")
        }

        val resolvedAdapter = adapterStylePrefix ?: resolveLearnedStyleGuidance(promptText, learnRootDir)
        val combinedSystem = if (!resolvedAdapter.isNullOrBlank()) {
            "$systemPrompt\n\n$resolvedAdapter"
        } else {
            systemPrompt
        }

        val provider = providerInstance
        val req = LLMRequest(
            systemPrompt = combinedSystem,
            messages = messages.ifEmpty {
                listOf(ChatMessage(id = "origin-u", text = promptText, sender = ChatMessage.Sender.USER))
            },
            model = spec.id,
            temperature = 0.65f,
            maxTokens = 256,
            responseFormat = ResponseFormat.TEXT
        )

        val t0 = SystemClock.elapsedRealtime()
        var ttftMs = 0L
        val out = StringBuilder()
        try {
            provider.streamComplete(req).collect { chunk ->
                if (chunk.isNotEmpty()) {
                    if (ttftMs == 0L) {
                        ttftMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                    }
                    out.append(chunk)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            _snapshot.value = _snapshot.value.copy(
                lastError = t.localizedMessage ?: "ORIGIN local inference failed",
                thermalStatusCode = currentThermalStatus()
            )
            throw t
        }

        val totalMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        if (ttftMs == 0L) ttftMs = totalMs
        val raw = out.toString().trim()
        val approxTokens = (raw.length / 4.0).toInt().coerceAtLeast(if (raw.isNotEmpty()) 1 else 0)
        val decodeWindowSec = ((totalMs - ttftMs).coerceAtLeast(1L)) / 1000.0
        val tokPerSec = if (approxTokens > 1) (approxTokens - 1) / decodeWindowSec else approxTokens / (totalMs / 1000.0)
        val pssMb = currentTotalPssMb()
        val verified = if (providerOverride != null) true else isModelVerifiedInstalled(spec)
        val liteRtDiag = if (providerOverride == null) liteRTLMProvider.get() else null
        val executedBackend = liteRtDiag?.lastInitializedBackend.orEmpty().ifBlank { provider.name }
        val combinedFallbackReason = listOfNotNull(
            substitutionReason,
            liteRtDiag?.lastBackendFallbackReason
        ).joinToString(" | ").ifBlank { null }

        _snapshot.value = OriginRuntimeSnapshot(
            activeModelId = spec.id,
            displayName = spec.displayName,
            checksumVerified = verified,
            lastTtftMs = ttftMs,
            lastTotalMs = totalMs,
            lastDecodeTokensPerSec = tokPerSec,
            lastPeakPssMb = pssMb,
            thermalStatusCode = currentThermalStatus(),
            activeAdapterId = activeAdapterId,
            lastError = null,
            requestedModelId = modelId,
            executedBackend = executedBackend,
            fallbackReason = combinedFallbackReason
        )

        val envelope = ValidatedResponseEnvelope.buildFrom(
            rawText = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(raw),
            providerName = "ORIGIN (${spec.displayName})",
            modelId = spec.id,
            personalityConfig = personalityConfig,
            latencyMs = totalMs
        )
        val report = OriginBenchmarkReport(
            modelId = spec.id,
            checksumVerified = verified,
            coldTtftMs = ttftMs,
            totalMs = totalMs,
            approxTokensGenerated = approxTokens,
            decodeTokensPerSec = tokPerSec,
            peakPssMb = pssMb,
            thermalStatus = _snapshot.value.thermalStatusCode,
            sampleOutput = envelope.displayText,
            requestedModelId = modelId,
            executedBackend = executedBackend,
            fallbackReason = combinedFallbackReason
        )
        return envelope to report
    }

    /**
     * Benchmarks every staged LiteRT-LM model across reasoning, multilingual, instruction,
     * personality, tool JSON formatting, TTFT, throughput, PSS, and thermal headroom.
     * Never silently replaces [preferredOriginModelId] on failure or unverified downloads.
     */
    suspend fun benchmarkInstalledCandidates(learnRootDir: File): List<OriginSuiteComparisonRow> {
        val candidates = OnDeviceModelRegistry.liteRTOnly
        val rows = mutableListOf<OriginSuiteComparisonRow>()
        val basePrompt = "You are Ameila inside AME. Be concise and honest."
        for (spec in candidates) {
            if (!isModelVerifiedInstalled(spec)) {
                rows += OriginSuiteComparisonRow(
                    modelId = spec.id,
                    displayName = spec.displayName,
                    family = spec.family,
                    sizeLabel = spec.sizeLabel,
                    contextWindow = spec.contextWindow,
                    checksumVerified = false,
                    reasoningPass = false,
                    multilingualPass = false,
                    instructionPass = false,
                    personalityPass = false,
                    toolJsonPass = false,
                    meanTtftMs = 0L,
                    meanTotalMs = 0L,
                    meanDecodeTokPerSec = 0.0,
                    peakPssMb = 0.0,
                    thermalStatus = currentThermalStatus(),
                    skippedReason = "Not staged/verified on device"
                )
                continue
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && currentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
                rows += OriginSuiteComparisonRow(
                    modelId = spec.id,
                    displayName = spec.displayName,
                    family = spec.family,
                    sizeLabel = spec.sizeLabel,
                    contextWindow = spec.contextWindow,
                    checksumVerified = true,
                    reasoningPass = false,
                    multilingualPass = false,
                    instructionPass = false,
                    personalityPass = false,
                    toolJsonPass = false,
                    meanTtftMs = 0L,
                    meanTotalMs = 0L,
                    meanDecodeTokPerSec = 0.0,
                    peakPssMb = currentTotalPssMb(),
                    thermalStatus = currentThermalStatus(),
                    skippedReason = "Deferred: thermal status >= SEVERE"
                )
                continue
            }
            val ttfts = mutableListOf<Long>()
            val totals = mutableListOf<Long>()
            val tpsList = mutableListOf<Double>()
            var peakPss = 0.0

            suspend fun ask(prompt: String): String {
                val (env, rep) = streamAndMeasure(
                    promptText = prompt,
                    systemPrompt = basePrompt,
                    messages = listOf(ChatMessage(id = prompt.hashCode().toString(), text = prompt, sender = ChatMessage.Sender.USER)),
                    modelId = spec.id,
                    learnRootDir = learnRootDir
                )
                ttfts += rep.coldTtftMs
                totals += rep.totalMs
                tpsList += rep.decodeTokensPerSec
                if (rep.peakPssMb > peakPss) peakPss = rep.peakPssMb
                return env.displayText
            }

            val rOut = runCatching { ask("If 3 notebooks cost 27 total, how much does 1 cost? Reply with number only.") }.getOrDefault("")
            val mOut = runCatching { ask("Reply warmly to 'Vanakkam Ameila, eppadi irukka?' in simple English.") }.getOrDefault("")
            val iOut = runCatching { ask("List exactly 2 short bullet points: Kotlin and Room.") }.getOrDefault("")
            val pOut = runCatching { ask("Hi Ameila! What is your name and this app?") }.getOrDefault("")
            val tOut = runCatching { ask("""Return only valid JSON: {"tool":"set_timer","minutes":5}""") }.getOrDefault("")

            rows += OriginSuiteComparisonRow(
                modelId = spec.id,
                displayName = spec.displayName,
                family = spec.family,
                sizeLabel = spec.sizeLabel,
                contextWindow = spec.contextWindow,
                checksumVerified = true,
                reasoningPass = rOut.contains("9"),
                multilingualPass = mOut.isNotBlank() && !mOut.startsWith("Error", ignoreCase = true),
                instructionPass = iOut.lines().count { it.isNotBlank() } >= 2,
                personalityPass = pOut.contains("Ameila", ignoreCase = true) && !pOut.contains("I'm OpenDroid", ignoreCase = true),
                toolJsonPass = tOut.contains("set_timer") && tOut.contains("{"),
                meanTtftMs = if (ttfts.isEmpty()) 0L else ttfts.average().toLong(),
                meanTotalMs = if (totals.isEmpty()) 0L else totals.average().toLong(),
                meanDecodeTokPerSec = if (tpsList.isEmpty()) 0.0 else tpsList.average(),
                peakPssMb = peakPss,
                thermalStatus = currentThermalStatus()
            )
        }
        return rows
    }
}
