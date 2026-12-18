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
    private var autoMinimizeJob: Job? = null
    private var panelOpenedByVoiceTurn: Boolean = false
    private var activeVoiceDictationSessionId: Long? = null
    private var pushToTalkSessionId: Long? = null
    private var lastAgentState: AgentState = AgentState.Idle
    private var lastObservedVoiceState: AudioSessionState = AudioSessionState.DISABLED
    private var lastWakeFlashSessionId: Long = -1L
    private var currentWakeFlashNonce: Long = 0L
    private var currentTransitionNonce: Long = 0L
    private var latestStreamReplyText: String = ""
    private var latestUserCommandText: String = ""
    private var latestRawTranscriptText: String = ""
    private var latestActionStatusText: String = ""
    private var latestUnderstandingStage: String = ""
    private var latestSpokenCharEndIndex: Int = 0
    private var latestPlaybackInterrupted: Boolean = false
    private var lastUtteranceTrackedId: String? = null
    private var activeTurnUserMsgId: String? = null

    init {
        scope.launch {
            coordinator.snapshot.collect { voiceSnap ->
                val amp = if (voiceSnap.state == AudioSessionState.SPEAKING) {
                    coordinator.playbackRmsLevel.value
                } else {
                    coordinator.micRmsLevel.value
                }
                val prevVoiceState = lastObservedVoiceState
                val enteringWake = voiceSnap.state == AudioSessionState.WAKE_DETECTED &&
                    prevVoiceState != AudioSessionState.WAKE_DETECTED
                val enteringVoiceQuery = voiceSnap.state == AudioSessionState.LISTENING &&
                    voiceSnap.listeningMode == com.opendroid.ai.core.voice.ListeningMode.VOICE_QUERY &&
                    prevVoiceState != AudioSessionState.LISTENING
                val enteringWakeOrVoice = enteringWake || enteringVoiceQuery
                lastObservedVoiceState = voiceSnap.state

                // Trigger exactly one wake flash per verified wake turn/session (never duplicate).
                val aoraLastActMs = coordinator.aoraSnapshot.value.lastActivationEpochMs
                val wakeFromCoordinator = enteringWake ||
                    (enteringVoiceQuery &&
                        aoraLastActMs > 0L &&
                        (System.currentTimeMillis() - aoraLastActMs) < 1_800L &&
                        voiceSnap.activeSessionId != lastWakeFlashSessionId)

                if (enteringWakeOrVoice) {
                    autoMinimizeJob?.cancel()
                    panelOpenedByVoiceTurn = true
                    latestStreamReplyText = ""
                    latestUserCommandText = ""
                    latestRawTranscriptText = ""
                    latestActionStatusText = ""
                    latestSpokenCharEndIndex = 0
                    latestPlaybackInterrupted = false
                }
                if (wakeFromCoordinator && voiceSnap.activeSessionId != lastWakeFlashSessionId) {
                    lastWakeFlashSessionId = voiceSnap.activeSessionId
                    currentWakeFlashNonce += 1L
                    triggerTransientOutcome(EdgeActivityLighting.WAKE_VERIFIED)
                } else if (voiceSnap.state == AudioSessionState.INTERRUPTED &&
                    prevVoiceState != AudioSessionState.INTERRUPTED
                ) {
                    latestPlaybackInterrupted = true
                    triggerTransientOutcome(EdgeActivityLighting.INTERRUPTED)
                } else if (voiceSnap.state == AudioSessionState.SPEAKING &&
                    _experience.value.pendingTransientOutcome == EdgeActivityLighting.WAKE_VERIFIED
                ) {
                    // Cancel stale wake flash if turn already progressed into speaking.
                    transientJob?.cancel()
                    rebuildSnapshot(pendingTransientOutcome = null)
                }

                val livePartial = voiceSnap.partialTranscript.trim()
                if (livePartial.isNotEmpty() && voiceSnap.state == AudioSessionState.LISTENING) {
                    latestRawTranscriptText = livePartial
                }
                latestUnderstandingStage = computeUnderstandingStage(
                    voiceState = voiceSnap.state,
                    agentState = lastAgentState,
                    playbackStage = coordinator.playbackStatus.value.stage
                )

                val settledBackToReady = voiceSnap.state in setOf(AudioSessionState.STANDBY, AudioSessionState.DISABLED) &&
                    prevVoiceState in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING, AudioSessionState.THINKING, AudioSessionState.SPEAKING)
                rebuildSnapshot(
                    voice = voiceSnap,
                    amplitude = amp,
                    vadSpeechActive = if (voiceSnap.state == AudioSessionState.LISTENING) {
                        coordinator.aoraSnapshot.value.metrics.vadActive || amp > 0.018f
                    } else {
                        false
                    },
                    panelOpen = if (enteringWakeOrVoice) true else _experience.value.panelOpen,
                    panelExpanded = if (enteringWakeOrVoice) true else _experience.value.panelExpanded,
                    userPartialTranscript = when (voiceSnap.state) {
                        AudioSessionState.LISTENING -> livePartial
                        AudioSessionState.STANDBY, AudioSessionState.DISABLED -> ""
                        else -> _experience.value.userPartialTranscript
                    },
                    finalCommandText = latestUserCommandText,
                    rawTranscript = latestRawTranscriptText,
                    understandingStage = latestUnderstandingStage,
                    actionStatusText = latestActionStatusText,
                    streamingResponseText = latestStreamReplyText,
                    spokenCharEndIndex = latestSpokenCharEndIndex,
                    playbackInterrupted = latestPlaybackInterrupted
                )
                if (settledBackToReady && lastAgentState is AgentState.Idle) {
                    scheduleAutoMinimizeAfterTurnLocked()
                }
            }
        }
        scope.launch {
            coordinator.playbackStatus.collect { pb ->
                if (pb.activeUtteranceId != null && pb.activeUtteranceId != lastUtteranceTrackedId) {
                    lastUtteranceTrackedId = pb.activeUtteranceId
                    latestSpokenCharEndIndex = 0
                    latestPlaybackInterrupted = false
                }
                latestSpokenCharEndIndex = computeSpokenOffset(
                    displayedReply = latestStreamReplyText,
                    activeClause = pb.activeClauseText,
                    completedChars = pb.completedSpokenCharCount
                )
                latestUnderstandingStage = computeUnderstandingStage(
                    voiceState = coordinator.snapshot.value.state,
                    agentState = lastAgentState,
                    playbackStage = pb.stage
                )
                rebuildSnapshot(
                    understandingStage = latestUnderstandingStage,
                    spokenCharEndIndex = latestSpokenCharEndIndex,
                    playbackInterrupted = latestPlaybackInterrupted
                )
            }
        }
        scope.launch {
            conversationRepository.conversations.collect { messages ->
                val lastUser = messages.lastOrNull { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER }
                val lastAgent = messages.lastOrNull { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT }
                val userIdx = if (lastUser != null) messages.indexOfLast { it.id == lastUser.id } else -1
                val agentIdx = if (lastAgent != null) messages.indexOfLast { it.id == lastAgent.id } else -1

                if (lastUser != null && lastUser.id != activeTurnUserMsgId) {
                    activeTurnUserMsgId = lastUser.id
                    latestUserCommandText = lastUser.text
                    if (latestRawTranscriptText.isBlank()) {
                        latestRawTranscriptText = lastUser.text
                    }
                }
                if (lastAgent != null && agentIdx > userIdx) {
                    latestStreamReplyText = com.opendroid.ai.core.personality.EnglishOutputPolicy.enforceAssistantText(
                        lastAgent.text,
                        lastAgent.text
                    )
                    latestSpokenCharEndIndex = latestSpokenCharEndIndex.coerceAtMost(latestStreamReplyText.length)
                }
                rebuildSnapshot(
                    finalCommandText = latestUserCommandText,
                    rawTranscript = latestRawTranscriptText,
                    streamingResponseText = latestStreamReplyText,
                    spokenCharEndIndex = latestSpokenCharEndIndex
                )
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
                    rebuildSnapshot(
                        amplitude = micRms,
                        vadSpeechActive = micRms > 0.018f
                    )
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
        if (!open) {
            autoMinimizeJob?.cancel()
            panelOpenedByVoiceTurn = false
        }
        rebuildSnapshot(panelOpen = open)
    }

    fun togglePanelExpanded() {
        rebuildSnapshot(panelExpanded = !_experience.value.panelExpanded)
    }

    fun setPanelExpanded(expanded: Boolean) {
        rebuildSnapshot(panelExpanded = expanded)
    }

    fun allowPendingActionOnce() {
        val pending = _experience.value.pendingApproval ?: return
        val currentProposed = (agentLoop.agentState.value as? AgentState.PlanProposed)?.plan?.planId
        if (currentProposed != pending.planId) {
            rebuildSnapshot(pendingApproval = null)
            return
        }
        latestActionStatusText = "Opening ${pending.targetLabel}..."
        rebuildSnapshot(actionStatusText = latestActionStatusText, pendingApproval = null)
        agentLoop.approveProposedPlanScoped(context, pending.planId, scopedLaunchKey = null)
    }

    fun rememberPendingAction() {
        val pending = _experience.value.pendingApproval ?: return
        val currentProposed = (agentLoop.agentState.value as? AgentState.PlanProposed)?.plan?.planId
        if (currentProposed != pending.planId) {
            rebuildSnapshot(pendingApproval = null)
            return
        }
        val scopedKey = when {
            pending.targetPackage != null && pending.actionName == "OPEN_APP" ->
                "OPEN_APP:${pending.targetPackage.lowercase()}"
            pending.actionName == "OPEN_BROWSER" || pending.actionName == "WEB_SEARCH" ->
                pending.actionName
            else -> null
        }
        latestActionStatusText = "Remembered & running ${pending.targetLabel}..."
        rebuildSnapshot(actionStatusText = latestActionStatusText, pendingApproval = null)
        agentLoop.approveProposedPlanScoped(context, pending.planId, scopedLaunchKey = scopedKey)
    }

    fun denyPendingAction() {
        val pending = _experience.value.pendingApproval ?: return
        latestActionStatusText = "Cancelled ${pending.targetLabel}."
        rebuildSnapshot(actionStatusText = latestActionStatusText, pendingApproval = null)
        agentLoop.rejectProposedPlan(pending.planId)
    }

    fun selectDisambiguatedApp(
        candidatePackage: String,
        candidateLabel: String,
        rememberChoice: Boolean = false
    ) {
        val pending = _experience.value.pendingApproval ?: return
        val currentProposed = (agentLoop.agentState.value as? AgentState.PlanProposed)?.plan?.planId
        if (currentProposed != pending.planId) {
            rebuildSnapshot(pendingApproval = null)
            return
        }
        latestActionStatusText = "Opening $candidateLabel..."
        rebuildSnapshot(actionStatusText = latestActionStatusText, pendingApproval = null)
        agentLoop.resolveAmbiguousAppLaunch(
            context = context,
            planId = pending.planId,
            candidatePackage = candidatePackage,
            candidateLabel = candidateLabel,
            rememberChoice = rememberChoice
        )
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
        autoMinimizeJob?.cancel()
        panelOpenedByVoiceTurn = false
        refreshOverlayPermission()
        setPanelOpen(true)
    }

    fun onEdgePanelMinimize() {
        // Minimize hides panel strictly without canceling ongoing tasks or voice/TTS sessions!
        autoMinimizeJob?.cancel()
        panelOpenedByVoiceTurn = false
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
            is AgentState.Listening -> {
                latestUnderstandingStage = "Listening..."
                rebuildSnapshot(panelOpen = true, understandingStage = latestUnderstandingStage, pendingApproval = null)
            }
            is AgentState.ExecutingPlan -> {
                latestActionStatusText = state.currentStepDesc.ifBlank { "Executing action" }.take(48)
                latestUnderstandingStage = "Running action..."
                upsertTask("agent_plan", latestActionStatusText.take(32))
                rebuildSnapshot(
                    actionStatusText = latestActionStatusText,
                    understandingStage = latestUnderstandingStage,
                    pendingApproval = null
                )
            }
            is AgentState.Thinking -> {
                latestUnderstandingStage = "Understanding..."
                upsertTask("agent_thinking", "Thinking...")
                rebuildSnapshot(understandingStage = latestUnderstandingStage)
            }
            is AgentState.PlanProposed -> {
                val approvalCard = buildPendingApproval(
                    plan = state.plan,
                    conversationSessionId = agentLoop.proposedPlanSessionId.value.orEmpty(),
                    interactionSessionId = _experience.value.sessionId
                )
                latestActionStatusText = approvalCard.actionTitle
                latestUnderstandingStage = if (approvalCard.disambiguationOptions.isNotEmpty()) {
                    "Choose app"
                } else {
                    "Permission requested"
                }
                rebuildSnapshot(
                    panelOpen = true,
                    panelExpanded = true,
                    actionStatusText = latestActionStatusText,
                    understandingStage = latestUnderstandingStage,
                    pendingApproval = approvalCard
                )
            }
            is AgentState.Speaking -> {
                val spoken = com.opendroid.ai.core.personality.EnglishOutputPolicy.enforceAssistantText(state.text, state.text)
                if (spoken.isNotBlank()) {
                    latestStreamReplyText = spoken
                }
                latestUnderstandingStage = "Speaking"
                rebuildSnapshot(
                    streamingResponseText = latestStreamReplyText,
                    understandingStage = latestUnderstandingStage,
                    pendingApproval = null
                )
            }
            is AgentState.Idle -> {
                val hadCompletion = (prev is AgentState.ExecutingPlan ||
                    prev is AgentState.Thinking ||
                    prev is AgentState.Speaking) &&
                    coordinator.snapshot.value.state != AudioSessionState.INTERRUPTED
                val cleaned = _experience.value.tasks.filterNot {
                    it.id == "agent_plan" || it.id.startsWith("agent_plan_") || it.id == "agent_thinking"
                }
                latestUnderstandingStage = computeUnderstandingStage(
                    voiceState = coordinator.snapshot.value.state,
                    agentState = state,
                    playbackStage = coordinator.playbackStatus.value.stage
                )
                rebuildSnapshot(
                    tasks = cleaned,
                    understandingStage = latestUnderstandingStage,
                    pendingApproval = null
                )
                if (hadCompletion) {
                    triggerTransientOutcome(EdgeActivityLighting.COMPLETE)
                    scheduleAutoMinimizeAfterTurnLocked()
                }
            }
            is AgentState.Error -> {
                val cleaned = _experience.value.tasks.filterNot {
                    it.id == "agent_plan" || it.id.startsWith("agent_plan_") || it.id == "agent_thinking"
                }
                latestActionStatusText = com.opendroid.ai.core.personality.EnglishOutputPolicy.enforceAssistantText(
                    state.message,
                    "Something interrupted that action."
                )
                rebuildSnapshot(
                    tasks = cleaned,
                    actionStatusText = latestActionStatusText,
                    understandingStage = "Needs attention",
                    pendingApproval = null
                )
                triggerTransientOutcome(EdgeActivityLighting.ERROR)
            }
        }
    }

    private fun buildPendingApproval(
        plan: com.opendroid.ai.data.models.Plan,
        conversationSessionId: String,
        interactionSessionId: Long
    ): PendingEdgeApproval {
        val first = plan.steps.firstOrNull()
        val action = first?.action?.uppercase().orEmpty()
        val targetLabel = first?.params?.get("appName")?.takeIf { it.isNotBlank() }
            ?: if (action == "OPEN_BROWSER") "Chrome" else plan.goal.take(36)
        val targetPackage = first?.params?.get("packageName")?.takeIf { it.isNotBlank() }
        val rawOptions = first?.params?.get("disambiguateOptions").orEmpty()
        val disambig = rawOptions.split('|').mapNotNull { entry ->
            val parts = entry.split("::")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0] to parts[1] else null
        }
        val ordinaryLaunch = action in setOf("OPEN_APP", "OPEN_BROWSER", "WEB_SEARCH")
        val title = when {
            disambig.isNotEmpty() -> "Which app for \"$targetLabel\"?"
            action == "OPEN_APP" -> "Open $targetLabel?"
            action == "OPEN_BROWSER" -> "Open Chrome browser?"
            action == "WEB_SEARCH" -> "Search Chrome for ${first?.params?.get("query").orEmpty().take(28)}?"
            else -> plan.goal.take(44)
        }
        val consequences = when {
            disambig.isNotEmpty() -> "Select which installed app Ameila should launch."
            action == "OPEN_APP" -> "Launches $targetLabel on your phone."
            action == "OPEN_BROWSER" -> "Opens Chrome in a new task."
            action == "WEB_SEARCH" -> "Opens Google search in your browser."
            else -> com.opendroid.ai.core.agent.PlanApprovalSummary.stepLines(plan).joinToString("; ").take(100)
        }
        val allowRemember = ordinaryLaunch &&
            disambig.isEmpty() &&
            !com.opendroid.ai.core.agent.ActionSchema.isNeverAutoApprove(action)

        return PendingEdgeApproval(
            planId = plan.planId,
            conversationSessionId = conversationSessionId,
            interactionSessionId = interactionSessionId,
            actionName = action,
            actionTitle = title,
            targetLabel = targetLabel,
            targetPackage = targetPackage,
            consequences = consequences,
            allowRemember = allowRemember,
            isOrdinaryAppLaunch = ordinaryLaunch,
            disambiguationOptions = disambig
        )
    }

    private fun computeUnderstandingStage(
        voiceState: AudioSessionState,
        agentState: AgentState,
        playbackStage: com.opendroid.ai.core.voice.VoicePlaybackStage
    ): String = when {
        agentState is AgentState.PlanProposed -> "Permission requested"
        agentState is AgentState.ExecutingPlan -> "Running action"
        voiceState == AudioSessionState.WAKE_DETECTED -> "Heard Ameila"
        voiceState == AudioSessionState.LISTENING -> "Listening..."
        voiceState == AudioSessionState.TRANSCRIBING -> "Understanding..."
        voiceState == AudioSessionState.THINKING || agentState is AgentState.Thinking -> "Thinking..."
        playbackStage == com.opendroid.ai.core.voice.VoicePlaybackStage.SPEAKING ||
            voiceState == AudioSessionState.SPEAKING -> "Speaking"
        else -> "Ready"
    }

    private fun computeSpokenOffset(
        displayedReply: String,
        activeClause: String?,
        completedChars: Int
    ): Int {
        if (displayedReply.isBlank()) return 0
        val clause = activeClause?.trim().orEmpty()
        if (clause.length >= 3) {
            val found = displayedReply.indexOf(clause, startIndex = (completedChars - clause.length - 8).coerceAtLeast(0), ignoreCase = true)
            if (found >= 0) {
                return (found + clause.length).coerceAtMost(displayedReply.length)
            }
        }
        return completedChars.coerceIn(0, displayedReply.length)
    }

    private fun triggerTransientOutcome(outcome: EdgeActivityLighting) {
        transientJob?.cancel()
        transientToken += 1L
        val token = transientToken
        val holdMs = when (outcome) {
            EdgeActivityLighting.WAKE_VERIFIED -> LumenRenderer.WAKE_FLASH_DURATION_MS
            EdgeActivityLighting.COMPLETE -> LumenRenderer.COMPLETE_FLASH_DURATION_MS + 120L
            EdgeActivityLighting.ERROR -> LumenRenderer.ERROR_PULSE_DURATION_MS + 120L
            EdgeActivityLighting.INTERRUPTED -> LumenRenderer.INTERRUPTED_DECAY_DURATION_MS + 60L
            else -> 900L
        }
        rebuildSnapshot(pendingTransientOutcome = outcome)
        transientJob = scope.launch {
            delay(holdMs)
            if (token == transientToken && _experience.value.pendingTransientOutcome == outcome) {
                rebuildSnapshot(pendingTransientOutcome = null)
            }
        }
    }

    private fun scheduleAutoMinimizeAfterTurnLocked() {
        if (!panelOpenedByVoiceTurn) return
        val voiceState = coordinator.snapshot.value.state
        if (voiceState in setOf(
                AudioSessionState.WAKE_DETECTED,
                AudioSessionState.LISTENING,
                AudioSessionState.TRANSCRIBING,
                AudioSessionState.SPEAKING
            )
        ) {
            return
        }
        if (_experience.value.pendingApproval != null) return
        autoMinimizeJob?.cancel()
        autoMinimizeJob = scope.launch {
            delay(AUTO_MINIMIZE_AFTER_TURN_MS)
            val snap = _experience.value
            val voiceStillBusy = snap.voice.state in setOf(
                AudioSessionState.WAKE_DETECTED,
                AudioSessionState.LISTENING,
                AudioSessionState.TRANSCRIBING,
                AudioSessionState.SPEAKING
            )
            if (panelOpenedByVoiceTurn && !voiceStillBusy && snap.pendingApproval == null && snap.tasks.isEmpty()) {
                panelOpenedByVoiceTurn = false
                rebuildSnapshot(panelOpen = false, userPartialTranscript = "")
            }
        }
    }

    companion object {
        private const val AUTO_MINIMIZE_AFTER_TURN_MS = 2_200L
    }

    private fun rebuildSnapshot(
        voice: AudioSessionSnapshot = _experience.value.voice,
        aora: AoraStatusSnapshot = _experience.value.aora,
        panelOpen: Boolean = _experience.value.panelOpen,
        panelExpanded: Boolean = _experience.value.panelExpanded,
        pushToTalkActive: Boolean = _experience.value.pushToTalkActive,
        pendingTransientOutcome: EdgeActivityLighting? = _experience.value.pendingTransientOutcome,
        tasks: List<AoraTaskSnapshot> = _experience.value.tasks,
        amplitude: Float = _experience.value.audioAmplitude,
        vadSpeechActive: Boolean = _experience.value.vadSpeechActive,
        overlayPermitted: Boolean = _experience.value.overlayPermitted,
        dndQuietActive: Boolean = _experience.value.dndQuietActive,
        powerSaveActive: Boolean = _experience.value.powerSaveActive,
        edgeConfig: AoraEdgeConfig = _experience.value.edgeConfig,
        activeLearningLabel: String = _experience.value.activeLearningLabel,
        activeLearningDetail: String = _experience.value.activeLearningDetail,
        pendingClarificationCount: Int = _experience.value.pendingClarificationCount,
        activeMentorSessions: Int = _experience.value.activeMentorSessions,
        userPartialTranscript: String = _experience.value.userPartialTranscript,
        finalCommandText: String = _experience.value.finalCommandText,
        rawTranscript: String = _experience.value.rawTranscript,
        understandingStage: String = _experience.value.understandingStage,
        actionStatusText: String = _experience.value.actionStatusText,
        streamingResponseText: String = _experience.value.streamingResponseText,
        spokenCharEndIndex: Int = _experience.value.spokenCharEndIndex,
        playbackInterrupted: Boolean = _experience.value.playbackInterrupted,
        pendingApproval: PendingEdgeApproval? = _experience.value.pendingApproval
    ) {
        val prevActivity = _experience.value.activity
        val nextActivity = AoraExperienceReducer.reduceActivity(
            voice = voice,
            aora = aora,
            tasks = tasks,
            panelOpen = panelOpen,
            pendingTransient = pendingTransientOutcome,
            config = edgeConfig,
            dndQuietActive = dndQuietActive,
            powerSaveActive = powerSaveActive,
            hasPendingApproval = pendingApproval != null,
            activeMentorSessions = activeMentorSessions,
            agentThinking = lastAgentState is AgentState.Thinking
        )
        if (nextActivity != prevActivity) {
            currentTransitionNonce += 1L
        }
        val pose = lovqController.pose.value
        _experience.value = _experience.value.copy(
            voice = voice,
            aora = aora,
            panelOpen = panelOpen,
            panelExpanded = panelExpanded,
            pushToTalkActive = pushToTalkActive,
            pendingTransientOutcome = pendingTransientOutcome,
            activity = nextActivity,
            tasks = tasks,
            emotionName = pose.expressionName,
            audioAmplitude = amplitude.coerceIn(0f, 1f),
            vadSpeechActive = vadSpeechActive,
            overlayPermitted = overlayPermitted,
            dndQuietActive = dndQuietActive,
            powerSaveActive = powerSaveActive,
            edgeConfig = edgeConfig,
            sessionId = voice.activeSessionId,
            wakeFlashNonce = currentWakeFlashNonce,
            wakeFlashSessionId = lastWakeFlashSessionId,
            transitionNonce = currentTransitionNonce,
            activeLearningLabel = activeLearningLabel,
            activeLearningDetail = activeLearningDetail,
            pendingClarificationCount = pendingClarificationCount,
            activeMentorSessions = activeMentorSessions,
            userPartialTranscript = userPartialTranscript,
            finalCommandText = finalCommandText,
            rawTranscript = rawTranscript,
            understandingStage = understandingStage,
            actionStatusText = actionStatusText,
            streamingResponseText = streamingResponseText,
            spokenCharEndIndex = spokenCharEndIndex,
            playbackInterrupted = playbackInterrupted,
            pendingApproval = pendingApproval
        )
    }
}
