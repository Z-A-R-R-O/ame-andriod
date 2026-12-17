package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.agent.ActionRisk
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.FlashSpeechPlan
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.Plan
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Unified cognitive execution states for NEXUS (Section 17).
 */
enum class CognitiveExecutionState {
    IDLE,
    UNDERSTANDING,
    ROUTING,
    THINKING,
    STREAMING,
    WAITING_FOR_APPROVAL,
    EXECUTING,
    VERIFYING,
    COMPLETED,
    CANCELLED,
    ERROR;

    companion object {
        /**
         * Derives unified [CognitiveExecutionState] from existing [AgentState] + [AudioSessionState]
         * without creating competing state-machine owners.
         */
        fun fromAgentAndAudio(
            agentState: AgentState,
            audioState: AudioSessionState? = null,
            hasStreamedToken: Boolean = false
        ): CognitiveExecutionState = when (agentState) {
            is AgentState.Idle -> when (audioState) {
                AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING -> UNDERSTANDING
                AudioSessionState.INTERRUPTED -> CANCELLED
                else -> IDLE
            }
            is AgentState.Listening -> UNDERSTANDING
            is AgentState.Thinking -> if (hasStreamedToken) STREAMING else THINKING
            is AgentState.PlanProposed -> WAITING_FOR_APPROVAL
            is AgentState.ExecutingPlan -> EXECUTING
            is AgentState.Speaking -> COMPLETED
            is AgentState.Error -> ERROR
        }
    }
}

enum class InputModality {
    TEXT,
    VOICE_FINAL,
    VOICE_WAKE_HANDOFF,
    SYSTEM_TRIGGER
}

enum class PrivacyRequirement {
    STANDARD,
    LOCAL_ONLY_REQUIRED,
    OFFLINE_NO_CLOUD
}

data class CognitivePreferences(
    val preferredProvider: String,
    val preferredModel: String,
    val allowPaidCloudFallback: Boolean = true,
    val allowExpressiveVoice: Boolean = true,
    val languageCode: String = "",
    val personalityProfile: PersonalityProfileConfig = PersonalityProfileConfig()
)

/**
 * Propagates cancellation across in-flight model streams, audio playback, and pending actions.
 */
class CognitiveCancellationToken {
    private val cancelled = AtomicBoolean(false)
    @Volatile
    var reason: String? = null
        private set
    private val listeners = CopyOnWriteArrayList<(String?) -> Unit>()

    val isCancelled: Boolean get() = cancelled.get()

    fun cancel(reason: String? = "User cancelled") {
        if (cancelled.compareAndSet(false, true)) {
            this.reason = reason
            listeners.forEach { listener -> runCatching { listener(reason) } }
        }
    }

    fun registerListener(onCancel: (String?) -> Unit): AutoCloseable {
        if (cancelled.get()) {
            runCatching { onCancel(reason) }
            return AutoCloseable { }
        }
        listeners.add(onCancel)
        if (cancelled.get()) {
            runCatching { onCancel(reason) }
        }
        return AutoCloseable { listeners.remove(onCancel) }
    }

    fun throwIfCancelled() {
        if (cancelled.get()) {
            throw CancellationException(reason ?: "Cognitive request cancelled")
        }
    }
}

/**
 * Typed NEXUS cognitive request contract (Section 06).
 */
data class CognitiveRequest(
    val requestId: String,
    val conversationId: String,
    val inputModality: InputModality,
    val originalInput: String,
    val correctedInput: String = originalInput,
    val locale: String = Locale.getDefault().toLanguageTag(),
    val explicitPreferences: CognitivePreferences,
    val relevantContext: UnifiedContextEnvelope = UnifiedContextEnvelope.EMPTY,
    val availableCapabilities: ModelCapabilities,
    val privacyRequirement: PrivacyRequirement = PrivacyRequirement.STANDARD,
    val requestedProfile: AiResponseProfile = AiResponseProfile.INSTANT,
    val estimatedRisk: ActionRisk = ActionRisk.READ_ONLY,
    val cancellationToken: CognitiveCancellationToken = CognitiveCancellationToken()
)

/**
 * Unified typed response & lifecycle events emitted by NEXUS (Section 07).
 * Private hidden model reasoning is stripped and never surfaced as content or metadata.
 */
sealed interface CognitiveEvent {
    data class StateChanged(val state: CognitiveExecutionState) : CognitiveEvent
    data class StreamingText(val requestId: String, val delta: String, val accumulated: String) : CognitiveEvent
    data class FinalResponse(val requestId: String, val text: String, val providerName: String, val modelId: String) : CognitiveEvent
    data class ToolProposal(val requestId: String, val plan: Plan, val riskAssessment: ActionRiskAssessment) : CognitiveEvent
    data class ApprovalRequest(val requestId: String, val plan: Plan, val reason: String) : CognitiveEvent
    data class ClarificationRequest(val requestId: String, val question: String, val reason: String) : CognitiveEvent
    data class ExecutionProgress(val requestId: String, val stepIndex: Int, val totalSteps: Int, val stepDescription: String) : CognitiveEvent
    data class ErrorEvent(val requestId: String, val message: String, val retryable: Boolean) : CognitiveEvent
    data class PerformanceMetadata(
        val requestId: String,
        val emotion: TentativeEmotion,
        val mode: AmePersonalityMode,
        val speechPlan: FlashSpeechPlan
    ) : CognitiveEvent
    data class SourceReference(val requestId: String, val sourceId: String, val provenance: String, val trustLevel: TrustLevel) : CognitiveEvent
    data class Cancelled(val requestId: String, val reason: String?) : CognitiveEvent
    data class Completed(val requestId: String, val latencyMs: Long) : CognitiveEvent
}

object CognitiveTextSanitizer {
    private val THINK_BLOCK_REGEX = Regex(
        """(?is)<\s*(?:think|thinking|reasoning|scratchpad|internal_thought)\s*>.*?<\s*/\s*(?:think|thinking|reasoning|scratchpad|internal_thought)\s*>"""
    )

    /** Ensures hidden internal chain-of-thought blocks never reach user responses. */
    fun stripHiddenReasoning(rawText: String): String {
        if (!rawText.contains('<')) return rawText
        return THINK_BLOCK_REGEX.replace(rawText, "").trim()
    }
}
