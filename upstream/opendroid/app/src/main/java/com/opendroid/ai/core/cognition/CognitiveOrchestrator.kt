package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.QueryComplexity
import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.PromptBudget
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.memory.MemoryManager
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.personality.ConversationEmotionEngine
import com.opendroid.ai.core.personality.EmotionalContextEstimate
import com.opendroid.ai.core.personality.EmotionalReactionEngine
import com.opendroid.ai.core.personality.EmotionalReactionPlan
import com.opendroid.ai.core.voice.FlashSpeechPlan
import com.opendroid.ai.core.voice.FlashSpeechPlanner
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.SpeechTranscriptResult
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingInput
import com.opendroid.ai.core.voice.SpeechUnderstandingResult
import com.opendroid.ai.core.voice.VoiceOutputProvider
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.approvalSettings
import com.opendroid.ai.data.models.selectedModelFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prepared execution plan emitted synchronously/in-process by [CognitiveOrchestrator.prepareTurn]
 * with zero extra LLM calls.
 */
data class NexusTurnPreparation(
    val request: CognitiveRequest,
    val routeDecision: CognitiveRouteDecision,
    val understanding: SpeechUnderstandingResult,
    val emotionalContext: EmotionalContextEstimate,
    val reactionPlan: EmotionalReactionPlan,
    val flashSpeechPlan: FlashSpeechPlan,
    val systemPrompt: String,
    val orchestrationOverheadMs: Long,
    val understandingAndContextMs: Long = orchestrationOverheadMs,
    val memoryRetrievalMs: Long = 0L,
    val memoryCacheHit: Boolean = false,
    val retrievedMemoryIds: List<String> = emptyList()
)

interface CognitiveOrchestrator {
    val executionState: StateFlow<CognitiveExecutionState>
    val diagnostics: StateFlow<List<CognitiveDiagnosticRecord>>

    suspend fun prewarmMemoryIndex() {}

    suspend fun flushPendingMemories() {}

    suspend fun prepareTurn(
        requestId: String,
        conversationId: String,
        rawInput: String,
        modality: InputModality,
        llmConfig: LLMConfig,
        recentMessages: List<ChatMessage>,
        memoryContextText: String = "",
        deviceStateSummary: String = "",
        activePlanGoal: String? = null,
        recentSpeech: SpeechTranscriptResult? = null,
        privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD,
        isNetworkConnected: Boolean = true,
        userName: String? = null,
        lastExecutedAction: String? = null,
        lastExecutedParams: Map<String, String> = emptyMap(),
        complexity: QueryComplexity = QueryComplexity.SIMPLE,
        sourceTrust: TrustLevel = TrustLevel.OWNER_INSTRUCTION
    ): NexusTurnPreparation

    fun streamDirectConversation(
        preparation: NexusTurnPreparation,
        provider: LLMProvider,
        messages: List<ChatMessage>
    ): Flow<CognitiveEvent>

    fun updateLifecycleFromAgent(agentState: AgentState, hasStreamedToken: Boolean = false)
    fun recordDiagnostic(record: CognitiveDiagnosticRecord)
    fun cancel(requestId: String, reason: String = "User cancelled"): Boolean
}

/**
 * Project NEXUS central cognitive orchestrator for AME-002 COGNITION-01.
 *
 * Unifies:
 * - HEAR II understanding ([SpeechUnderstandingEngine])
 * - BLOOM / SOUL emotional interpretation & reaction planning ([ConversationEmotionEngine], [EmotionalReactionEngine])
 * - PRISM capability inspection ([PrismCapabilityResolver])
 * - MNEMOSYNE selective bounded context envelope ([UnifiedContextEnvelope])
 * - SENTINEL trust-boundary & risk classification ([TrustBoundaryEvaluator], [NexusActionRiskClassifier])
 * - Deterministic zero-round-trip cognitive routing ([NexusCognitiveRouter])
 * - Authoritative identity + constitution injection ([AmeIdentityCore], [NexusConstitution])
 */
