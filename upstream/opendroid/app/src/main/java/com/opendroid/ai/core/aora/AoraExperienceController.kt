package com.opendroid.ai.core.aora

import android.content.Context
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.cognition.EvolutionEdgeKind
import com.opendroid.ai.core.cognition.EvolutionEngine
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified LOVQ × AORA experience reducer & controller.
 *
 * Strictly observational/orchestration layer on top of [AudioSessionCoordinator] and [AgentLoop]:
 * never creates a second microphone owner or competing voice loop.
 */
@Singleton
class AoraExperienceController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: AudioSessionCoordinator,
    private val agentLoop: AgentLoop,
    private val settingsRepository: SettingsRepository,
    private val conversationRepository: ConversationRepository,
    private val lovqController: LovqSharedController,
    private val evolutionEngine: EvolutionEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _experience = MutableStateFlow(
        AoraExperienceState(
            voice = coordinator.snapshot.value,
            aora = coordinator.aoraSnapshot.value,
            overlayPermitted = AoraHardwareCapabilityAudit.canDrawOverlays(context)
        )
    )
    val experience: StateFlow<AoraExperienceState> = _experience.asStateFlow()

    private var transientJob: Job? = null
    private var transientToken: Long = 0L
    private var activeVoiceDictationSessionId: Long? = null
    private var pushToTalkSessionId: Long? = null
    private var lastAgentState: AgentState = AgentState.Idle

    init {
        scope.launch {
            coordinator.snapshot.collect { voiceSnap ->
                val amp = if (voiceSnap.state == AudioSessionState.SPEAKING) {
                    coordinator.playbackRmsLevel.value
                } else {
                    coordinator.micRmsLevel.value
                }
                rebuildSnapshot(voice = voiceSnap, amplitude = amp)
            }
        }
        scope.launch {
            coordinator.aoraSnapshot.collect { aoraSnap ->
                rebuildSnapshot(aora = aoraSnap)
            }
        }
        scope.launch {
            coordinator.micRmsLevel.collect { micRms ->
                val st = coordinator.snapshot.value.state
                if (st == AudioSessionState.LISTENING || st == AudioSessionState.TRANSCRIBING) {
                    rebuildSnapshot(amplitude = micRms)
                }
            }
        }
        scope.launch {
            coordinator.playbackRmsLevel.collect { playRms ->
                if (coordinator.snapshot.value.state == AudioSessionState.SPEAKING) {
                    rebuildSnapshot(amplitude = playRms)
                }
            }
        }
        scope.launch {
            settingsRepository.llmConfig.collect { cfg ->
                rebuildSnapshot(
                    edgeConfig = cfg.aoraEdgeConfig.normalized(),
                    overlayPermitted = AoraHardwareCapabilityAudit.canDrawOverlays(context)
                )
            }
        }
        scope.launch {
            agentLoop.agentState.collect { st ->
                handleAgentState(st)
            }
        }
        scope.launch {
            evolutionEngine.snapshot.collect { evo ->
                rebuildSnapshot(
                    pendingClarificationCount = evo.openCuriosityGaps,
                    activeMentorSessions = evo.activeMentorSessions
                )
            }
        }
        scope.launch {
            evolutionEngine.edgeEvents.collect { evt ->
                if (evt.kind == EvolutionEdgeKind.COMPLETE) {
                    val cleaned = _experience.value.tasks.filterNot { it.id.startsWith("evo_") }
                    rebuildSnapshot(
                        tasks = cleaned,
                        activeLearningLabel = "",
                        activeLearningDetail = ""
                    )
                    triggerTransientOutcome(EdgeActivityLighting.COMPLETE)
                } else {
                    val taskId = "evo_${evt.kind.name.lowercase(java.util.Locale.US)}"
                    val cleaned = _experience.value.tasks.filterNot { it.id == taskId } + AoraTaskSnapshot(
                        id = taskId,
                        label = evt.label.take(32),
                        startedAtMs = evt.timestampMs
                    )
                    rebuildSnapshot(
                        tasks = cleaned,
                        activeLearningLabel = evt.label,
                        activeLearningDetail = evt.detail
                    )
                }
            }
        }
    }

    fun refreshOverlayPermission() {
        refreshSystemFlags()
    }

    fun refreshSystemFlags() {
        val hw = AoraHardwareCapabilityAudit.inspect(context)
        rebuildSnapshot(
            overlayPermitted = AoraHardwareCapabilityAudit.canDrawOverlays(context),
            dndQuietActive = hw.dndQuietActive,
            powerSaveActive = hw.powerSaveActive
        )
    }

    fun setPanelOpen(open: Boolean) {
        rebuildSnapshot(panelOpen = open)
    }

    fun togglePanel() {
        rebuildSnapshot(panelOpen = !_experience.value.panelOpen)
    }

    fun upsertTask(id: String, label: String, progress: Float? = null) {
        val current = _experience.value.tasks.filterNot { it.id == id }
        val updated = current + AoraTaskSnapshot(
            id = id,
            label = label,
            progress = progress,
            startedAtMs = System.currentTimeMillis()
        )
        rebuildSnapshot(tasks = updated)
    }

    fun completeTask(id: String, succeeded: Boolean = true) {
        val remaining = _experience.value.tasks.filterNot { it.id == id }
        rebuildSnapshot(tasks = remaining)
        triggerTransientOutcome(if (succeeded) EdgeActivityLighting.COMPLETE else EdgeActivityLighting.ERROR)
    }

    fun onEdgeHandleTap() {
        refreshOverlayPermission()
        val snap = _experience.value
        when {
            snap.voice.state == AudioSessionState.SPEAKING -> coordinator.stopSpeaking()
            snap.voice.isMicActive -> {
                val sid = activeVoiceDictationSessionId ?: snap.voice.activeSessionId
                activeVoiceDictationSessionId = null
                coordinator.cancelDictation(sid)
            }
            snap.panelOpen -> setPanelOpen(false)
            else -> startAuthorizedVoiceQuery(openPanel = true)
        }
    }

    fun onEdgeHandleSwipeInward() {
        refreshOverlayPermission()
        setPanelOpen(true)
    }

    fun onEdgePanelMinimize() {
        // Minimize hides panel strictly without canceling ongoing tasks or voice/TTS sessions!
        setPanelOpen(false)
    }

    fun onEdgeHoldStart() {
        refreshOverlayPermission()
        if (_experience.value.voice.state == AudioSessionState.SPEAKING) {
            coordinator.stopSpeaking()
        }
        rebuildSnapshot(pushToTalkActive = true, panelOpen = true)
        val started = startAuthorizedVoiceQuery(openPanel = true)
        pushToTalkSessionId = started
    }

    fun onEdgeHoldRelease() {
        if (!_experience.value.pushToTalkActive) return
        rebuildSnapshot(pushToTalkActive = false)
        // Coordinator speech engine completes naturally on end-of-speech; tap Stop to force-stop.
    }

    fun onEdgeHoldCancel() {
        val sid = pushToTalkSessionId ?: activeVoiceDictationSessionId
        pushToTalkSessionId = null
        activeVoiceDictationSessionId = null
        rebuildSnapshot(pushToTalkActive = false)
        if (sid != null && sid > 0L) {
            coordinator.cancelDictation(sid)
        }
    }

    fun onEdgeStop() {
        activeVoiceDictationSessionId = null
        pushToTalkSessionId = null
        rebuildSnapshot(pushToTalkActive = false, panelOpen = false)
        coordinator.emergencyStop()
    }

    fun startAuthorizedVoiceQuery(openPanel: Boolean = false): Long {
        if (openPanel) setPanelOpen(true)
        coordinator.refreshMicPermission()
        if (!coordinator.snapshot.value.hasMicPermission) {
            triggerTransientOutcome(EdgeActivityLighting.ERROR)
            return 0L
        }
        val sessionId = coordinator.startDictation(
            onPartialResult = {},
            onResult = { query ->
                activeVoiceDictationSessionId = null
                pushToTalkSessionId = null
                if (query.isNotBlank()) {
                    scope.launch {
                        val curId = conversationRepository.sessions.firstOrNull()?.firstOrNull { it.isCurrent }?.id
                        agentLoop.processQuery(query.trim(), context, curId)
                    }
                }
            },
            onError = {
                activeVoiceDictationSessionId = null
                pushToTalkSessionId = null
                triggerTransientOutcome(EdgeActivityLighting.ERROR)
            }
        ) ?: 0L
        activeVoiceDictationSessionId = sessionId.takeIf { it != 0L }
        return sessionId
    }

    private fun handleAgentState(state: AgentState) {
        val prev = lastAgentState
        lastAgentState = state
        when (state) {
            is AgentState.ExecutingPlan -> {
                upsertTask("agent_plan", state.currentStepDesc.ifBlank { "Executing plan" }.take(32))
            }
            is AgentState.Thinking -> {
                upsertTask("agent_thinking", "Thinking...")
            }
            is AgentState.Idle -> {
                val hadPlan = prev is AgentState.ExecutingPlan || prev is AgentState.Thinking
                val cleaned = _experience.value.tasks.filterNot {
                    it.id.startsWith("agent_plan_") || it.id == "agent_thinking"
                }
                rebuildSnapshot(tasks = cleaned)
                if (hadPlan) {
                    triggerTransientOutcome(EdgeActivityLighting.COMPLETE)
                }
            }
            is AgentState.Error -> {
                val cleaned = _experience.value.tasks.filterNot {
                    it.id.startsWith("agent_plan_") || it.id == "agent_thinking"
                }
                rebuildSnapshot(tasks = cleaned)
                triggerTransientOutcome(EdgeActivityLighting.ERROR)
            }
            else -> Unit
        }
    }

    private fun triggerTransientOutcome(outcome: EdgeActivityLighting) {
        transientJob?.cancel()
        transientToken += 1L
        val token = transientToken
        rebuildSnapshot(pendingTransientOutcome = outcome)
        transientJob = scope.launch {
            delay(if (outcome == EdgeActivityLighting.COMPLETE) 1500L else 1200L)
            if (token == transientToken && _experience.value.pendingTransientOutcome == outcome) {
                rebuildSnapshot(pendingTransientOutcome = null)
            }
        }
    }

    private fun rebuildSnapshot(
        voice: AudioSessionSnapshot = _experience.value.voice,
        aora: AoraStatusSnapshot = _experience.value.aora,
        panelOpen: Boolean = _experience.value.panelOpen,
        pushToTalkActive: Boolean = _experience.value.pushToTalkActive,
        pendingTransientOutcome: EdgeActivityLighting? = _experience.value.pendingTransientOutcome,
        tasks: List<AoraTaskSnapshot> = _experience.value.tasks,
        amplitude: Float = _experience.value.audioAmplitude,
        overlayPermitted: Boolean = _experience.value.overlayPermitted,
        dndQuietActive: Boolean = _experience.value.dndQuietActive,
        powerSaveActive: Boolean = _experience.value.powerSaveActive,
        edgeConfig: AoraEdgeConfig = _experience.value.edgeConfig,
        activeLearningLabel: String = _experience.value.activeLearningLabel,
        activeLearningDetail: String = _experience.value.activeLearningDetail,
        pendingClarificationCount: Int = _experience.value.pendingClarificationCount,
        activeMentorSessions: Int = _experience.value.activeMentorSessions
    ) {
        val nextActivity = AoraExperienceReducer.reduceActivity(
            voice = voice,
            aora = aora,
            tasks = tasks,
            panelOpen = panelOpen,
            pendingTransient = pendingTransientOutcome,
            config = edgeConfig,
            dndQuietActive = dndQuietActive,
            powerSaveActive = powerSaveActive
        )
        val pose = lovqController.pose.value
        _experience.value = _experience.value.copy(
            voice = voice,
            aora = aora,
            panelOpen = panelOpen,
            pushToTalkActive = pushToTalkActive,
            pendingTransientOutcome = pendingTransientOutcome,
            activity = nextActivity,
            tasks = tasks,
            emotionName = pose.expressionName,
            audioAmplitude = amplitude.coerceIn(0f, 1f),
            overlayPermitted = overlayPermitted,
            dndQuietActive = dndQuietActive,
            powerSaveActive = powerSaveActive,
            edgeConfig = edgeConfig,
            sessionId = voice.activeSessionId,
            activeLearningLabel = activeLearningLabel,
            activeLearningDetail = activeLearningDetail,
            pendingClarificationCount = pendingClarificationCount,
            activeMentorSessions = activeMentorSessions
        )
    }
}
