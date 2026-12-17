package com.opendroid.ai.core.cognition

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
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
    val activeModelId: String = "qwen-2.5-0.5b-it-litert",
    val displayName: String = "Qwen 2.5 0.5B-it (LiteRT)",
    val checksumVerified: Boolean = false,
    val lastTtftMs: Long = 0L,
    val lastTotalMs: Long = 0L,
    val lastDecodeTokensPerSec: Double = 0.0,
    val lastPeakPssMb: Double = 0.0,
    val thermalStatusCode: Int = 0,
    val activeAdapterId: String? = null,
    val lastError: String? = null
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
    val sampleOutput: String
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
        val spec = OnDeviceModelRegistry.findById(modelId)
            ?: OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM)
            ?: throw IllegalStateException("No LiteRT-LM model registered.")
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

        val provider = providerOverride ?: liteRTLMProvider.get()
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
            lastError = null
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
            sampleOutput = envelope.displayText
        )
        return envelope to report
    }
}
