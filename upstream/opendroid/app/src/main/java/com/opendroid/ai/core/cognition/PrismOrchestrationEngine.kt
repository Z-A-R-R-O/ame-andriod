package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.personality.EmotionalContextEstimate
import com.opendroid.ai.core.personality.ValidatedResponseEnvelope
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class PrismCandidateOutcome(
    val connectionId: String,
    val providerName: String,
    val modelId: String,
    val latencyMs: Long,
    val content: String = "",
    val tokensUsed: Int = 0,
    val succeeded: Boolean = false,
    val failureReason: String? = null,
    val cancelledByRace: Boolean = false,
    val privacyTier: PrivacyTier = PrivacyTier.CLOUD_MANAGED
)

data class PrismOrchestrationResult(
    val envelope: ValidatedResponseEnvelope,
    val modeUsed: ModelExecutionMode,
    val winningConnectionId: String,
    val attributionSummary: String,
    val outcomes: List<PrismCandidateOutcome>,
    val totalElapsedMs: Long,
    val usedFailover: Boolean = false
)

fun interface PrismProviderLookup {
    fun resolveProvider(providerName: String): LLMProvider
}

/**
 * PRISM ULTRA — Parallel, Council, Race, Hybrid, Local-Only, and Failover Orchestration Engine.
 *
 * Enforces:
 * - Zero consequential device tool execution inside candidate branches (tool execution stays centralized
 *   with SENTINEL/NEXUS after convergence).
 * - Strict LOCAL_ONLY / STRICT_LOCAL isolation (zero cloud leakage even under errors).
 * - Structured cancellation on winner selection (RACE) or budget/timeout expiration.
 * - Convergence of all winning outputs through BLOOM ULTRA [ValidatedResponseEnvelope].
 */
