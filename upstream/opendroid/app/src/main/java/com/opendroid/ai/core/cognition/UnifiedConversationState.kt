package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.VoiceLatencySnapshot
import com.opendroid.ai.core.voice.VoicePlaybackStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified turn lifecycle phase shared across Speech, Understanding, MNEMOSYNE II,
 * PRISM II, BLOOM, Voice Rendering, and Tool Execution (SYNCHRONY Section 08).
 */
enum class SynchronyTurnPhase {
    IDLE,
    LISTENING,
    UNDERSTANDING,
    RETRIEVING_MEMORY,
    ORCHESTRATING,
    GENERATING,
    SPEAKING,
    EXECUTING_TOOL,
    INTERRUPTED,
    ERROR
}

/**
 * Stage-by-stage per-turn latency trace for FLASH III (SYNCHRONY Section 02).
 * Cached reactions ([cachedReactionPlaybackMs]) are recorded strictly separately
 * from genuine first spoken response onset ([audibleOnsetMs]).
 */
data class SynchronyStageTrace(
    val turnId: Long,
    val sessionId: String,
    val providerName: String,
    val modelId: String,
    val executionMode: ModelExecutionMode,
    val asrFinalizeMs: Long? = null,
    val understandingAndContextMs: Long? = null,
    val memoryRetrievalMs: Long? = null,
    val providerConnectMs: Long? = null,
    val firstTokenMs: Long? = null,
    val firstClauseMs: Long? = null,
    val ttsInitMs: Long? = null,
    val ttsFirstPcmMs: Long? = null,
    val audibleOnsetMs: Long? = null,
    val cachedReactionPlaybackMs: Long? = null,
    val emergencyStopMs: Long? = null,
    val totalEndToEndMs: Long? = null,
    val usedContextCache: Boolean = false,
    val usedParallelPrep: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toLogLine(): String =
        "SYNCHRONY_STAGE_TRACE turn=$turnId provider='$providerName' model='$modelId' mode=${executionMode.name} " +
            "asrFinMs=$asrFinalizeMs understandCtxMs=$understandingAndContextMs memMs=$memoryRetrievalMs " +
            "connectMs=$providerConnectMs ttftMs=$firstTokenMs firstClauseMs=$firstClauseMs " +
            "ttsInitMs=$ttsInitMs tts1stPcmMs=$ttsFirstPcmMs audibleOnsetMs=$audibleOnsetMs " +
            "cachedReactMs=$cachedReactionPlaybackMs stopMs=$emergencyStopMs totalMs=$totalEndToEndMs " +
            "memCache=$usedContextCache parallel=$usedParallelPrep"

    companion object {
        fun fromVoiceSnapshot(
            snap: VoiceLatencySnapshot?,
            sessionId: String,
            providerName: String,
            modelId: String,
            mode: ModelExecutionMode,
            understandingAndContextMs: Long?,
            memoryRetrievalMs: Long?,
            providerConnectMs: Long?,
            audibleOnsetMs: Long?,
            totalEndToEndMs: Long?,
            usedContextCache: Boolean = false
        ): SynchronyStageTrace = SynchronyStageTrace(
            turnId = snap?.turnId ?: 0L,
            sessionId = sessionId,
            providerName = providerName,
            modelId = modelId,
            executionMode = mode,
            asrFinalizeMs = snap?.asrDecodeMs,
            understandingAndContextMs = understandingAndContextMs,
            memoryRetrievalMs = memoryRetrievalMs,
            providerConnectMs = providerConnectMs,
            firstTokenMs = snap?.aiSubmitToFirstTokenMs,
            firstClauseMs = snap?.aiSubmitToFirstClauseMs,
            ttsInitMs = snap?.ttsInitMs,
            ttsFirstPcmMs = snap?.ttsSynthStartToFirstPcmMs,
            audibleOnsetMs = audibleOnsetMs ?: snap?.clauseToPlaybackStartMs,
            cachedReactionPlaybackMs = snap?.cachedReactionPlaybackMs,
            emergencyStopMs = snap?.cancellationResponseMs,
            totalEndToEndMs = totalEndToEndMs,
            usedContextCache = usedContextCache,
            usedParallelPrep = true
        )
    }
}

/**
 * Single live conversation state shared across all AME SYNCHRONY subsystems.
 */
