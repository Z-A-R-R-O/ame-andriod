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
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
        firstTokenTimeoutMs: Long = 6_500L,
        catalogOverride: List<ProviderConnectionSpec>? = null,
        onChunk: suspend (String) -> Unit
    ): PrismOrchestrationResult {
        val effectiveMode = if (privacyRequirement != PrivacyRequirement.STANDARD) {
            ModelExecutionMode.LOCAL_ONLY
        } else {
            config.modelExecutionMode
        }
        if (effectiveMode == ModelExecutionMode.COUNCIL) {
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
        if (effectiveMode == ModelExecutionMode.RACE) {
            return executeStreamingRace(
                candidates = candidates,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                firstTokenTimeoutMs = firstTokenTimeoutMs,
                tStart = tStart,
                onChunk = onChunk
            )
        }
        if (effectiveMode == ModelExecutionMode.HYBRID || effectiveMode == ModelExecutionMode.PARALLEL) {
            return executeStreamingHybridOrParallel(
                candidates = candidates,
                mode = effectiveMode,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = maxTokens,
                thinkingBudget = thinkingBudget,
                firstTokenTimeoutMs = firstTokenTimeoutMs,
                tStart = tStart,
                onChunk = onChunk
            )
        }
        val outcomes = mutableListOf<PrismCandidateOutcome>()
        val targets = if (effectiveMode == ModelExecutionMode.FAILOVER) candidates else listOf(candidates.first())

        val targetThinking = if (effectiveMode == ModelExecutionMode.DEEP) {
            thinkingBudget ?: 2048
        } else {
            thinkingBudget
        }
        val targetMaxTokens = if (effectiveMode == ModelExecutionMode.DEEP) {
            maxOf(maxTokens, 1024)
        } else {
            maxTokens
        }
        for ((idx, spec) in targets.withIndex()) {
            val t0 = System.nanoTime()
            val buf = StringBuilder()
            val hasRemainingBackup = idx + 1 < targets.size
            val attempt = runCatching {
                collectWithFirstTokenTimeout(
                    stream = providerLookup.resolveProvider(spec.providerName).streamComplete(
                        LLMRequest(
                            systemPrompt = systemPrompt,
                            messages = messages,
                            model = spec.defaultModelId.ifBlank { null },
                            temperature = temperature,
                            maxTokens = targetMaxTokens,
                            responseFormat = ResponseFormat.TEXT,
                            thinkingBudget = targetThinking
                        )
                    ),
                    firstTokenTimeoutMs = if (hasRemainingBackup) firstTokenTimeoutMs else 0L
                ) { rawChunk ->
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

    private suspend fun executeStreamingRace(
        candidates: List<ProviderConnectionSpec>,
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        emotionalContext: EmotionalContextEstimate?,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        firstTokenTimeoutMs: Long,
        tStart: Long,
        onChunk: suspend (String) -> Unit
    ): PrismOrchestrationResult = coroutineScope {
        val claimedWinner = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val winnerOutcome = CompletableDeferred<PrismCandidateOutcome>()
        val outcomesById = java.util.concurrent.ConcurrentHashMap<String, PrismCandidateOutcome>()
        val remaining = java.util.concurrent.atomic.AtomicInteger(candidates.size)
        val chunkMutex = kotlinx.coroutines.sync.Mutex()

        val jobs = candidates.map { spec ->
            launch {
                val t0 = System.nanoTime()
                val buf = StringBuilder()
                val attempt = runCatching {
                    val provider = providerLookup.resolveProvider(spec.providerName)
                    collectWithFirstTokenTimeout(
                        stream = provider.streamComplete(
                            LLMRequest(
                                systemPrompt = systemPrompt,
                                messages = messages,
                                model = spec.defaultModelId.ifBlank { null },
                                temperature = temperature,
                                maxTokens = maxTokens,
                                responseFormat = ResponseFormat.TEXT,
                                thinkingBudget = thinkingBudget
                            )
                        ),
                        firstTokenTimeoutMs = firstTokenTimeoutMs
                    ) { rawChunk ->
                        val chunk = CognitiveTextSanitizer.stripHiddenReasoning(rawChunk)
                        if (chunk.isEmpty()) return@collectWithFirstTokenTimeout
                        val owner = claimedWinner.get()
                        if (owner != null && owner != spec.id) {
                            throw CancellationException("Race stream already won by $owner")
                        }
                        chunkMutex.withLock {
                            val currentOwner = claimedWinner.get()
                            if (currentOwner == null) {
                                claimedWinner.set(spec.id)
                            } else if (currentOwner != spec.id) {
                                throw CancellationException("Race stream already won by $currentOwner")
                            }
                            buf.append(chunk)
                            onChunk(chunk)
                        }
                    }
                }
                val err = attempt.exceptionOrNull()
                if (err is CancellationException && claimedWinner.get() != spec.id) {
                    outcomesById[spec.id] = PrismCandidateOutcome(
                        connectionId = spec.id,
                        providerName = spec.providerName,
                        modelId = spec.defaultModelId,
                        latencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L),
                        succeeded = false,
                        cancelledByRace = true,
                        failureReason = "Cancelled after faster valid stream claimed",
                        privacyTier = spec.privacyTier
                    )
                    if (remaining.decrementAndGet() == 0 && !winnerOutcome.isCompleted) {
                        winnerOutcome.completeExceptionally(IllegalStateException("All streaming race candidates failed."))
                    }
                    return@launch
                }
                if (err is CancellationException) throw err
                val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                val clean = buf.toString().trim()
                val ok = err == null && isAcceptableResponse(clean)
                val outcome = PrismCandidateOutcome(
                    connectionId = spec.id,
                    providerName = spec.providerName,
                    modelId = spec.defaultModelId,
                    latencyMs = elapsedMs,
                    content = clean,
                    tokensUsed = clean.length / 4,
                    succeeded = ok,
                    failureReason = err?.localizedMessage ?: if (!ok) "Blank/invalid stream" else null,
                    privacyTier = spec.privacyTier
                )
                outcomesById[spec.id] = outcome
                if (ok && claimedWinner.get() == spec.id) {
                    winnerOutcome.complete(outcome)
                } else if (claimedWinner.get() == spec.id) {
                    winnerOutcome.completeExceptionally(
                        IllegalStateException("PRISM streaming Race halted mid-stream: ${outcome.failureReason}")
                    )
                } else if (remaining.decrementAndGet() == 0 && !winnerOutcome.isCompleted) {
                    winnerOutcome.completeExceptionally(IllegalStateException("All streaming race candidates failed."))
                }
            }
        }

        val win = try {
            winnerOutcome.await()
        } finally {
            jobs.forEach { if (it.isActive) it.cancel() }
        }
        recordProviderUsage(candidates.first { it.id == win.connectionId })
        val env = ValidatedResponseEnvelope.buildFrom(
            rawText = win.content,
            providerName = win.providerName,
            modelId = win.modelId,
            emotionalContext = emotionalContext,
            personalityConfig = config.personalityProfile,
            latencyMs = win.latencyMs,
            tokensUsed = win.tokensUsed,
            usedFallback = false
        )
        val totalMs = ((System.nanoTime() - tStart) / 1_000_000L).coerceAtLeast(1L)
        val ordered = candidates.map { spec ->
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
        val finalized = PrismOrchestrationResult(
            envelope = env,
            modeUsed = ModelExecutionMode.RACE,
            winningConnectionId = win.connectionId,
            attributionSummary = "Race stream winner: ${win.providerName} (${win.modelId}) in ${win.latencyMs}ms",
            outcomes = ordered,
            totalElapsedMs = totalMs
        )
        _lastOrchestration.value = finalized
        finalized
    }

    private suspend fun executeStreamingHybridOrParallel(
        candidates: List<ProviderConnectionSpec>,
        mode: ModelExecutionMode,
        config: LLMConfig,
        systemPrompt: String,
        messages: List<ChatMessage>,
        emotionalContext: EmotionalContextEstimate?,
        temperature: Float,
        maxTokens: Int,
        thinkingBudget: Int?,
        firstTokenTimeoutMs: Long,
        tStart: Long,
        onChunk: suspend (String) -> Unit
    ): PrismOrchestrationResult = coroutineScope {
        // Prioritize the fastest cloud streaming candidate as primary live responder while
        // secondary local/peer review stays non-blocking on first-audio onset.
        val prioritized = candidates.sortedBy { if (it.privacyTier == PrivacyTier.LOCAL_PRIVATE) 1 else 0 }
        val lead = prioritized.first()
        val outcomes = mutableListOf<PrismCandidateOutcome>()
        var emittedPrimary = false
        val leadBuf = StringBuilder()
        val tLead0 = System.nanoTime()
        val hasBackup = prioritized.size > 1

        val leadAttempt = runCatching {
            val provider = providerLookup.resolveProvider(lead.providerName)
            collectWithFirstTokenTimeout(
                stream = provider.streamComplete(
                    LLMRequest(
                        systemPrompt = systemPrompt,
                        messages = messages,
                        model = lead.defaultModelId.ifBlank { null },
                        temperature = temperature,
                        maxTokens = maxTokens,
                        responseFormat = ResponseFormat.TEXT,
                        thinkingBudget = thinkingBudget
                    )
                ),
                firstTokenTimeoutMs = if (hasBackup) firstTokenTimeoutMs else 0L
            ) { rawChunk ->
                val chunk = CognitiveTextSanitizer.stripHiddenReasoning(rawChunk)
                if (chunk.isNotEmpty()) {
                    emittedPrimary = true
                    leadBuf.append(chunk)
                    onChunk(chunk)
                }
            }
        }
        val leadMs = ((System.nanoTime() - tLead0) / 1_000_000L).coerceAtLeast(1L)
        val leadErr = leadAttempt.exceptionOrNull()
        if (leadErr is CancellationException) throw leadErr
        val leadClean = leadBuf.toString().trim()
        val leadOk = leadErr == null && isAcceptableResponse(leadClean)
        outcomes += PrismCandidateOutcome(
            connectionId = lead.id,
            providerName = lead.providerName,
            modelId = lead.defaultModelId,
            latencyMs = leadMs,
            content = leadClean,
            tokensUsed = leadClean.length / 4,
            succeeded = leadOk,
            failureReason = leadErr?.localizedMessage ?: if (!leadOk) "Blank stream" else null,
            privacyTier = lead.privacyTier
        )
        if (leadOk) {
            recordProviderUsage(lead)
            val env = ValidatedResponseEnvelope.buildFrom(
                rawText = leadClean,
                providerName = lead.providerName,
                modelId = lead.modelIdOrDefault(),
                emotionalContext = emotionalContext,
                personalityConfig = config.personalityProfile,
                latencyMs = leadMs,
                tokensUsed = leadClean.length / 4,
                usedFallback = false
            )
            val totalMs = ((System.nanoTime() - tStart) / 1_000_000L).coerceAtLeast(1L)
            val finalized = PrismOrchestrationResult(
                envelope = env,
                modeUsed = mode,
                winningConnectionId = lead.id,
                attributionSummary = "${mode.label} stream: ${lead.providerName} (${lead.defaultModelId}) in ${leadMs}ms",
                outcomes = outcomes,
                totalElapsedMs = totalMs
            )
            _lastOrchestration.value = finalized
            return@coroutineScope finalized
        }
        if (emittedPrimary) {
            throw IllegalStateException("PRISM streaming ${mode.label} halted mid-stream after partial output: ${leadErr?.localizedMessage}")
        }
        // Failover cleanly to remaining candidate stream if lead produced 0 chunks
        for ((idx, backup) in prioritized.drop(1).withIndex()) {
            val tB0 = System.nanoTime()
            val bBuf = StringBuilder()
            var emittedBackup = false
            val backupHasNext = idx + 1 < prioritized.drop(1).size
            val bAttempt = runCatching {
                collectWithFirstTokenTimeout(
                    stream = providerLookup.resolveProvider(backup.providerName).streamComplete(
                        LLMRequest(
                            systemPrompt = systemPrompt,
                            messages = messages,
                            model = backup.defaultModelId.ifBlank { null },
                            temperature = temperature,
                            maxTokens = maxTokens,
                            responseFormat = ResponseFormat.TEXT,
                            thinkingBudget = thinkingBudget
                        )
                    ),
                    firstTokenTimeoutMs = if (backupHasNext) firstTokenTimeoutMs else 0L
                ) { rawChunk ->
                    val chunk = CognitiveTextSanitizer.stripHiddenReasoning(rawChunk)
                    if (chunk.isNotEmpty()) {
                        emittedBackup = true
                        bBuf.append(chunk)
                        onChunk(chunk)
                    }
                }
            }
            val bErr = bAttempt.exceptionOrNull()
            if (bErr is CancellationException) throw bErr
            if (!bOkOrNull(bErr, bBuf) && emittedBackup) {
                throw IllegalStateException("PRISM streaming ${mode.label} backup halted mid-stream after partial output: ${bErr?.localizedMessage}")
            }
            val bMs = ((System.nanoTime() - tB0) / 1_000_000L).coerceAtLeast(1L)
            val bClean = bBuf.toString().trim()
            val bOk = bErr == null && isAcceptableResponse(bClean)
            outcomes += PrismCandidateOutcome(
                connectionId = backup.id,
                providerName = backup.providerName,
                modelId = backup.defaultModelId,
                latencyMs = bMs,
                content = bClean,
                tokensUsed = bClean.length / 4,
                succeeded = bOk,
                failureReason = bErr?.localizedMessage,
                privacyTier = backup.privacyTier
            )
            if (bOk) {
                recordProviderUsage(backup)
                val env = ValidatedResponseEnvelope.buildFrom(
                    rawText = bClean,
                    providerName = backup.providerName,
                    modelId = backup.defaultModelId,
                    emotionalContext = emotionalContext,
                    personalityConfig = config.personalityProfile,
                    latencyMs = bMs,
                    tokensUsed = bClean.length / 4,
                    usedFallback = true
                )
                val totalMs = ((System.nanoTime() - tStart) / 1_000_000L).coerceAtLeast(1L)
                val finalized = PrismOrchestrationResult(
                    envelope = env,
                    modeUsed = mode,
                    winningConnectionId = backup.id,
                    attributionSummary = "${mode.label} failover #${idx + 1}: ${backup.providerName} (${backup.defaultModelId})",
                    outcomes = outcomes,
                    totalElapsedMs = totalMs,
                    usedFailover = true
                )
                _lastOrchestration.value = finalized
                return@coroutineScope finalized
            }
        }
        val errs = outcomes.joinToString("; ") { "${it.providerName}: ${it.failureReason ?: "failed"}" }
        throw IllegalStateException("PRISM streaming ${mode.label} failed: $errs")
    }

    private fun bOkOrNull(err: Throwable?, buf: StringBuilder): Boolean =
        err == null && isAcceptableResponse(buf.toString().trim())

    /**
     * Collects [stream] while bounding ONLY the wait for the first non-empty visible delta
     * when [firstTokenTimeoutMs] > 0. Once any token is emitted, streaming completes naturally
     * without aborting partial spoken speech or restarting from another model.
     */
    private suspend fun collectWithFirstTokenTimeout(
        stream: kotlinx.coroutines.flow.Flow<String>,
        firstTokenTimeoutMs: Long,
        onRawChunk: suspend (String) -> Unit
    ) {
        if (firstTokenTimeoutMs <= 0L) {
            stream.collect { onRawChunk(it) }
            return
        }
        coroutineScope {
            val gotFirstToken = java.util.concurrent.atomic.AtomicBoolean(false)
            val upstreamJob = kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job])
            val watchdog = launch {
                kotlinx.coroutines.delay(firstTokenTimeoutMs)
                if (!gotFirstToken.get()) {
                    upstreamJob.cancel(
                        CancellationException("Timed out awaiting first token after ${firstTokenTimeoutMs}ms")
                    )
                }
            }
            try {
                withContext(upstreamJob) {
                    stream.collect { chunk ->
                        if (CognitiveTextSanitizer.stripHiddenReasoning(chunk).isNotEmpty()) {
                            gotFirstToken.set(true)
                            watchdog.cancel()
                        }
                        onRawChunk(chunk)
                    }
                }
            } catch (ce: CancellationException) {
                if (!gotFirstToken.get() && ce.message?.startsWith("Timed out awaiting first token") == true) {
                    throw IllegalStateException(ce.message)
                }
                throw ce
            } finally {
                watchdog.cancel()
                upstreamJob.cancel()
            }
        }
    }

    private fun ProviderConnectionSpec.modelIdOrDefault(): String = defaultModelId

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
            ModelExecutionMode.LOCAL,
            ModelExecutionMode.SMART_AUTO,
            ModelExecutionMode.DEEP,
            ModelExecutionMode.LOCAL_ONLY -> executeSingleOrSequential(
                candidates = candidates,
                mode = effectiveMode,
                config = config,
                systemPrompt = systemPrompt,
                messages = messages,
                emotionalContext = emotionalContext,
                temperature = temperature,
                maxTokens = if (effectiveMode == ModelExecutionMode.DEEP) maxOf(maxTokens, 1024) else maxTokens,
                thinkingBudget = if (effectiveMode == ModelExecutionMode.DEEP) (thinkingBudget ?: 2048) else thinkingBudget,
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