@Singleton
class PrismOrchestrationEngine private constructor(
    private val providerLookup: PrismProviderLookup
) {
    @Inject
    constructor(providerFactory: LLMProviderFactory) : this(
        PrismProviderLookup { name -> providerFactory.getProviderByName(name) }
    )

    internal constructor(testLookup: (String) -> LLMProvider) : this(
        PrismProviderLookup { name -> testLookup(name) }
    )

    private val _lastOrchestration = MutableStateFlow<PrismOrchestrationResult?>(null)
    val lastOrchestration: StateFlow<PrismOrchestrationResult?> = _lastOrchestration.asStateFlow()

    private val _providerSpendUsd = MutableStateFlow<Map<String, Double>>(emptyMap())
    val providerSpendUsd: StateFlow<Map<String, Double>> = _providerSpendUsd.asStateFlow()

    val sideEffectGuard = ExecutionSideEffectGuard()

    /**
     * Streams tokens from single-winner modes ([ModelExecutionMode.MANUAL], [ModelExecutionMode.SMART_AUTO],
     * [ModelExecutionMode.LOCAL_ONLY], [ModelExecutionMode.FAILOVER]) so FLOW clause synthesis begins on
     * the very first token instead of buffering the full completion.
     */
    suspend fun orchestrateStreamingTurn(
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        category: CognitiveCategory = CognitiveCategory.CASUAL_CONVERSATION,
        privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD,
        isNetworkConnected: Boolean = true,
        emotionalContext: EmotionalContextEstimate? = null,
        temperature: Float = 0.7f,
        maxTokens: Int = 512,
        thinkingBudget: Int? = null,
        catalogOverride: List<ProviderConnectionSpec>? = null,
        onChunk: suspend (String) -> Unit
    ): PrismOrchestrationResult {
        val effectiveMode = if (privacyRequirement != PrivacyRequirement.STANDARD) {
            ModelExecutionMode.LOCAL_ONLY
        } else {
            config.modelExecutionMode
        }
        if (effectiveMode in setOf(ModelExecutionMode.RACE, ModelExecutionMode.COUNCIL, ModelExecutionMode.PARALLEL, ModelExecutionMode.HYBRID)) {
            val full = orchestrateTurn(
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                category = category,
                privacyRequirement = privacyRequirement,
                isNetworkConnected = isNetworkConnected,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                catalogOverride = catalogOverride
            )
            onChunk(full.envelope.displayText)
            return full
        }

        val tStart = System.nanoTime()
        val catalog = catalogOverride ?: PrismModelHub.buildCatalog(config)
        val candidates = PrismModelHub.selectCandidatesForTurn(
            config = config.copy(modelExecutionMode = effectiveMode),
            category = category,
            privacyRequirement = privacyRequirement,
            isNetworkConnected = isNetworkConnected,
            catalog = catalog
        )
        require(candidates.isNotEmpty()) {
            "No eligible providers available for streaming mode=${effectiveMode.name}."
        }
        val outcomes = mutableListOf<PrismCandidateOutcome>()
        val targets = if (effectiveMode == ModelExecutionMode.FAILOVER) candidates else listOf(candidates.first())

        for ((idx, spec) in targets.withIndex()) {
            val t0 = System.nanoTime()
            val buf = StringBuilder()
            val attempt = runCatching {
                val provider = providerLookup.resolveProvider(spec.providerName)
                provider.streamComplete(
                    LLMRequest(
                        systemPrompt = systemPrompt,
                        messages = messages,
                        model = spec.defaultModelId.ifBlank { null },
                        temperature = temperature,
                        maxTokens = maxTokens,
                        responseFormat = ResponseFormat.TEXT,
                        thinkingBudget = thinkingBudget
                    )
                ).collect { rawChunk ->
                    val chunk = CognitiveTextSanitizer.stripHiddenReasoning(rawChunk)
                    if (chunk.isNotEmpty()) {
                        buf.append(chunk)
                        onChunk(chunk)
                    }
                }
            }
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            val clean = buf.toString().trim()
            val failedErr = attempt.exceptionOrNull()
            if (failedErr is CancellationException) throw failedErr
            val succeeded = failedErr == null && isAcceptableResponse(clean)
            outcomes += PrismCandidateOutcome(
                connectionId = spec.id,
                providerName = spec.providerName,
                modelId = spec.defaultModelId,
                latencyMs = elapsedMs,
                content = clean,
                tokensUsed = clean.length / 4,
                succeeded = succeeded,
                failureReason = failedErr?.localizedMessage ?: if (!succeeded) "Blank/invalid stream" else null,
                privacyTier = spec.privacyTier
            )
            if (succeeded) {
                recordProviderUsage(spec)
                val env = ValidatedResponseEnvelope.buildFrom(
                    rawText = clean,
                    providerName = spec.providerName,
                    modelId = spec.defaultModelId,
                    emotionalContext = emotionalContext,
                    personalityConfig = config.personalityProfile,
                    latencyMs = elapsedMs,
                    tokensUsed = clean.length / 4,
                    usedFallback = idx > 0
                )
                val attr = if (idx > 0) {
                    "${effectiveMode.label}: ${spec.providerName} (${spec.defaultModelId}) after failover"
                } else {
                    "${effectiveMode.label}: ${spec.providerName} (${spec.defaultModelId})"
                }
                val totalMs = ((System.nanoTime() - tStart) / 1_000_000L).coerceAtLeast(1L)
                val finalized = PrismOrchestrationResult(
                    envelope = env,
                    modeUsed = effectiveMode,
                    winningConnectionId = spec.id,
                    attributionSummary = attr,
                    outcomes = outcomes,
                    totalElapsedMs = totalMs,
                    usedFailover = idx > 0
                )
                _lastOrchestration.value = finalized
                return finalized
            }
            // SYNCHRONY/CONVERGENCE safety: once partial text was already emitted to TTS/UI,
            // never invoke a backup provider from scratch (which would repeat or contradict spoken output).
            if (clean.isNotEmpty()) {
                val partialErr = failedErr?.localizedMessage ?: "mid-stream interruption"
                throw IllegalStateException("PRISM streaming ${effectiveMode.label} halted mid-stream after partial output from ${spec.providerName}: $partialErr")
            }
        }
        val errs = outcomes.joinToString("; ") { "${it.providerName}: ${it.failureReason ?: "failed"}" }
        throw IllegalStateException("PRISM streaming ${effectiveMode.label} failed: $errs")
    }

    private fun recordProviderUsage(spec: ProviderConnectionSpec) {
        if (spec.estimatedCostPerTurnUsd <= 0.0) return
        val cur = _providerSpendUsd.value.toMutableMap()
        cur[spec.providerName] = (cur[spec.providerName] ?: 0.0) + spec.estimatedCostPerTurnUsd
        _providerSpendUsd.value = cur
    }

    suspend fun orchestrateTurn(
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        category: CognitiveCategory = CognitiveCategory.CASUAL_CONVERSATION,
        privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD,
        isNetworkConnected: Boolean = true,
        emotionalContext: EmotionalContextEstimate? = null,
        temperature: Float = 0.7f,
        maxTokens: Int = 512,
        thinkingBudget: Int? = null,
        candidateTimeoutMs: Long = 18_000L,
        catalogOverride: List<ProviderConnectionSpec>? = null
    ): PrismOrchestrationResult {
        val tStart = System.nanoTime()
        val effectiveMode = if (privacyRequirement != PrivacyRequirement.STANDARD) {
            ModelExecutionMode.LOCAL_ONLY
        } else {
            config.modelExecutionMode
        }

        val catalog = catalogOverride ?: PrismModelHub.buildCatalog(config)
        val candidates = PrismModelHub.selectCandidatesForTurn(
            config = config.copy(modelExecutionMode = effectiveMode),
            category = category,
            privacyRequirement = privacyRequirement,
            isNetworkConnected = isNetworkConnected,
            catalog = catalog
        )
        require(candidates.isNotEmpty()) {
            "No eligible providers available for mode=${effectiveMode.name} (offline=${!isNetworkConnected}, privacy=${privacyRequirement.name})."
        }

        val result = when (effectiveMode) {
            ModelExecutionMode.MANUAL,
            ModelExecutionMode.SMART_AUTO,
            ModelExecutionMode.LOCAL_ONLY -> executeSingleOrSequential(
                candidates = candidates,
                mode = effectiveMode,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                timeoutMs = candidateTimeoutMs,
                allowFallbackChain = false
            )
            ModelExecutionMode.FAILOVER -> executeSingleOrSequential(
                candidates = candidates,
                mode = effectiveMode,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                timeoutMs = candidateTimeoutMs,
                allowFallbackChain = true
            )
            ModelExecutionMode.RACE -> executeRace(
                candidates = candidates,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                timeoutMs = candidateTimeoutMs
            )
            ModelExecutionMode.COUNCIL,
            ModelExecutionMode.PARALLEL,
            ModelExecutionMode.HYBRID -> executeCouncilOrHybrid(
                candidates = candidates,
                mode = effectiveMode,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                timeoutMs = candidateTimeoutMs
            )
        }

        val totalMs = ((System.nanoTime() - tStart) / 1_000_000L).coerceAtLeast(0L)
        val finalized = result.copy(totalElapsedMs = totalMs)
        _lastOrchestration.value = finalized
        return finalized
    }

    private suspend fun executeSingleOrSequential(
        candidates: List<ProviderConnectionSpec>,
        mode: ModelExecutionMode,
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        emotionalContext: EmotionalContextEstimate?,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        timeoutMs: Long,
        allowFallbackChain: Boolean
    ): PrismOrchestrationResult {
        val outcomes = mutableListOf<PrismCandidateOutcome>()
        val targets = if (allowFallbackChain) candidates else listOf(candidates.first())

        for ((idx, spec) in targets.withIndex()) {
            val outcome = invokeCandidate(
                spec = spec,
                systemPrompt = systemPrompt,
                messages = messages,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                timeoutMs = timeoutMs
            )
            outcomes += outcome
            if (outcome.succeeded && isAcceptableResponse(outcome.content)) {
                val env = ValidatedResponseEnvelope.buildFrom(
                    rawText = outcome.content,
                    providerName = outcome.providerName,
                    modelId = outcome.modelId,
                    emotionalContext = emotionalContext,
                    personalityConfig = config.personalityProfile,
                    latencyMs = outcome.latencyMs,
                    tokensUsed = outcome.tokensUsed,
                    usedFallback = idx > 0
                )
                val attr = if (idx > 0) {
                    "${mode.label}: ${outcome.providerName} (${outcome.modelId}) after failover"
                } else {
                    "${mode.label}: ${outcome.providerName} (${outcome.modelId})"
                }
                return PrismOrchestrationResult(
                    envelope = env,
                    modeUsed = mode,
                    winningConnectionId = outcome.connectionId,
                    attributionSummary = attr,
                    outcomes = outcomes,
                    totalElapsedMs = outcome.latencyMs,
                    usedFailover = idx > 0
                )
            }
        }
        val errors = outcomes.joinToString("; ") { "${it.providerName}: ${it.failureReason ?: "empty response"}" }
        throw IllegalStateException("PRISM ${mode.label} failed: $errors")
    }

    private suspend fun executeRace(
        candidates: List<ProviderConnectionSpec>,
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        emotionalContext: EmotionalContextEstimate?,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        timeoutMs: Long
    ): PrismOrchestrationResult = coroutineScope {
        val winner = CompletableDeferred<PrismCandidateOutcome>()
        val outcomesById = java.util.concurrent.ConcurrentHashMap<String, PrismCandidateOutcome>()
        val remaining = java.util.concurrent.atomic.AtomicInteger(candidates.size)

        val jobs = candidates.map { spec ->
            launch {
                val outcome = try {
                    invokeCandidate(
                        spec = spec,
                        systemPrompt = systemPrompt,
                        messages = messages,
                        temperature = temperature,
                        maxTokens = maxTokens,
                        thinkingBudget = thinkingBudget,
                        timeoutMs = timeoutMs
                    )
                } catch (c: CancellationException) {
                    PrismCandidateOutcome(
                        connectionId = spec.id,
                        providerName = spec.providerName,
                        modelId = spec.defaultModelId,
                        latencyMs = 0L,
                        succeeded = false,
                        cancelledByRace = true,
                        failureReason = "Cancelled after faster valid response won",
                        privacyTier = spec.privacyTier
                    )
                }
                outcomesById[spec.id] = outcome
                if (outcome.succeeded && isAcceptableResponse(outcome.content)) {
                    winner.complete(outcome)
                } else if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                    winner.completeExceptionally(
                        IllegalStateException("All ${candidates.size} race candidates failed or returned empty responses.")
                    )
                }
            }
        }

        val winOutcome = try {
            winner.await()
        } finally {
            jobs.forEach { if (it.isActive) it.cancel() }
        }

        val env = ValidatedResponseEnvelope.buildFrom(
            rawText = winOutcome.content,
            providerName = winOutcome.providerName,
            modelId = winOutcome.modelId,
            emotionalContext = emotionalContext,
            personalityConfig = config.personalityProfile,
            latencyMs = winOutcome.latencyMs,
            tokensUsed = winOutcome.tokensUsed,
            usedFallback = false
        )
        val orderedOutcomes = candidates.map { spec ->
            outcomesById[spec.id] ?: PrismCandidateOutcome(
                connectionId = spec.id,
                providerName = spec.providerName,
                modelId = spec.defaultModelId,
                latencyMs = 0L,
                succeeded = false,
                cancelledByRace = true,
                privacyTier = spec.privacyTier
            )
        }
        PrismOrchestrationResult(
            envelope = env,
            modeUsed = ModelExecutionMode.RACE,
            winningConnectionId = winOutcome.connectionId,
            attributionSummary = "Race winner: ${winOutcome.providerName} (${winOutcome.modelId}) in ${winOutcome.latencyMs}ms",
            outcomes = orderedOutcomes,
            totalElapsedMs = winOutcome.latencyMs
        )
    }

    private suspend fun executeCouncilOrHybrid(
        candidates: List<ProviderConnectionSpec>,
        mode: ModelExecutionMode,
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        emotionalContext: EmotionalContextEstimate?,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        timeoutMs: Long
    ): PrismOrchestrationResult = coroutineScope {
        // Explicit read-only note so parallel candidates propose reasoning without firing device side-effects
        val councilPrompt = "$systemPrompt\n\n[PRISM ${mode.name} Read-Only Rule]: Provide your clearest direct reasoning/answer; do not claim executed device actions."
        val outcomes = candidates.map { spec ->
            async {
                invokeCandidate(
                    spec = spec,
                    systemPrompt = councilPrompt,
                    messages = messages,
                    temperature = temperature,
                    maxTokens = maxTokens,
                    thinkingBudget = thinkingBudget,
                    timeoutMs = timeoutMs
                )
            }
        }.awaitAll()

        val valid = outcomes.filter { it.succeeded && isAcceptableResponse(it.content) }
        if (valid.isEmpty()) {
            val errs = outcomes.joinToString("; ") { "${it.providerName}: ${it.failureReason ?: "invalid"}" }
            throw IllegalStateException("PRISM ${mode.label} produced no valid candidates: $errs")
        }

        // Evidence/quality scoring — does NOT blindly use raw vote majority if a clear well-formed answer leads.
        val scoredWinner = valid.maxBy { candidate -> scoreEvidenceQuality(candidate, mode) }
        val attribution = if (valid.size == 1) {
            "${mode.label}: ${scoredWinner.providerName} (${scoredWinner.modelId})"
        } else {
            val participants = valid.joinToString(", ") { "${it.providerName} (${it.latencyMs}ms)" }
            "${mode.label} [${valid.size}/${outcomes.size}]: led by ${scoredWinner.providerName} · reviewed [$participants]"
        }

        val env = ValidatedResponseEnvelope.buildFrom(
            rawText = scoredWinner.content,
            providerName = scoredWinner.providerName,
            modelId = scoredWinner.modelId,
            emotionalContext = emotionalContext,
            personalityConfig = config.personalityProfile,
            latencyMs = scoredWinner.latencyMs,
            tokensUsed = valid.sumOf { it.tokensUsed },
            usedFallback = false
        )

        PrismOrchestrationResult(
            envelope = env,
            modeUsed = mode,
            winningConnectionId = scoredWinner.connectionId,
            attributionSummary = attribution,
            outcomes = outcomes,
            totalElapsedMs = outcomes.maxOf { it.latencyMs }
        )
    }

    private suspend fun invokeCandidate(
        spec: ProviderConnectionSpec,
        systemPrompt: String,
        messages: List<ChatMessage>,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        timeoutMs: Long
    ): PrismCandidateOutcome {
        val t0 = System.nanoTime()
        return try {
            val provider = providerLookup.resolveProvider(spec.providerName)
            val response = withTimeoutOrNull(timeoutMs) {
                provider.complete(
                    LLMRequest(
                        systemPrompt = systemPrompt,
                        messages = messages,
                        model = spec.defaultModelId.ifBlank { null },
                        temperature = temperature,
                        maxTokens = maxTokens,
                        responseFormat = ResponseFormat.TEXT,
                        thinkingBudget = thinkingBudget
                    )
                )
            } ?: throw IllegalStateException("Timed out after ${timeoutMs}ms")
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            val clean = CognitiveTextSanitizer.stripHiddenReasoning(response.content).trim()
            PrismCandidateOutcome(
                connectionId = spec.id,
                providerName = spec.providerName,
                modelId = response.model.ifBlank { spec.defaultModelId },
                latencyMs = elapsedMs,
                content = clean,
                tokensUsed = response.tokensUsed,
                succeeded = clean.isNotBlank(),
                failureReason = if (clean.isBlank()) "Blank output after sanitization" else null,
                privacyTier = spec.privacyTier
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            PrismCandidateOutcome(
                connectionId = spec.id,
                providerName = spec.providerName,
                modelId = spec.defaultModelId,
                latencyMs = elapsedMs,
                succeeded = false,
                failureReason = t.localizedMessage ?: t::class.simpleName,
                privacyTier = spec.privacyTier
            )
        }
    }

    internal fun isAcceptableResponse(text: String): Boolean {
        val t = text.trim()
        if (t.length < 2) return false
        val lower = t.lowercase()
        if (lower.startsWith("error streaming") || lower.startsWith("exception:")) return false
        return true
    }

    internal fun scoreEvidenceQuality(candidate: PrismCandidateOutcome, mode: ModelExecutionMode): Int {
        var score = 0
        val txt = candidate.content.trim()
        if (txt.length >= 24) score += 20
        if (!txt.contains("OpenDroid", ignoreCase = true) && !txt.contains("As an AI", ignoreCase = true)) score += 15
        if (!txt.contains("I don't know", ignoreCase = true) && !txt.contains("unable to verify", ignoreCase = true)) score += 10
        if (mode == ModelExecutionMode.HYBRID && candidate.privacyTier == PrivacyTier.CLOUD_MANAGED) score += 12
        if (candidate.latencyMs in 1..2500) score += 8
        score += (txt.length / 80).coerceAtMost(10)
        return score
    }
}