@Singleton
class NexusCognitiveOrchestrator private constructor(
    private val speechUnderstandingEngine: SpeechUnderstandingEngine,
    private val conversationEmotionEngine: ConversationEmotionEngine,
    private val emotionalReactionEngine: EmotionalReactionEngine,
    private val diagnosticsRecorder: NexusDiagnosticsRecorder,
    private val mnemosyneUltraEngine: MnemosyneUltraEngine?,
    @Suppress("UNUSED_PARAMETER") hasMnemosyne: Boolean
) : CognitiveOrchestrator {

    private var unifiedStateStore = UnifiedConversationStateStore()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var pendingIngestJob: Job? = null

    @Inject
    constructor(
        speechUnderstandingEngine: SpeechUnderstandingEngine,
        conversationEmotionEngine: ConversationEmotionEngine,
        emotionalReactionEngine: EmotionalReactionEngine,
        diagnosticsRecorder: NexusDiagnosticsRecorder,
        mnemosyneUltraEngine: MnemosyneUltraEngine,
        unifiedStateStore: UnifiedConversationStateStore
    ) : this(
        speechUnderstandingEngine,
        conversationEmotionEngine,
        emotionalReactionEngine,
        diagnosticsRecorder,
        mnemosyneUltraEngine,
        true
    ) {
        this.unifiedStateStore = unifiedStateStore
    }

    constructor(
        speechUnderstandingEngine: SpeechUnderstandingEngine,
        conversationEmotionEngine: ConversationEmotionEngine,
        emotionalReactionEngine: EmotionalReactionEngine,
        diagnosticsRecorder: NexusDiagnosticsRecorder
    ) : this(
        speechUnderstandingEngine,
        conversationEmotionEngine,
        emotionalReactionEngine,
        diagnosticsRecorder,
        null,
        false
    )

    override suspend fun prewarmMemoryIndex() {
        runCatching { mnemosyneUltraEngine?.ensureWarmIndexLoaded() }
    }

    override suspend fun flushPendingMemories() {
        pendingIngestJob?.let { job ->
            if (job.isActive) {
                runCatching { job.join() }
            }
        }
    }

    private val _executionState = MutableStateFlow(CognitiveExecutionState.IDLE)
    override val executionState: StateFlow<CognitiveExecutionState> = _executionState.asStateFlow()

    override val diagnostics: StateFlow<List<CognitiveDiagnosticRecord>> = diagnosticsRecorder.records

    private val activeTokens = ConcurrentHashMap<String, CognitiveCancellationToken>()

    override suspend fun prepareTurn(
        requestId: String,
        conversationId: String,
        rawInput: String,
        modality: InputModality,
        llmConfig: LLMConfig,
        recentMessages: List<ChatMessage>,
        memoryContextText: String,
        deviceStateSummary: String,
        activePlanGoal: String?,
        recentSpeech: SpeechTranscriptResult?,
        privacyRequirement: PrivacyRequirement,
        isNetworkConnected: Boolean,
        userName: String?,
        lastExecutedAction: String?,
        lastExecutedParams: Map<String, String>,
        complexity: QueryComplexity,
        sourceTrust: TrustLevel
    ): NexusTurnPreparation {
        val startNs = System.nanoTime()
        _executionState.value = CognitiveExecutionState.UNDERSTANDING

        val understanding = speechUnderstandingEngine.understand(
            SpeechUnderstandingInput(
                rawTranscript = rawInput,
                alternativeTranscript = recentSpeech?.alternativeText,
                detectedLanguage = recentSpeech?.detectedLanguage.orEmpty(),
                preferredLanguage = llmConfig.speechLanguageCode,
                confidenceSignal = recentSpeech?.confidenceSignal,
                personalDictionary = PersonalDictionaryDefaults.resolveEntries(llmConfig.personalDictionary),
                learnedCorrections = if (llmConfig.speechCorrectionLearningEnabled) llmConfig.learnedSpeechCorrections else emptyList(),
                legacyCustomVocabulary = llmConfig.speechCustomVocabulary,
                recentMessages = recentMessages
            )
        )

        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val emotionalContext = conversationEmotionEngine.analyze(
            userText = understanding.normalizedTranscript,
            understanding = understanding,
            recentMessages = recentMessages,
            personalityConfig = llmConfig.personalityProfile,
            hourOfDay24 = currentHour
        )
        val reactionPlan = emotionalReactionEngine.planReaction(
            userText = understanding.normalizedTranscript,
            emotionEstimate = emotionalContext,
            personalityConfig = llmConfig.personalityProfile,
            recentMessages = recentMessages,
            isTaskOrWork = emotionalContext.tentativeEmotion == com.opendroid.ai.core.personality.TentativeEmotion.FOCUSED
        )

        _executionState.value = CognitiveExecutionState.ROUTING
        val capabilities = PrismCapabilityResolver.resolveCapabilities(llmConfig)
        val effectivePrivacy = if (!isNetworkConnected && privacyRequirement == PrivacyRequirement.STANDARD && capabilities.runsLocally) {
            PrivacyRequirement.OFFLINE_NO_CLOUD
        } else {
            privacyRequirement
        }
        val approvalSettings = llmConfig.approvalSettings()

        val decision = NexusCognitiveRouter.classifyAndRoute(
            query = understanding.normalizedTranscript,
            requestedProfile = llmConfig.aiResponseProfile,
            capabilities = capabilities,
            privacyRequirement = effectivePrivacy,
            isNetworkConnected = isNetworkConnected,
            allowPaidCloud = true,
            approvalSettings = approvalSettings,
            understanding = understanding,
            emotionEstimate = emotionalContext,
            lastExecutedAction = lastExecutedAction,
            lastExecutedParams = lastExecutedParams,
            complexity = complexity,
            sourceTrust = sourceTrust
        )

        val nowMs = System.currentTimeMillis()
        val maxContextBudget = when {
            capabilities.runsLocally && capabilities.maxContextTokens <= 1500 -> 280
            decision.selectedProfile == AiResponseProfile.INSTANT -> 320
            decision.selectedProfile == AiResponseProfile.ADAPTIVE -> 900
            else -> 1800
        }

        val memStartNs = System.nanoTime()
        val mnemosyneEngine = mnemosyneUltraEngine
        var memCacheHit = false
        val ingestJoinMs = if (decision.selectedProfile == AiResponseProfile.INSTANT) 20L else 150L
        val mnemosyneHits = if (mnemosyneEngine != null) {
            runCatching {
                pendingIngestJob?.let { inFlight ->
                    if (inFlight.isActive) withTimeoutOrNull(ingestJoinMs) { inFlight.join() }
                }
                val hRes = mnemosyneEngine.queryHybrid(
                    queryText = understanding.normalizedTranscript,
                    maxResults = 4,
                    allowLocalOnlyMemories = capabilities.runsLocally,
                    nowMs = nowMs
                )
                memCacheHit = hRes.cacheHit
                // Persist any durable facts from rawInput asynchronously NonCancellable AFTER retrieval
                pendingIngestJob = bgScope.launch {
                    withContext(NonCancellable) {
                        runCatching { mnemosyneEngine.ingestUserTurn(rawInput, conversationId) }
                    }
                }
                hRes.items
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val memMs = ((System.nanoTime() - memStartNs) / 1_000_000L).coerceAtLeast(0L)

        val retrievedSlices = buildList {
            for (hit in mnemosyneHits) {
                val tag = if (hit.isHistoricalSuperseded) "HISTORICAL_SUPERSEDED" else hit.entity.category
                add(
                    ContextSlice(
                        domain = if (hit.entity.category == com.opendroid.ai.data.db.entities.MnemosyneCategory.PREFERENCE.name ||
                            hit.entity.category == com.opendroid.ai.data.db.entities.MnemosyneCategory.EXPLICIT_CORRECTION.name
                        ) {
                            MemoryDomain.EXPLICIT_PREFERENCE
                        } else {
                            MemoryDomain.LONG_TERM_FACTUAL
                        },
                        sourceId = hit.entity.id,
                        trustLevel = TrustLevel.RETRIEVED_MEMORY,
                        timestampMs = hit.entity.updatedAtMs,
                        summary = "[$tag] ${hit.entity.content}",
                        provenance = hit.entity.provenance.lowercase()
                    )
                )
            }
            if (memoryContextText.isNotBlank()) {
                add(
                    ContextSlice(
                        domain = MemoryDomain.LONG_TERM_FACTUAL,
                        sourceId = "relevant_memory",
                        trustLevel = TrustLevel.RETRIEVED_MEMORY,
                        timestampMs = nowMs,
                        summary = memoryContextText,
                        provenance = "memory_manager"
                    )
                )
            }
        }

        val contextEnvelope = UnifiedContextEnvelope(
            recentConversation = recentMessages.takeLast(decision.selectedProfile.historyLimit).mapIndexed { idx, msg ->
                ContextSlice(
                    domain = MemoryDomain.CONVERSATION,
                    sourceId = msg.id.ifBlank { "msg_$idx" },
                    trustLevel = if (msg.sender == ChatMessage.Sender.USER) TrustLevel.OWNER_INSTRUCTION else TrustLevel.RETRIEVED_MEMORY,
                    timestampMs = msg.timestamp,
                    summary = "${msg.sender.name}: ${msg.text.take(180)}",
                    provenance = "session_$conversationId"
                )
            },
            explicitlyRetrievedMemories = retrievedSlices,
            currentTask = activePlanGoal?.takeIf { it.isNotBlank() }?.let {
                ContextSlice(
                    domain = MemoryDomain.WORKING,
                    sourceId = "active_plan",
                    trustLevel = TrustLevel.RETRIEVED_MEMORY,
                    timestampMs = nowMs,
                    summary = it,
                    provenance = "working_memory"
                )
            },
            authorizedDeviceContext = deviceStateSummary.takeIf { it.isNotBlank() }?.let {
                ContextSlice(
                    domain = MemoryDomain.WORKING,
                    sourceId = "device_state",
                    trustLevel = TrustLevel.RETRIEVED_MEMORY,
                    timestampMs = nowMs,
                    summary = it,
                    provenance = "device_state_provider"
                )
            },
            maxTotalChars = maxContextBudget
        )

        val canonicalProvider = ProviderCatalog.canonicalName(capabilities.providerName)
        val resolvedModel = capabilities.modelId.ifBlank { llmConfig.selectedModelFor(canonicalProvider) }
        val token = CognitiveCancellationToken()
        activeTokens[requestId] = token

        val cognRequest = CognitiveRequest(
            requestId = requestId,
            conversationId = conversationId,
            inputModality = modality,
            originalInput = rawInput,
            correctedInput = understanding.normalizedTranscript,
            locale = llmConfig.speechLanguageCode.ifBlank { Locale.getDefault().toLanguageTag() },
            explicitPreferences = CognitivePreferences(
                preferredProvider = canonicalProvider,
                preferredModel = resolvedModel,
                allowPaidCloudFallback = capabilities.isPaidOrMetered,
                allowExpressiveVoice = llmConfig.personalityProfile.vocalExpressiveness > 0f,
                languageCode = llmConfig.speechLanguageCode,
                personalityProfile = llmConfig.personalityProfile
            ),
            relevantContext = contextEnvelope,
            availableCapabilities = capabilities,
            privacyRequirement = effectivePrivacy,
            requestedProfile = decision.selectedProfile,
            estimatedRisk = decision.riskAssessment.risk,
            cancellationToken = token
        )

        val flashSpeechPlan = FlashSpeechPlanner.planSpeechTurn(
            useOmniVoice = llmConfig.voiceOutputProvider == VoiceOutputProvider.AUTO ||
                llmConfig.voiceOutputProvider == VoiceOutputProvider.OMNIVOICE_ADAPTIVE,
            requestedGenerationMode = llmConfig.omniVoiceGenerationMode,
            emotionEstimate = emotionalContext,
            reactionPlan = reactionPlan,
            personalityConfig = llmConfig.personalityProfile
        )

        val mnemosyneSummary = mnemosyneHits.joinToString(" | ") { "${it.entity.category}: ${it.entity.content}" }
        val memConfirmCue = if (com.opendroid.ai.core.agent.IntentClassifier.isConversationalMemoryStatement(rawInput.lowercase()) &&
            !com.opendroid.ai.core.agent.AliasResolver.isReadAndRememberRequest(rawInput)
        ) {
            "[Owner memory saved just now: \"$rawInput\" — confirm warmly that you've remembered it.]"
        } else {
            ""
        }
        val relevantContextStr = listOf(memConfirmCue, mnemosyneSummary, memoryContextText)
            .filter { it.isNotBlank() && !it.equals("No specific user facts stored yet.", ignoreCase = true) }
            .joinToString("\n")
            .ifBlank { contextEnvelope.toPromptContext(maxContextBudget) }
        val autoModeLabel = approvalSettings.mode.name
        val isTinyLocalModel = capabilities.runsLocally && resolvedModel.contains("0.5b", ignoreCase = true)
        val useCompactPrompt = decision.selectedProfile == AiResponseProfile.INSTANT || capabilities.runsLocally
        val systemPrompt = when {
            isTinyLocalModel && useCompactPrompt -> AmeIdentityCore.buildTinyLocalConversationPrompt(
                relevantContext = relevantContextStr.take(360),
                userName = userName,
                emotionalContext = emotionalContext
            )
            useCompactPrompt -> AmeIdentityCore.buildFastConversationPrompt(
                autoModeLabel = autoModeLabel,
                relevantContext = relevantContextStr.take(360),
                userName = userName,
                activeProvider = canonicalProvider,
                activeModel = resolvedModel,
                personalityConfig = llmConfig.personalityProfile,
                emotionalContext = emotionalContext,
                understanding = understanding,
                reactionPlan = reactionPlan
            )
            else -> AmeIdentityCore.buildSimpleConversationPrompt(
                autoModeLabel = autoModeLabel,
                relevantContext = relevantContextStr,
                userName = userName,
                activeProvider = canonicalProvider,
                activeModel = resolvedModel,
                personalityConfig = llmConfig.personalityProfile,
                emotionalContext = emotionalContext,
                understanding = understanding,
                reactionPlan = reactionPlan
            )
        }

        val overheadMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        val understandCtxMs = (overheadMs - memMs).coerceAtLeast(0L)
        val hitIds = mnemosyneHits.map { it.entity.id }
        unifiedStateStore.update { cur ->
            val confFloat = when (recentSpeech?.confidenceSignal?.level) {
                com.opendroid.ai.core.voice.AsrConfidenceLevel.HIGH -> 0.95f
                com.opendroid.ai.core.voice.AsrConfidenceLevel.MEDIUM -> 0.70f
                com.opendroid.ai.core.voice.AsrConfidenceLevel.LOW -> 0.35f
                else -> null
            }
            cur.copy(
                phase = SynchronyTurnPhase.ORCHESTRATING,
                understandingSummary = "${understanding.inferredIntent.name} (${understanding.multilingualTag})",
                detectedLanguage = understanding.multilingualTag,
                speechConfidence = confFloat,
                activeMemoryIds = hitIds,
                memoryHitsCount = hitIds.size,
                memoryRetrievalMs = memMs,
                emotionalState = emotionalContext.tentativeEmotion,
                personalityMode = emotionalContext.recommendedMode,
                emotionalIntensity = llmConfig.personalityProfile.vocalExpressiveness,
                activeProvider = canonicalProvider,
                activeModel = resolvedModel,
                executionMode = llmConfig.modelExecutionMode
            )
        }
        return NexusTurnPreparation(
            request = cognRequest,
            routeDecision = decision,
            understanding = understanding,
            emotionalContext = emotionalContext,
            reactionPlan = reactionPlan,
            flashSpeechPlan = flashSpeechPlan,
            systemPrompt = systemPrompt,
            orchestrationOverheadMs = overheadMs,
            understandingAndContextMs = understandCtxMs,
            memoryRetrievalMs = memMs,
            memoryCacheHit = memCacheHit,
            retrievedMemoryIds = hitIds
        )
    }

    override fun streamDirectConversation(
        preparation: NexusTurnPreparation,
        provider: LLMProvider,
        messages: List<ChatMessage>
    ): Flow<CognitiveEvent> = flow {
        val req = preparation.request
        val decision = preparation.routeDecision
        val startNs = System.nanoTime()

        if (decision.routePath == RoutePath.BLOCKED_CAPABILITY_OR_PRIVACY) {
            _executionState.value = CognitiveExecutionState.ERROR
            val reason = decision.blockReason ?: "Provider unavailable under current privacy/offline constraints."
            emit(CognitiveEvent.StateChanged(CognitiveExecutionState.ERROR))
            emit(CognitiveEvent.ErrorEvent(req.requestId, reason, retryable = false))
            recordDiagnostic(
                buildDiagnostic(
                    prep = preparation,
                    toolDecision = "BLOCKED",
                    providerLatencyMs = 0L,
                    totalLatencyMs = preparation.orchestrationOverheadMs,
                    cancelled = false,
                    errorCode = "PRIVACY_OR_CAPABILITY_BLOCKED"
                )
            )
            return@flow
        }

        if (decision.routePath == RoutePath.CLARIFY_AMBIGUOUS && decision.isUncertain && preparation.understanding.clarificationReason != null) {
            _executionState.value = CognitiveExecutionState.COMPLETED
            val q = "I want to make sure I help accurately—could you clarify what you'd like me to do?"
            emit(CognitiveEvent.ClarificationRequest(req.requestId, q, preparation.understanding.clarificationReason))
            emit(CognitiveEvent.FinalResponse(req.requestId, q, req.availableCapabilities.providerName, req.availableCapabilities.modelId))
            emit(CognitiveEvent.Completed(req.requestId, preparation.orchestrationOverheadMs))
            recordDiagnostic(
                buildDiagnostic(
                    prep = preparation,
                    toolDecision = "CLARIFY",
                    providerLatencyMs = 0L,
                    totalLatencyMs = preparation.orchestrationOverheadMs,
                    cancelled = false
                )
            )
            return@flow
        }

        emit(
            CognitiveEvent.PerformanceMetadata(
                requestId = req.requestId,
                emotion = preparation.emotionalContext.tentativeEmotion,
                mode = preparation.emotionalContext.recommendedMode,
                speechPlan = preparation.flashSpeechPlan
            )
        )

        _executionState.value = CognitiveExecutionState.THINKING
        emit(CognitiveEvent.StateChanged(CognitiveExecutionState.THINKING))

        val fittedMessages = if (req.availableCapabilities.runsLocally) {
            PromptBudget.fitMessagesToBudget(
                messages = messages,
                contextWindow = req.availableCapabilities.maxContextTokens,
                reservedOutputTokens = req.requestedProfile.maxOutputTokens.coerceAtMost(320),
                overheadTokens = PromptBudget.estimateTokens(preparation.systemPrompt)
            )
        } else {
            messages
        }

        val thinkingBudget = PrismCapabilityResolver.resolveThinkingBudget(
            profile = decision.selectedProfile,
            capabilities = req.availableCapabilities
        )
        val llmReq = LLMRequest(
            systemPrompt = preparation.systemPrompt,
            messages = fittedMessages,
            model = req.availableCapabilities.modelId.takeIf { it.isNotBlank() },
            temperature = preparation.reactionPlan.recommendedTemperature,
            maxTokens = decision.selectedProfile.maxOutputTokens,
            responseFormat = ResponseFormat.TEXT,
            thinkingBudget = thinkingBudget
        )

        val accumulated = StringBuilder()
        var streamedAny = false
        val providerStartNs = System.nanoTime()

        try {
            req.cancellationToken.throwIfCancelled()
            provider.streamComplete(llmReq).collect { chunk ->
                req.cancellationToken.throwIfCancelled()
                val cleanChunk = CognitiveTextSanitizer.stripHiddenReasoning(chunk)
                if (cleanChunk.isNotEmpty()) {
                    if (!streamedAny) {
                        streamedAny = true
                        _executionState.value = CognitiveExecutionState.STREAMING
                        emit(CognitiveEvent.StateChanged(CognitiveExecutionState.STREAMING))
                    }
                    accumulated.append(cleanChunk)
                    emit(CognitiveEvent.StreamingText(req.requestId, cleanChunk, accumulated.toString()))
                }
            }
            val finalText = CognitiveTextSanitizer.stripHiddenReasoning(accumulated.toString()).trim()
            val providerMs = ((System.nanoTime() - providerStartNs) / 1_000_000L).coerceAtLeast(0L)
            val totalMs = preparation.orchestrationOverheadMs + ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            _executionState.value = CognitiveExecutionState.COMPLETED
            emit(CognitiveEvent.FinalResponse(req.requestId, finalText, req.availableCapabilities.providerName, req.availableCapabilities.modelId))
            emit(CognitiveEvent.Completed(req.requestId, totalMs))
            recordDiagnostic(
                buildDiagnostic(
                    prep = preparation,
                    toolDecision = "CONVERSATION_DIRECT",
                    providerLatencyMs = providerMs,
                    totalLatencyMs = totalMs,
                    cancelled = false
                )
            )
        } catch (ce: CancellationException) {
            val providerMs = ((System.nanoTime() - providerStartNs) / 1_000_000L).coerceAtLeast(0L)
            _executionState.value = CognitiveExecutionState.CANCELLED
            emit(CognitiveEvent.Cancelled(req.requestId, ce.message))
            recordDiagnostic(
                buildDiagnostic(
                    prep = preparation,
                    toolDecision = "CANCELLED",
                    providerLatencyMs = providerMs,
                    totalLatencyMs = preparation.orchestrationOverheadMs + providerMs,
                    cancelled = true
                )
            )
            throw ce
        } catch (e: Exception) {
            val providerMs = ((System.nanoTime() - providerStartNs) / 1_000_000L).coerceAtLeast(0L)
            _executionState.value = CognitiveExecutionState.ERROR
            emit(CognitiveEvent.ErrorEvent(req.requestId, e.localizedMessage ?: "Provider failure", retryable = true))
            recordDiagnostic(
                buildDiagnostic(
                    prep = preparation,
                    toolDecision = "ERROR",
                    providerLatencyMs = providerMs,
                    totalLatencyMs = preparation.orchestrationOverheadMs + providerMs,
                    cancelled = false,
                    errorCode = e::class.java.simpleName
                )
            )
        }
    }.onCompletion {
        activeTokens.remove(preparation.request.requestId)
    }

    override fun updateLifecycleFromAgent(agentState: AgentState, hasStreamedToken: Boolean) {
        _executionState.value = CognitiveExecutionState.fromAgentAndAudio(
            agentState = agentState,
            audioState = null,
            hasStreamedToken = hasStreamedToken
        )
    }

    override fun recordDiagnostic(record: CognitiveDiagnosticRecord) {
        diagnosticsRecorder.record(record)
    }

    override fun cancel(requestId: String, reason: String): Boolean {
        val tok = activeTokens[requestId] ?: return false
        tok.cancel(reason)
        _executionState.value = CognitiveExecutionState.CANCELLED
        unifiedStateStore.update { it.copy(phase = SynchronyTurnPhase.INTERRUPTED, isCancelled = true) }
        return true
    }

    private fun buildDiagnostic(
        prep: NexusTurnPreparation,
        toolDecision: String,
        providerLatencyMs: Long,
        totalLatencyMs: Long,
        cancelled: Boolean,
        errorCode: String? = null
    ): CognitiveDiagnosticRecord = CognitiveDiagnosticRecord(
        requestId = prep.request.requestId,
        sessionId = prep.request.conversationId,
        timestampMs = System.currentTimeMillis(),
        category = prep.routeDecision.category,
        routePath = prep.routeDecision.routePath,
        providerName = prep.request.availableCapabilities.providerName,
        modelId = prep.request.availableCapabilities.modelId,
        reasoningProfile = prep.routeDecision.selectedProfile,
        privacyRequirement = prep.request.privacyRequirement,
        contextSources = prep.request.relevantContext.sourceDomains(),
        riskLevel = prep.routeDecision.riskAssessment.risk,
        approvalRequired = prep.routeDecision.riskAssessment.requiresConfirmation,
        toolDecision = toolDecision,
        orchestrationOverheadMs = prep.orchestrationOverheadMs,
        providerLatencyMs = providerLatencyMs,
        totalLatencyMs = totalLatencyMs,
        cancelled = cancelled,
        errorCode = errorCode
    )
}
