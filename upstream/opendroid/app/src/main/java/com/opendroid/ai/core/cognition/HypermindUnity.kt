package com.opendroid.ai.core.cognition

import android.os.PowerManager
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reactive HYPERMIND events emitted across voice, local inference, training, and scheduling.
 */
sealed interface ReflexEvent {
    data class TrainingPaused(val reason: String, val timestampMs: Long = System.currentTimeMillis()) : ReflexEvent
    data class AdapterUpdated(val adapterId: String, val finalLoss: Float, val timestampMs: Long = System.currentTimeMillis()) : ReflexEvent
    data class ModelSwitched(val provider: String, val modelId: String, val timestampMs: Long = System.currentTimeMillis()) : ReflexEvent
    data class ModeChanged(val mode: ModelExecutionMode, val timestampMs: Long = System.currentTimeMillis()) : ReflexEvent
}

class ReflexEventBus {
    private val _events = MutableSharedFlow<ReflexEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ReflexEvent> = _events.asSharedFlow()

    fun emit(event: ReflexEvent) {
        _events.tryEmit(event)
    }
}

data class SynapseProjectSnapshot(
    val activeWorkspaceName: String = "AME Android",
    val milestoneTag: String = "AME-002 SINGULARITY",
    val activeCapabilities: List<String> = listOf("RESONANCE", "BLOOM ULTRA", "PRISM ULTRA", "ORIGIN")
)

class SynapseProjectContext {
    private val _state = MutableStateFlow(SynapseProjectSnapshot())
    val state: StateFlow<SynapseProjectSnapshot> = _state.asStateFlow()

    fun updateWorkspace(workspaceName: String, milestoneTag: String) {
        _state.value = _state.value.copy(
            activeWorkspaceName = workspaceName,
            milestoneTag = milestoneTag
        )
    }
}

data class ChronosScheduleSnapshot(
    val nextScheduledLabel: String = "No timed routine imminent",
    val quietHoursActive: Boolean = false
)

class ChronosScheduleContext {
    private val _state = MutableStateFlow(ChronosScheduleSnapshot())
    val state: StateFlow<ChronosScheduleSnapshot> = _state.asStateFlow()

    fun updateSchedule(label: String, quietHours: Boolean) {
        _state.value = ChronosScheduleSnapshot(nextScheduledLabel = label, quietHoursActive = quietHours)
    }
}

/**
 * Synthesizes opt-in factual or stylistic learning candidates without storing raw secrets or audio.
 */
class ReflectEngine {
    fun buildLearningSuggestion(
        ownerQuery: String,
        preferredReply: String,
        targetClass: OriginTrainingClass
    ): OriginDatasetItem? {
        if (ownerQuery.isBlank() || preferredReply.isBlank()) return null
        return OriginDatasetItem(
            inputText = ownerQuery.trim(),
            preferredResponseHint = preferredReply.trim(),
            targetClass = targetClass
        )
    }
}

data class ResourceAllocationDecision(
    val trainingAllowed: Boolean,
    val blockingReason: String? = null
)

/**
 * Arbitrates compute & thermal budgets between foreground ANGELIC voice, local ORIGIN inference,
 * and background ORIGIN LEARN adapter training.
 */
class ResourceOrchestrator(
    private val eventBus: ReflexEventBus
) {
    private val _isTrainingActive = MutableStateFlow(false)
    val isTrainingActive: StateFlow<Boolean> = _isTrainingActive.asStateFlow()

    fun canRunBackgroundTraining(
        audioState: AudioSessionState,
        thermalStatus: Int
    ): ResourceAllocationDecision {
        if (audioState == AudioSessionState.LISTENING ||
            audioState == AudioSessionState.TRANSCRIBING ||
            audioState == AudioSessionState.SPEAKING ||
            audioState == AudioSessionState.WAKE_DETECTED
        ) {
            return ResourceAllocationDecision(
                trainingAllowed = false,
                blockingReason = "Paused: voice session ($audioState) owns audio/compute priority."
            )
        }
        if (thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return ResourceAllocationDecision(
                trainingAllowed = false,
                blockingReason = "Paused: thermal status ($thermalStatus) >= SEVERE."
            )
        }
        return ResourceAllocationDecision(trainingAllowed = true)
    }

    fun onVoiceOrThermalStateChanged(audioState: AudioSessionState, thermalStatus: Int) {
        if (!_isTrainingActive.value) return
        val decision = canRunBackgroundTraining(audioState, thermalStatus)
        if (!decision.trainingAllowed) {
            OriginNativeTrainer.requestAbort()
            _isTrainingActive.value = false
            eventBus.emit(ReflexEvent.TrainingPaused(decision.blockingReason ?: "Resource preemption"))
        }
    }

    fun markTrainingStarted() {
        _isTrainingActive.value = true
    }

    fun markTrainingFinished() {
        _isTrainingActive.value = false
    }
}

/**
 * HYPERMIND UNITY — Connects MNEMOSYNE/NEXUS, SYNAPSE, CHRONOS, REFLECT, REFLEX, ORIGIN, and PRISM
 * behind a single reactive coordinator.
 */
@Singleton
class HypermindCoordinator @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext appContext: android.content.Context,
    private val audioSessionCoordinator: AudioSessionCoordinator,
    private val originLocalEngine: OriginLocalEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val eventBus = ReflexEventBus()
    val synapse = SynapseProjectContext()
    val chronos = ChronosScheduleContext()
    val resourceOrchestrator = ResourceOrchestrator(eventBus)
    val reflexUltra = ReflexUltraEngine(java.io.File(appContext.filesDir, "hypermind_reflex_ledger.json"))
    val reflect = ReflectEngine()

    init {
        scope.launch {
            audioSessionCoordinator.snapshot.collect { snap ->
                val thermal = originLocalEngine.currentThermalStatus()
                resourceOrchestrator.onVoiceOrThermalStateChanged(
                    audioState = snap.state,
                    thermalStatus = thermal
                )
            }
        }
    }
}