data class UnifiedConversationState(
    val turnId: Long = 0L,
    val sessionId: String = "",
    val requestId: String = "",
    val phase: SynchronyTurnPhase = SynchronyTurnPhase.IDLE,
    val transcript: String = "",
    val detectedLanguage: String = "",
    val speechConfidence: Float? = null,
    val understandingSummary: String = "",
    val activeMemoryIds: List<String> = emptyList(),
    val memoryHitsCount: Int = 0,
    val memoryRetrievalMs: Long = 0L,
    val activeProvider: String = "",
    val activeModel: String = "",
    val executionMode: ModelExecutionMode = ModelExecutionMode.MANUAL,
    val specialistRole: ProviderRole = ProviderRole.CHAT,
    val emotionalState: TentativeEmotion = TentativeEmotion.NEUTRAL,
    val personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
    val emotionalIntensity: Float = 0.72f,
    val consecutiveGreetingStreak: Int = 0,
    val voiceState: AudioSessionState = AudioSessionState.DISABLED,
    val voicePlaybackStage: VoicePlaybackStage = VoicePlaybackStage.IDLE,
    val voiceSpeaker: String = "ANGELIC",
    val isMuted: Boolean = false,
    val activeToolAction: String? = null,
    val isCancelled: Boolean = false,
    val contextCarryoverSummary: String = "",
    val lastLatencyTrace: SynchronyStageTrace? = null
)

/**
 * Guarantees that multi-model orchestration NEVER allows multiple models to independently execute
 * the same external device/service side effect for one turn (SYNCHRONY Section 05).
 */
@Singleton
class ExecutionSideEffectGuard @Inject constructor() {
    private val claimedRequestActionKeys = ConcurrentHashMap<String, String>()

    fun tryClaimExternalAction(requestId: String, actionKey: String, claimantProvider: String): Boolean {
        if (requestId.isBlank()) return false
        val composite = "$requestId::${actionKey.trim().lowercase()}"
        val previous = claimedRequestActionKeys.putIfAbsent(composite, claimantProvider)
        if (claimedRequestActionKeys.size > 256) {
            val firstKey = claimedRequestActionKeys.keys.firstOrNull()
            if (firstKey != null && firstKey != composite) {
                claimedRequestActionKeys.remove(firstKey)
            }
        }
        return previous == null || previous == claimantProvider
    }

    fun claimantFor(requestId: String, actionKey: String): String? =
        claimedRequestActionKeys["$requestId::${actionKey.trim().lowercase()}"]

    fun clearRequest(requestId: String) {
        val prefix = "$requestId::"
        claimedRequestActionKeys.keys.removeIf { it.startsWith(prefix) }
    }
}

/**
 * Observable reactive hub holding [UnifiedConversationState] and bounded real telemetry history.
 */
@Singleton
class UnifiedConversationStateStore @Inject constructor() {
    private val _state = MutableStateFlow(UnifiedConversationState())
    val state: StateFlow<UnifiedConversationState> = _state.asStateFlow()

    private val _latencyHistory = MutableStateFlow<List<SynchronyStageTrace>>(emptyList())
    val latencyHistory: StateFlow<List<SynchronyStageTrace>> = _latencyHistory.asStateFlow()

    fun update(transform: (UnifiedConversationState) -> UnifiedConversationState) {
        _state.update(transform)
    }

    fun beginTurn(
        sessionId: String,
        requestId: String,
        rawInput: String,
        providerName: String,
        modelId: String,
        mode: ModelExecutionMode
    ): Long {
        val nextTurn = _state.value.turnId + 1L
        val carryover = if (_state.value.activeProvider.isNotBlank() &&
            !_state.value.activeProvider.equals(providerName, ignoreCase = true)
        ) {
            "Switched smoothly from ${_state.value.activeProvider} to $providerName while preserving session memory."
        } else {
            ""
        }
        _state.update {
            it.copy(
                turnId = nextTurn,
                sessionId = sessionId,
                requestId = requestId,
                phase = SynchronyTurnPhase.UNDERSTANDING,
                transcript = rawInput,
                activeProvider = providerName,
                activeModel = modelId,
                executionMode = mode,
                activeToolAction = null,
                isCancelled = false,
                contextCarryoverSummary = carryover
            )
        }
        return nextTurn
    }

    fun recordStageTrace(trace: SynchronyStageTrace) {
        _state.update { it.copy(lastLatencyTrace = trace) }
        _latencyHistory.update { (it + trace).takeLast(60) }
    }

    fun recordEmergencyStopMs(stopMs: Long) {
        _state.update { cur ->
            val updatedTrace = cur.lastLatencyTrace?.copy(emergencyStopMs = stopMs)
            cur.copy(
                phase = SynchronyTurnPhase.INTERRUPTED,
                isCancelled = true,
                lastLatencyTrace = updatedTrace
            )
        }
    }

    fun incrementGreetingStreakIfRepeated(repliedWithGreeting: Boolean) {
        _state.update { cur ->
            cur.copy(
                consecutiveGreetingStreak = if (repliedWithGreeting) {
                    (cur.consecutiveGreetingStreak + 1).coerceAtMost(10)
                } else {
                    0
                }
            )
        }
    }
}
