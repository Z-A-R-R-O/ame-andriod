package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.PlanApprovalSummary
import com.opendroid.ai.core.aora.AoraAdaptiveEchoPolicy
import com.opendroid.ai.core.aora.AoraEnergyMetrics
import com.opendroid.ai.core.aora.AoraState
import com.opendroid.ai.core.aora.AoraStatusSnapshot
import com.opendroid.ai.core.lovq.LovqCatalog
import com.opendroid.ai.core.lovq.LovqOutputEnvelopeBridge
import com.opendroid.ai.core.lovq.LovqSharedController
import com.opendroid.ai.core.lovq.LovqState
import com.opendroid.ai.data.models.Plan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.sqrt

/**
 * Single-owner coordinator for all Ame audio sessions, microphone access, TTS playback,
 * wake-word standby, and hands-free approval listening.
 *
 * All state transitions are serialized via [executionLock] with reentrancy queueing so
 * synchronous callbacks never observe or mutate half-transitioned state. Logical audio
 * ownership ([LogicalAudioOwner]) is explicitly tracked separately from actual Android
 * microphone capture ([MicOwner]).
 */
class AudioSessionCoordinator(
    private val wakeWordEngine: WakeWordEnginePort,
    private val speechEngine: SpeechRecognitionPort,
    private val ttsEngine: TextToSpeechPort,
    private val audioFocusController: AudioFocusController,
    private val audioRouteMonitor: AudioRouteMonitor,
    private val micPermissionChecker: MicPermissionChecker,
    private val pendingApprovalListen: PendingApprovalListen = PendingApprovalListen(),
    private val approvalListenGate: ApprovalListenGate = ApprovalListenGate(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val amplitudeMonitor: AudioAmplitudeMonitor? = null,
    private val pipelineTracer: VoicePipelineTracer? = null,
    private val lovqController: LovqSharedController? = null,
    private val delayedTurnScheduler: (delayMs: Long, action: () -> Unit) -> Unit = { delayMs, action ->
        val mainHandler = runCatching { android.os.Handler(android.os.Looper.getMainLooper()) }.getOrNull()
        if (mainHandler != null) {
            mainHandler.postDelayed(action, delayMs)
        } else {
            Thread({
                runCatching { Thread.sleep(delayMs) }
                action()
            }, "AmeContinuousDelay").apply { isDaemon = true }.start()
        }
    },
    private val speechTurnTimeoutMs: Long = DEFAULT_SPEECH_TURN_TIMEOUT_MS,
    private val ttsTurnTimeoutMs: Long = DEFAULT_TTS_TURN_TIMEOUT_MS
) {

    private sealed class PostSpeechAction {
        data class StartVoiceQuery(
            val onQuery: (String) -> Unit,
            val onError: (String) -> Unit
        ) : PostSpeechAction()

        data class StartApprovalListen(
            val planId: String,
            val deadlineMs: Long,
            val onUtterance: (planId: String, utterance: String) -> Unit,
            val onError: (String) -> Unit
        ) : PostSpeechAction()
    }

    private val executionLock = ReentrantLock()
    private val pendingQueue = ArrayDeque<() -> Unit>()
    private var draining = false

    private val _snapshot = MutableStateFlow(
        AudioSessionSnapshot(hasMicPermission = runCatching { micPermissionChecker.hasRecordAudioPermission() }.getOrDefault(false))
    )
    val snapshot: StateFlow<AudioSessionSnapshot> = _snapshot.asStateFlow()

    private val _state = MutableStateFlow(AudioSessionState.DISABLED)
    val state: StateFlow<AudioSessionState> = _state.asStateFlow()

    private val _playbackStatus = MutableStateFlow(VoicePlaybackStatus())
    val playbackStatus: StateFlow<VoicePlaybackStatus> = _playbackStatus.asStateFlow()

    private val _transitionHistory = MutableStateFlow<List<AudioStateTransition>>(emptyList())
    val transitionHistory: StateFlow<List<AudioStateTransition>> = _transitionHistory.asStateFlow()

    private val _aoraSnapshot = MutableStateFlow(AoraStatusSnapshot())
    val aoraSnapshot: StateFlow<AoraStatusSnapshot> = _aoraSnapshot.asStateFlow()

    private val fallbackAmplitude = MutableStateFlow(0f)
    val micRmsLevel: StateFlow<Float> = amplitudeMonitor?.rmsLevel ?: fallbackAmplitude.asStateFlow()
    private val _playbackRmsLevel = MutableStateFlow(0f)
    val playbackRmsLevel: StateFlow<Float> = _playbackRmsLevel.asStateFlow()
    val voiceLatencySnapshot: StateFlow<VoiceLatencySnapshot?> =
        pipelineTracer?.latestSnapshot ?: MutableStateFlow<VoiceLatencySnapshot?>(null).asStateFlow()

    // Serialized runtime bookkeeping guarded strictly by [executionLock].
    private var serviceActive = false
    private var wakeOptInEnabled = false
    private var continuousModeEnabled = false
    private var continuousConversationArmed = false
    private var continuousTurnToken = 0L
    private var wakeGreetingText: String = DEFAULT_WAKE_GREETING
    private var emergencyStopped = false
    private var screenLocked = false
    private var batterySaverActive = false
    private var speechProviderMode = SpeechProviderMode.AUTO
    private var activeSpeechBackend = ActiveSpeechBackend.NONE

    // AORA-003 / AORA-005 always-on & ECHO window state (strictly guarded by [executionLock]).
    private var aoraAllowScreenOffStandby = false
    private var aoraTempSuspended = false
    private var aoraSuspendReason: String? = null
    private var aoraAdaptiveEchoEnabled = true
    private var aoraInEchoWindow = false
    private var aoraEchoTargetMs = 0L
    private var aoraEchoExpiresAtMs = 0L
    private var aoraEchoToken = 0L
    private var aoraRecentTurnsCount = 0
    private var aoraLastDetectedPhrase: String? = null
    private var aoraLastActivationEpochMs = 0L
    private var aoraLastIgnitionLatencyMs = 0L
    private var aoraRecovering = false
    private var aoraInForegroundApp = true
    private var aoraIsolatedSentinelEnabled = true
    private var aoraIsolatedSentinelRunning = false
    private var externalSentinelHandlesStandby = false
    private var aoraIsDefaultAssistant = false
    private var aoraIgnoringBatteryOptimizations = false
    private var aoraBatteryLevelPct: Int? = null
    private var aoraThermalZone: ThermalZone = ThermalZone.COOL
    private var aoraAvailableRamMb: Long = 4_096L
    private var aoraSentinelPssMb: Double? = null
    private var aoraExternalMetrics: AoraEnergyMetrics? = null

    private var currentPriority = AudioPriority.IDLE
    private var sessionEpoch = 0L
    private var activeTurnId: String? = null
    private var activeDeadlineToken = 0L
    private var speechSessionToken = 0L
    private var wakeSessionToken = 0L
    private var wakeSessionEpoch = 0L
    private var activeSpeechCallbacksSessionId = 0L
    private var pendingVoiceQueryResult: ((String) -> Unit)? = null
    private var pendingVoiceQueryError: ((String) -> Unit)? = null
    private var activeApprovalPlanId: String? = null
    private var activeApprovalDeadlineMs: Long = 0L
    private var activeApprovalResult: ((String, String) -> Unit)? = null

    private var activeTtsUtteranceId: String? = null
    private var activeTtsEpoch: Long = 0L
    private var activeTtsTurnId: String? = null
    private var activePlaybackMessageId: String? = null
    private var audioRouteMonitorStarted = false
    private var ttsPlaybackActive = false
    private var ttsResourcesReleased = true
    private var ttsPausedForFocus = false
    private var ttsPausedUtteranceId: String? = null
    private var ttsPausedAtMs: Long = 0L
    private var postSpeechAction: PostSpeechAction? = null
    private var activeLovqVoiceSessionId: Long? = null
    private var activeLovqSpeechEmotion: String = "warm"
    private var activeLovqTextHint: String = ""

    private var lastAgentState: AgentState = AgentState.Idle
    private var lastPromptedPlan: Plan? = null
    private var armedApprovalPlanId: String? = null
    private var armedApprovalDeadlineMs: Long = 0L
    private var lastAudioFocusStatus: AudioFocusStatus = AudioFocusStatus.NONE
    private var lastRoute: AudioRoute = AudioRoute.BUILTIN

    private var serviceWakeQueryHandler: ((String) -> Unit)? = null
    private var serviceWakeErrorHandler: ((String) -> Unit)? = null
    private var serviceApprovalResultHandler: ((String, String) -> Unit)? = null
    private var serviceApprovalErrorHandler: ((String) -> Unit)? = null
    private var continuousQueryHandler: ((String) -> Unit)? = null
    private var continuousErrorHandler: ((String) -> Unit)? = null

    init {
        ttsEngine.onCompletionListener = { utteranceId ->
            onTtsPlaybackFinished(utteranceId, resourcesReleased = true)
        }
        ttsEngine.setPlaybackStartedListener { utteranceId, backendLabel ->
            runSerialized {
                if (!isActiveTtsCallbackLocked(utteranceId)) return@runSerialized
                val liveVoiceId = lovqController?.beginLiveVoice(activeLovqSpeechEmotion)
                activeLovqVoiceSessionId = liveVoiceId
                val callbackEpoch = activeTtsEpoch
                LovqOutputEnvelopeBridge.listener = { posMs, rms ->
                    if (sessionEpoch == callbackEpoch) {
                        _playbackRmsLevel.value = rms
                        if (liveVoiceId != null) {
                            lovqController?.updateLiveVoice(
                                sessionId = liveVoiceId,
                                positionMs = posMs,
                                amplitude = rms,
                                textHint = activeLovqTextHint
                            )
                        }
                    }
                }
                _playbackStatus.value = VoicePlaybackStatus(
                    stage = VoicePlaybackStage.SPEAKING,
                    activeUtteranceId = utteranceId,
                    activeMessageId = activePlaybackMessageId,
                    backendLabel = backendLabel,
                    failureReason = null,
                    lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId,
                    activeClauseText = _playbackStatus.value.activeClauseText,
                    completedSpokenCharCount = _playbackStatus.value.completedSpokenCharCount,
                    turnId = activeTtsTurnId,
                    sessionEpoch = activeTtsEpoch
                )
            }
        }
        ttsEngine.setClausePlaybackListener { utteranceId, clauseText ->
            runSerialized {
                if (!isActiveTtsCallbackLocked(utteranceId)) return@runSerialized
                val prev = _playbackStatus.value
                _playbackStatus.value = prev.copy(
                    activeClauseText = clauseText,
                    completedSpokenCharCount = prev.completedSpokenCharCount + clauseText.length + 1
                )
            }
        }
        ttsEngine.setFailureListener { utteranceId, reason ->
            runSerialized {
                if (!isActiveTtsCallbackLocked(utteranceId)) return@runSerialized
                _playbackStatus.value = VoicePlaybackStatus(
                    stage = VoicePlaybackStage.FAILED,
                    activeUtteranceId = utteranceId,
                    activeMessageId = activePlaybackMessageId,
                    backendLabel = "",
                    failureReason = reason,
                    turnId = activeTtsTurnId,
                    sessionEpoch = activeTtsEpoch
                )
            }
        }
    }

    /**
     * Marks foreground service readiness and registers audio route monitoring and voice handlers.
     */
    fun onServiceStarted(
        wakeGreeting: String = DEFAULT_WAKE_GREETING,
        onVoiceQueryResult: (String) -> Unit,
        onVoiceQueryError: (String) -> Unit = {},
        onApprovalUtterance: (planId: String, utterance: String) -> Unit,
        onApprovalError: (String) -> Unit = {}
    ) = runSerialized {
        serviceActive = true
        wakeGreetingText = wakeGreeting
        serviceWakeQueryHandler = onVoiceQueryResult
        serviceWakeErrorHandler = onVoiceQueryError
        serviceApprovalResultHandler = onApprovalUtterance
        serviceApprovalErrorHandler = onApprovalError
        refreshMicPermissionLocked()
        audioRouteMonitorStarted = true
        audioRouteMonitor.start { route, disruptiveDisconnect ->
            onAudioRouteChanged(route, disruptiveDisconnect)
        }
        settleIdleOrStandbyLocked("service_started")
    }

    /**
     * Tears down service-owned wake, approval, focus, and route monitors cleanly.
     */
    fun onServiceDestroyed() = runSerialized {
        serviceActive = false
        serviceWakeQueryHandler = null
        serviceWakeErrorHandler = null
        serviceApprovalResultHandler = null
        serviceApprovalErrorHandler = null
        lastPromptedPlan = null
        armedApprovalPlanId = null
        pendingApprovalListen.onAgentState(AgentState.Idle)
        approvalListenGate.disarm()
        audioRouteMonitorStarted = false
        audioRouteMonitor.stop()
        interruptAllInternalLocked(
            reason = "service_destroyed",
            enterDisabledImmediately = true,
            preserveEmergencyStop = emergencyStopped
        )
    }

    /**
     * Releases all underlying engine instances on full coordinator shutdown.
     */
    fun shutdown() = runSerialized {
        serviceActive = false
        audioRouteMonitorStarted = false
        audioRouteMonitor.stop()
        interruptAllInternalLocked(
            reason = "coordinator_shutdown",
            enterDisabledImmediately = true,
            preserveEmergencyStop = false
        )
        wakeWordEngine.destroy()
        speechEngine.destroy()
        ttsEngine.destroy()
    }

    /**
     * Explicitly enables or disables opt-in background wake listening.
     */
    fun setWakeWordEnabled(enabled: Boolean) = runSerialized {
        wakeOptInEnabled = enabled
        refreshMicPermissionLocked()
        if (!enabled) {
            approvalListenGate.disarm()
            armedApprovalPlanId = null
            if (_state.value == AudioSessionState.STANDBY || _state.value == AudioSessionState.WAKE_DETECTED) {
                stopWakeEngineLocked()
                wakeWordEngine.releaseResources()
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = "wake_opt_out",
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE
                )
            } else {
                wakeWordEngine.releaseResources()
                publishSnapshotLocked()
            }
            return@runSerialized
        }

        emergencyStopped = false
        if (!micPermissionChecker.hasRecordAudioPermission()) {
            publishSnapshotLocked()
            return@runSerialized
        }
        if (lastAudioFocusStatus == AudioFocusStatus.LOST) {
            lastAudioFocusStatus = AudioFocusStatus.NONE
        }
        settleIdleOrStandbyLocked("wake_opt_in")
    }

    /**
     * Updates the optional wake-detection prompt (empty omits greeting and captures directly).
     */
    fun setWakeGreeting(greeting: String) = runSerialized {
        wakeGreetingText = greeting
    }

    /**
     * Enables or disables half-duplex hands-free multi-turn conversation continuation.
     * Mic re-arms only after TTS playback finishes, audio resources release, and echo settles.
     */
    fun setContinuousConversationEnabled(enabled: Boolean) = runSerialized {
        continuousModeEnabled = enabled
        if (!enabled) {
            continuousConversationArmed = false
            continuousTurnToken += 1L
        }
        publishSnapshotLocked()
    }

    /**
     * Exposes current speech provider mode & active backend transparency to UI consumers.
     */
    fun updateSpeechBackendStatus(mode: SpeechProviderMode, backend: ActiveSpeechBackend) = runSerialized {
        speechProviderMode = mode
        activeSpeechBackend = backend
        publishSnapshotLocked()
    }

    /**
     * Pauses background wake standby while the device lockscreen is active and restores
     * standby once unlocked if wake opt-in and permissions remain valid.
     */
    fun setScreenLocked(locked: Boolean) = runSerialized {
        if (screenLocked == locked) return@runSerialized
        screenLocked = locked
        if (locked && !aoraAllowScreenOffStandby) {
            aoraInEchoWindow = false
            aoraSuspendReason = "screen_locked"
            if (_state.value == AudioSessionState.STANDBY || _state.value == AudioSessionState.WAKE_DETECTED) {
                stopWakeEngineLocked()
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = "screen_locked",
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE
                )
            } else {
                publishSnapshotLocked()
            }
        } else {
            if (!locked) aoraSuspendReason = null
            settleIdleOrStandbyLocked(if (locked) "screen_locked_aora_standby" else "screen_unlocked")
        }
    }

    /**
     * Controls whether AORA standby continues during screen-off / lockscreen under foreground FGS.
     */
    fun setAoraScreenOffStandby(enabled: Boolean) = runSerialized {
        if (aoraAllowScreenOffStandby == enabled) return@runSerialized
        aoraAllowScreenOffStandby = enabled
        if (!enabled && screenLocked && _state.value == AudioSessionState.STANDBY) {
            stopWakeEngineLocked()
            aoraSuspendReason = "screen_locked"
            transitionToLocked(
                target = AudioSessionState.DISABLED,
                reason = "aora_screen_off_disabled",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
        } else {
            settleIdleOrStandbyLocked(if (enabled) "aora_screen_off_enabled" else "aora_screen_off_disabled")
        }
    }

    /**
     * Temporarily suspends or resumes AORA standby cleanly without altering saved wake preference.
     */
    fun setAoraTempSuspended(suspended: Boolean, reason: String = "manual_suspend") = runSerialized {
        aoraTempSuspended = suspended
        aoraSuspendReason = if (suspended) reason else null
        aoraInEchoWindow = false
        aoraEchoToken += 1L
        if (suspended) {
            stopWakeEngineLocked()
            if (_state.value == AudioSessionState.STANDBY || _state.value == AudioSessionState.WAKE_DETECTED) {
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = "aora_temp_suspended",
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE
                )
            } else {
                publishSnapshotLocked()
            }
        } else {
            aoraRecovering = true
            publishSnapshotLocked()
            aoraRecovering = false
            settleIdleOrStandbyLocked("aora_resumed_from_suspend")
        }
    }

    fun setAoraAdaptiveEchoEnabled(enabled: Boolean) = runSerialized {
        aoraAdaptiveEchoEnabled = enabled
        if (!enabled) {
            aoraInEchoWindow = false
            aoraEchoTargetMs = 0L
            aoraEchoExpiresAtMs = 0L
            aoraEchoToken += 1L
        }
        publishSnapshotLocked()
    }

    fun setExternalSentinelHandlesStandby(handlesStandby: Boolean) = runSerialized {
        if (externalSentinelHandlesStandby == handlesStandby) return@runSerialized
        externalSentinelHandlesStandby = handlesStandby
        if (handlesStandby) {
            stopWakeEngineLocked()
            if (_state.value == AudioSessionState.STANDBY) {
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = "delegated_to_isolated_sentinel",
                    logicalOwner = LogicalAudioOwner.WAKE_STANDBY,
                    micOwner = MicOwner.WAKE_WORD,
                    listeningMode = null,
                    priority = AudioPriority.WAKE_STANDBY
                )
            } else {
                publishSnapshotLocked()
            }
        } else {
            settleIdleOrStandbyLocked("sentinel_handoff_to_coordinator")
        }
    }

    fun updateAoraEnvironmentState(
        isolatedSentinelEnabled: Boolean = aoraIsolatedSentinelEnabled,
        isolatedSentinelRunning: Boolean = aoraIsolatedSentinelRunning,
        isDefaultAssistant: Boolean = aoraIsDefaultAssistant,
        ignoringBatteryOptimizations: Boolean = aoraIgnoringBatteryOptimizations,
        batteryLevelPct: Int? = aoraBatteryLevelPct,
        thermalZone: ThermalZone = aoraThermalZone,
        availableRamMb: Long = aoraAvailableRamMb,
        inForegroundApp: Boolean = aoraInForegroundApp,
        sentinelPssMb: Double? = aoraSentinelPssMb,
        externalMetrics: AoraEnergyMetrics? = aoraExternalMetrics
    ) = runSerialized {
        aoraIsolatedSentinelEnabled = isolatedSentinelEnabled
        aoraIsolatedSentinelRunning = isolatedSentinelRunning
        aoraIsDefaultAssistant = isDefaultAssistant
        aoraIgnoringBatteryOptimizations = ignoringBatteryOptimizations
        aoraBatteryLevelPct = batteryLevelPct
        aoraThermalZone = thermalZone
        aoraAvailableRamMb = availableRamMb
        aoraInForegroundApp = inForegroundApp
        aoraSentinelPssMb = sentinelPssMb
        aoraExternalMetrics = externalMetrics
        publishSnapshotLocked()
    }

    /**
     * Triggers an immediate IGNITION turn from the isolated `:aora` sentinel or external assistant
     * trigger, warming ASR/TTS in parallel and passing optional wake pre-roll audio.
     */
    fun notifyExternalSentinelWake(
        phrase: String = "@Hey_Ameila",
        wakeTail: FloatArray? = null
    ) = runSerialized {
        if (!wakeOptInEnabled || aoraTempSuspended || emergencyStopped || !micPermissionChecker.hasRecordAudioPermission()) {
            wakeTail?.fill(0f)
            return@runSerialized
        }
        val t0 = System.nanoTime()
        aoraInEchoWindow = false
        aoraEchoToken += 1L
        aoraLastDetectedPhrase = phrase
        aoraLastActivationEpochMs = clockMs()
        aoraRecentTurnsCount += 1

        runCatching { speechEngine.prewarm() }
        runCatching { ttsEngine.warmUp() }
        if (wakeTail != null) {
            runCatching { speechEngine.acceptWakePreRoll(wakeTail) }
        }
        stopWakeEngineLocked()
        if (_state.value == AudioSessionState.DISABLED) {
            transitionToLocked(
                target = AudioSessionState.STANDBY,
                reason = "sentinel_wake_bridge",
                logicalOwner = LogicalAudioOwner.WAKE_STANDBY,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.WAKE_STANDBY
            )
        }
        transitionToLocked(
            target = AudioSessionState.WAKE_DETECTED,
            reason = "sentinel_wake_ignition",
            logicalOwner = LogicalAudioOwner.VOICE_QUERY,
            micOwner = MicOwner.NONE,
            listeningMode = null,
            priority = AudioPriority.VOICE_QUERY
        )

        val onQuery = { query: String -> serviceWakeQueryHandler?.invoke(query) ?: Unit }
        val onErr = { err: String ->
            continuousConversationArmed = false
            serviceWakeErrorHandler?.invoke(err) ?: Unit
        }
        continuousTurnToken += 1L
        continuousQueryHandler = onQuery
        continuousErrorHandler = onErr
        continuousConversationArmed = continuousModeEnabled

        startSpeechSessionLocked(
            mode = ListeningMode.VOICE_QUERY,
            logicalOwner = LogicalAudioOwner.VOICE_QUERY,
            priority = AudioPriority.VOICE_QUERY,
            clearEmergencyStop = false,
            approvalPlanId = null,
            approvalDeadlineMs = 0L,
            onPartialResult = {},
            onResult = { query ->
                settleAfterSpeechSessionLocked("sentinel_wake_query_result", moveToThinking = true)
                onQuery(query)
            },
            onError = onErr
        )
        aoraLastIgnitionLatencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        publishSnapshotLocked()
    }

    /**
     * Marks a process/hardware interruption recovery path and settles cleanly into ZERO standby.
     */
    fun enterRecoveringAndSettle(reason: String = "aora_recovery") = runSerialized {
        aoraRecovering = true
        publishSnapshotLocked()
        aoraRecovering = false
        settleIdleOrStandbyLocked(reason)
    }

    /**
     * Suspends background wake listening when system battery saver restricts background capture.
     */
    fun setBatterySaverActive(active: Boolean) = runSerialized {
        if (batterySaverActive == active) return@runSerialized
        batterySaverActive = active
        if (active) {
            if (_state.value == AudioSessionState.STANDBY) {
                stopWakeEngineLocked()
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = "battery_saver_active",
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE
                )
            }
        } else {
            settleIdleOrStandbyLocked("battery_saver_cleared")
        }
    }

    /**
     * Re-evaluates runtime RECORD_AUDIO permission and fails closed if revoked.
     */
    fun refreshMicPermission(): Boolean {
        var granted = false
        runSerialized {
            granted = refreshMicPermissionLocked()
            if (!granted) {
                failClosedForMissingPermissionLocked("Microphone permission revoked")
            }
        }
        return granted
    }

    /**
     * Explicit fail-closed handler invoked when Android microphone permission is revoked.
     */
    fun onPermissionRevoked() = runSerialized {
        updateMicPermissionLocked(false)
        failClosedForMissingPermissionLocked("Microphone permission revoked")
    }

    /**
     * Highest-priority emergency stop: silences speech, releases mic, disarms approvals,
     * and prevents silent wake reactivation until an explicit user resume or mic request.
     */
    fun emergencyStop() {
        // Lock-free immediate audio cut so active AudioTrack halts in <10ms even if executionLock is busy.
        LovqOutputEnvelopeBridge.listener = null
        _playbackRmsLevel.value = 0f
        lovqController?.endLiveVoice(activeLovqVoiceSessionId)
        lovqController?.syncState(LovqState.IDLE)
        runCatching { ttsEngine.stop() }
        runSerialized {
            val stopT0 = System.nanoTime()
        emergencyStopped = true
        interruptAllInternalLocked(
            reason = "emergency_stop",
            enterDisabledImmediately = false,
            preserveEmergencyStop = true
        )
        if (_state.value == AudioSessionState.INTERRUPTED) {
            transitionToLocked(
                target = AudioSessionState.DISABLED,
                reason = "emergency_stop_settled",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
        }
        val stopMs = ((System.nanoTime() - stopT0) / 1_000_000L).coerceAtLeast(0L)
        pipelineTracer?.recordCancellationMs(stopMs)
        }
    }

    /**
     * Triggers safe non-blocking TTS prewarm while input capture or LLM connection runs in parallel.
     */
    fun prewarmTtsIfSafe() {
        runCatching { ttsEngine.warmUp() }
    }

    /**
     * Prewarms both offline ASR and thermal-safe neural TTS asynchronously on chat entry.
     */
    fun prewarmConversationalAudio() {
        runCatching { ttsEngine.warmUp() }
        runCatching { speechEngine.prewarm() }
    }

    /**
     * Clears a prior emergency stop without silently activating mic unless opt-in wake is allowed.
     */
    fun resumeAfterEmergencyStop() = runSerialized {
        emergencyStopped = false
        clearLastErrorLocked()
        if (_playbackStatus.value.stage == VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
            )
        }
        if (lastAudioFocusStatus == AudioFocusStatus.LOST) {
            lastAudioFocusStatus = AudioFocusStatus.NONE
        }
        settleIdleOrStandbyLocked("resume_after_emergency_stop")
    }

    /**
     * Starts user push-to-talk dictation (priority [AudioPriority.EXPLICIT_USER_MIC]).
     * Returns the minted session token on success, or null if permission or recognizer failed.
     */
    fun startDictation(
        onPartialResult: (String) -> Unit = {},
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ): Long? {
        val preCutSpeaking = _state.value == AudioSessionState.SPEAKING
        if (preCutSpeaking) {
            runCatching { ttsEngine.stop() }
        }
        prewarmTtsIfSafe()
        var startedSessionId: Long? = null
        runSerialized {
            startedSessionId = startSpeechSessionLocked(
                mode = ListeningMode.DICTATION,
                logicalOwner = LogicalAudioOwner.USER_DICTATION,
                priority = AudioPriority.EXPLICIT_USER_MIC,
                clearEmergencyStop = true,
                approvalPlanId = null,
                approvalDeadlineMs = 0L,
                ttsAlreadyPreStopped = preCutSpeaking,
                onPartialResult = onPartialResult,
                onResult = { transcript ->
                    settleAfterSpeechSessionLocked("dictation_result", moveToThinking = false)
                    onResult(transcript)
                },
                onError = onError
            )
        }
        return startedSessionId
    }

    /**
     * Explicitly finalizes an active speech session (FLOW/PRECISION/NATURAL) so buffered audio is
     * decoded instead of discarded. No-op when [expectedSessionId] does not match the active session.
     */
    fun finishDictation(expectedSessionId: Long? = null): Boolean {
        var shouldStop = false
        runSerialized {
            val active = speechSessionToken
            val matches = expectedSessionId == null || expectedSessionId == active
            shouldStop = matches &&
                _state.value == AudioSessionState.LISTENING &&
                _snapshot.value.micOwner == MicOwner.SPEECH_RECOGNITION
        }
        if (shouldStop) {
            runCatching { speechEngine.stopListening() }
        }
        return shouldStop
    }

    /**
     * Cancels active UI dictation if [expectedSessionId] matches (or unconditionally when null),
     * returning any captured partial transcript so callers never lose spoken text.
     */
    fun cancelDictation(expectedSessionId: Long? = null): String? {
        var preservedPartial: String? = null
        runSerialized {
            if (_snapshot.value.logicalOwner != LogicalAudioOwner.USER_DICTATION) return@runSerialized
            if (expectedSessionId != null && expectedSessionId != speechSessionToken) return@runSerialized
            preservedPartial = _snapshot.value.partialTranscript
            cancelActiveSpeechSessionLocked(reason = "dictation_cancelled", keepPartial = false)
            settleIdleOrStandbyLocked("dictation_cancel_settled")
        }
        return preservedPartial
    }

    /**
     * Cancels dictation only when [expectedSessionId] still owns the coordinator (used by UI disposal).
     */
    fun cancelDictationIfOwned(expectedSessionId: Long?) = runSerialized {
        if (expectedSessionId == null || expectedSessionId == 0L) return@runSerialized
        if (_snapshot.value.logicalOwner != LogicalAudioOwner.USER_DICTATION) return@runSerialized
        if (expectedSessionId != speechSessionToken) return@runSerialized
        cancelActiveSpeechSessionLocked(reason = "ui_disposed", keepPartial = false)
        settleIdleOrStandbyLocked("ui_disposed_settled")
    }

    /**
     * Starts an explicit voice command query (priority [AudioPriority.EXPLICIT_USER_MIC]).
     */
    fun startVoiceQuery(
        onPartialResult: (String) -> Unit = {},
        onResult: (String) -> Unit,
        onError: (String) -> Unit = {}
    ): Long? {
        val preCutSpeaking = _state.value == AudioSessionState.SPEAKING
        if (preCutSpeaking) {
            runCatching { ttsEngine.stop() }
        }
        var startedSessionId: Long? = null
        runSerialized {
            continuousTurnToken += 1L
            continuousQueryHandler = onResult
            continuousErrorHandler = onError
            continuousConversationArmed = continuousModeEnabled
            runCatching { ttsEngine.warmUp() }
            startedSessionId = startSpeechSessionLocked(
                mode = ListeningMode.VOICE_QUERY,
                logicalOwner = LogicalAudioOwner.VOICE_QUERY,
                priority = AudioPriority.EXPLICIT_USER_MIC,
                clearEmergencyStop = true,
                approvalPlanId = null,
                approvalDeadlineMs = 0L,
                ttsAlreadyPreStopped = preCutSpeaking,
                onPartialResult = onPartialResult,
                onResult = { query ->
                    settleAfterSpeechSessionLocked("voice_query_result", moveToThinking = true)
                    onResult(query)
                },
                onError = { err ->
                    continuousConversationArmed = false
                    onError(err)
                }
            )
        }
        return startedSessionId
    }

    /**
     * Speaks [text] through [TextToSpeechPort], pausing wake recognition for the full duration
     * of synthesis and playback and restoring standby only after completion and release.
     */
    fun speak(
        text: String,
        utteranceId: String = UUID.randomUUID().toString()
    ): String = speakMessage(messageId = null, text = text, utteranceId = utteranceId)

    /**
     * Speaks a specific chat [messageId] through [TextToSpeechPort], tracking per-message
     * playback status and stopping any conflicting prior utterance cleanly.
     */
    fun speakMessage(
        messageId: String?,
        text: String,
        utteranceId: String = UUID.randomUUID().toString(),
        explicitUserAction: Boolean = false
    ): String {
        var acceptedId = ""
        runSerialized {
            if (explicitUserAction && emergencyStopped) {
                emergencyStopped = false
            }
            if (ttsPlaybackActive && activeTtsUtteranceId != null) {
                stopTtsInternalLocked()
            }
            acceptedId = speakInternalLocked(
                text = text,
                utteranceId = utteranceId,
                nextAction = null,
                messageId = messageId
            )
        }
        return acceptedId
    }

    /** Replays [text] for [messageId], resetting prior stop flags for explicit owner taps. */
    fun replayMessage(messageId: String?, text: String): String =
        speakMessage(messageId = messageId, text = text, explicitUserAction = true)

    /**
     * Opens an incremental streaming speech session synchronized under coordinator ownership
     * so AI clauses can begin neural synthesis and playback before generation completes.
     */
    fun beginSpeechStream(
        utteranceId: String = UUID.randomUUID().toString(),
        messageId: String? = null
    ): String {
        var acceptedId = ""
        runSerialized {
            acceptedId = beginSpeechStreamLocked(utteranceId, messageId)
        }
        return acceptedId
    }

    fun enqueueSpeechClause(utteranceId: String, clauseText: String) = runSerialized {
        if (emergencyStopped || !isActiveTtsCallbackLocked(utteranceId)) {
            return@runSerialized
        }
        activeLovqTextHint = clauseText
        ttsEngine.enqueueSpeechClause(utteranceId, clauseText)
    }

    fun finishSpeechStream(utteranceId: String) = runSerialized {
        if (!isActiveTtsCallbackLocked(utteranceId)) {
            return@runSerialized
        }
        ttsEngine.finishSpeechStream(utteranceId)
    }

    fun setSpeechDeliveryContext(
        emotion: com.opendroid.ai.core.personality.TentativeEmotion,
        personalityMode: com.opendroid.ai.core.personality.AmePersonalityMode,
        expressivenessIntensity: Float
    ) {
        activeLovqSpeechEmotion = LovqCatalog.mapBloomToSpeechEmotion(emotion, personalityMode)
        lovqController?.setSpeechEmotion(activeLovqSpeechEmotion)
        ttsEngine.setDeliveryContext(
            emotion = emotion,
            personalityMode = personalityMode,
            expressivenessIntensity = expressivenessIntensity
        )
    }

    fun setExpressionModeOverride(mode: WhiteExpressionMode?) {
        ttsEngine.setExpressionModeOverride(mode)
    }

    /**
     * Speaks a strictly offline local voice preview through the coordinator so wake detection
     * stays paused and Emergency Stop / Stop Speaking cancel the preview immediately.
     */
    fun previewLocalVoice(
        voiceName: String?,
        sampleText: String = LocalVoiceCatalog.DEFAULT_PREVIEW_SAMPLE,
        utteranceId: String = UUID.randomUUID().toString()
    ): String {
        var acceptedId = ""
        runSerialized {
            if (emergencyStopped) {
                emergencyStopped = false
            }
            acceptedId = speakInternalLocked(
                text = sampleText,
                utteranceId = utteranceId,
                nextAction = null,
                voiceOverrideName = voiceName,
                forceLocalPreview = true
            )
        }
        return acceptedId
    }

    suspend fun getInstalledLocalVoices(): List<InstalledVoiceDescriptor> =
        ttsEngine.listInstalledLocalVoices()

    /**
     * Stops active speech synthesis/playback and disarms any queued approval listen.
     */
    fun stopSpeaking() {
        // Lock-free immediate audio cut before waiting on serialized coordinator cleanup.
        runCatching { ttsEngine.stop() }
        runSerialized {
            val stopT0 = System.nanoTime()
            approvalListenGate.disarm()
            postSpeechAction = null
            continuousConversationArmed = false
            continuousTurnToken += 1L
            activeDeadlineToken += 1L
            if (!ttsPlaybackActive && _state.value != AudioSessionState.SPEAKING) {
                sessionEpoch += 1L
                activeTtsUtteranceId = null
                activeTtsEpoch = 0L
                activeTtsTurnId = null
                activeTurnId = null
                ttsEngine.stop()
                ttsResourcesReleased = true
                publishSnapshotLocked()
                pipelineTracer?.recordCancellationMs(((System.nanoTime() - stopT0) / 1_000_000L).coerceAtLeast(0L))
                return@runSerialized
            }
            val stoppedMsgId = activePlaybackMessageId
            sessionEpoch += 1L
            activeTurnId = null
            stopTtsInternalLocked()
            if (_playbackStatus.value.stage != VoicePlaybackStage.FAILED) {
                _playbackStatus.value = VoicePlaybackStatus(
                    lastSpokenMessageId = stoppedMsgId ?: _playbackStatus.value.lastSpokenMessageId,
                    sessionEpoch = sessionEpoch
                )
            }
            activePlaybackMessageId = null
            if (_state.value == AudioSessionState.SPEAKING) {
                transitionToLocked(
                    target = AudioSessionState.INTERRUPTED,
                    reason = "tts_stopped",
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE
                )
            }
            settleIdleOrStandbyLocked("tts_stopped_settled")
            pipelineTracer?.recordCancellationMs(((System.nanoTime() - stopT0) / 1_000_000L).coerceAtLeast(0L))
        }
    }

    /**
     * Synchronizes coordinator approval gating and idle/thinking state with [AgentLoop].
     */
    fun onAgentStateChanged(agentState: AgentState) = runSerialized {
        lastAgentState = agentState
        pendingApprovalListen.onAgentState(agentState)

        if (agentState !is AgentState.PlanProposed) {
            armedApprovalPlanId = null
            activeApprovalPlanId?.let { activeId ->
                if (_snapshot.value.logicalOwner == LogicalAudioOwner.APPROVAL_LISTEN &&
                    activeId != (agentState as? AgentState.PlanProposed)?.plan?.planId
                ) {
                    cancelActiveSpeechSessionLocked(reason = "plan_no_longer_proposed", keepPartial = false)
                    settleIdleOrStandbyLocked("approval_plan_cleared")
                }
            }
        }

        if (agentState is AgentState.PlanProposed && agentState.plan != lastPromptedPlan) {
            val plan = agentState.plan
            lastPromptedPlan = plan
            val promptId = UUID.randomUUID().toString()
            val deadlineMs = clockMs() + approvalTimeoutMs
            val approvalAction: PostSpeechAction? = if (wakeOptInEnabled && !emergencyStopped) {
                armedApprovalPlanId = plan.planId
                armedApprovalDeadlineMs = deadlineMs
                pendingApprovalListen.arm(plan.planId)
                approvalListenGate.armFor(promptId)
                PostSpeechAction.StartApprovalListen(
                    planId = plan.planId,
                    deadlineMs = deadlineMs,
                    onUtterance = { id, utterance -> serviceApprovalResultHandler?.invoke(id, utterance) },
                    onError = { err -> serviceApprovalErrorHandler?.invoke(err) }
                )
            } else {
                approvalListenGate.disarm()
                armedApprovalPlanId = null
                null
            }
            speakInternalLocked(
                text = PlanApprovalSummary.spokenPrompt(plan),
                utteranceId = promptId,
                nextAction = approvalAction
            )
            return@runSerialized
        }

        when (agentState) {
            is AgentState.Thinking,
            is AgentState.ExecutingPlan -> {
                if (_state.value == AudioSessionState.THINKING) {
                    runCatching { ttsEngine.warmUp() }
                }
                if (_state.value in setOf(AudioSessionState.DISABLED, AudioSessionState.STANDBY)) {
                    stopWakeEngineLocked()
                    transitionToLocked(
                        target = AudioSessionState.THINKING,
                        reason = "agent_busy",
                        logicalOwner = LogicalAudioOwner.AGENT_THINKING,
                        micOwner = MicOwner.NONE,
                        listeningMode = null,
                        priority = AudioPriority.IDLE
                    )
                }
            }
            is AgentState.Idle -> {
                if (_state.value == AudioSessionState.THINKING) {
                    settleIdleOrStandbyLocked("agent_idle")
                    scheduleContinuousFollowUpLocked()
                }
            }
            is AgentState.Error -> {
                if (_state.value == AudioSessionState.THINKING) {
                    settleIdleOrStandbyLocked("agent_error_idle")
                }
            }
            is AgentState.Speaking,
            is AgentState.Listening,
            is AgentState.PlanProposed -> Unit
        }
    }

    /**
     * Requests a time-bounded hands-free approval recognition session for [planId].
     * Refuses expired plans, mismatched plan state, or missing microphone permission.
     */
    fun startApprovalListen(
        planId: String,
        onApprovalUtterance: (planId: String, utterance: String) -> Unit,
        onError: (String) -> Unit = {}
    ): Boolean {
        var started = false
        runSerialized {
            val deadlineMs = armedApprovalDeadlineMs
            if (!isApprovalSessionValidLocked(planId, deadlineMs)) {
                onError("Approval session expired or no longer valid")
                return@runSerialized
            }
            val session = startSpeechSessionLocked(
                mode = ListeningMode.APPROVAL_LISTEN,
                logicalOwner = LogicalAudioOwner.APPROVAL_LISTEN,
                priority = AudioPriority.APPROVAL_LISTEN,
                clearEmergencyStop = false,
                approvalPlanId = planId,
                approvalDeadlineMs = deadlineMs,
                onPartialResult = {},
                onResult = { utterance ->
                    // Double-check validity inside serialized completion before approving.
                    if (isApprovalSessionValidLocked(planId, deadlineMs)) {
                        settleAfterSpeechSessionLocked("approval_result", moveToThinking = false)
                        onApprovalUtterance(planId, utterance)
                    } else {
                        settleAfterSpeechSessionLocked("approval_expired_on_result", moveToThinking = false)
                    }
                },
                onError = onError
            )
            started = session != null
        }
        return started
    }

    /**
     * Notifies the coordinator that a TTS utterance completed, along with whether hardware
     * audio resources are already released ([resourcesReleased]). Wake standby never resumes
     * until both playback finishes and resource release is confirmed.
     */
    fun onTtsPlaybackFinished(
        utteranceId: String,
        resourcesReleased: Boolean = true,
        expectedEpoch: Long? = null
    ) = runSerialized {
        if (utteranceId.isBlank() ||
            utteranceId != activeTtsUtteranceId ||
            activeTtsEpoch != sessionEpoch ||
            (expectedEpoch != null && expectedEpoch != activeTtsEpoch)
        ) {
            // Stale or stopped utterance completion must be dropped cleanly.
            return@runSerialized
        }
        ttsPlaybackActive = false
        ttsResourcesReleased = resourcesReleased
        if (!resourcesReleased) {
            // Keep wake suppressed while underlying audio sink finishes releasing.
            return@runSerialized
        }
        completeSpeechTurnLocked(utteranceId)
    }

    /**
     * Confirms audio sink/player resources from [utteranceId] have been released so standby
     * wake listening or post-speech capture may proceed safely.
     */
    fun confirmTtsResourcesReleased(
        utteranceId: String,
        expectedEpoch: Long? = null
    ) = runSerialized {
        if (utteranceId.isBlank() ||
            utteranceId != activeTtsUtteranceId ||
            activeTtsEpoch != sessionEpoch ||
            (expectedEpoch != null && expectedEpoch != activeTtsEpoch)
        ) {
            return@runSerialized
        }
        ttsResourcesReleased = true
        if (!ttsPlaybackActive) {
            completeSpeechTurnLocked(utteranceId)
        }
    }

    /**
     * Handles Android AudioFocus transitions (`GRANTED`, `LOST_TRANSIENT`, `LOST`).
     */
    fun onAudioFocusChanged(focusStatus: AudioFocusStatus) = runSerialized {
        lastAudioFocusStatus = focusStatus
        when (focusStatus) {
            AudioFocusStatus.LOST_TRANSIENT_DUCK -> {
                if (_state.value == AudioSessionState.SPEAKING && ttsPlaybackActive) {
                    ttsEngine.setTransientDucking(true)
                }
                publishSnapshotLocked()
            }
            AudioFocusStatus.LOST -> {
                ttsPausedForFocus = false
                ttsPausedUtteranceId = null
                if (_state.value in setOf(
                        AudioSessionState.STANDBY,
                        AudioSessionState.WAKE_DETECTED,
                        AudioSessionState.LISTENING,
                        AudioSessionState.TRANSCRIBING,
                        AudioSessionState.SPEAKING
                    )
                ) {
                    val interruptedUtterance = activePlaybackMessageId
                    interruptAllInternalLocked(
                        reason = "audio_focus_lost",
                        enterDisabledImmediately = false,
                        preserveEmergencyStop = emergencyStopped,
                        abandonFocus = true
                    )
                    if (interruptedUtterance != null) {
                        _playbackStatus.value = VoicePlaybackStatus(
                            stage = VoicePlaybackStage.FAILED,
                            activeMessageId = interruptedUtterance,
                            failureReason = audioFocusController.blockedFocusReason(),
                            lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
                        )
                    }
                    if (_state.value == AudioSessionState.INTERRUPTED) {
                        transitionToLocked(
                            target = AudioSessionState.DISABLED,
                            reason = "audio_focus_lost_permanent",
                            logicalOwner = LogicalAudioOwner.NONE,
                            micOwner = MicOwner.NONE,
                            listeningMode = null,
                            priority = AudioPriority.IDLE
                        )
                    }
                } else {
                    publishSnapshotLocked()
                }
            }
            AudioFocusStatus.LOST_TRANSIENT -> {
                if (_state.value == AudioSessionState.SPEAKING &&
                    ttsPlaybackActive &&
                    activeTtsUtteranceId != null &&
                    ttsEngine.supportsFocusPauseResume() &&
                    ttsEngine.pauseForTransientFocus()
                ) {
                    ttsPausedForFocus = true
                    ttsPausedUtteranceId = activeTtsUtteranceId
                    ttsPausedAtMs = clockMs()
                    _playbackStatus.value = _playbackStatus.value.copy(
                        failureReason = "Temporarily paused by another audio session"
                    )
                    transitionToLocked(
                        target = AudioSessionState.INTERRUPTED,
                        reason = "audio_focus_lost_transient",
                        logicalOwner = LogicalAudioOwner.TTS_PLAYBACK,
                        micOwner = MicOwner.NONE,
                        listeningMode = null,
                        priority = AudioPriority.SPEECH_OUTPUT
                    )
                } else if (_state.value in setOf(
                        AudioSessionState.STANDBY,
                        AudioSessionState.WAKE_DETECTED,
                        AudioSessionState.LISTENING,
                        AudioSessionState.TRANSCRIBING,
                        AudioSessionState.SPEAKING
                    )
                ) {
                    ttsPausedForFocus = false
                    ttsPausedUtteranceId = null
                    interruptAllInternalLocked(
                        reason = "audio_focus_lost_transient",
                        enterDisabledImmediately = false,
                        preserveEmergencyStop = emergencyStopped,
                        abandonFocus = false
                    )
                } else {
                    publishSnapshotLocked()
                }
            }
            AudioFocusStatus.GRANTED -> {
                ttsEngine.setTransientDucking(false)
                if (ttsPausedForFocus) {
                    val pausedUtterance = ttsPausedUtteranceId
                    val pausedElapsedMs = clockMs() - ttsPausedAtMs
                    ttsPausedForFocus = false
                    ttsPausedUtteranceId = null
                    val canResume = !emergencyStopped &&
                        ttsPlaybackActive &&
                        pausedUtterance != null &&
                        pausedUtterance == activeTtsUtteranceId &&
                        pausedElapsedMs in 0L..TRANSIENT_FOCUS_RESUME_WINDOW_MS &&
                        _state.value == AudioSessionState.INTERRUPTED &&
                        ttsEngine.resumeAfterTransientFocus()
                    if (canResume) {
                        _playbackStatus.value = _playbackStatus.value.copy(failureReason = null)
                        transitionToLocked(
                            target = AudioSessionState.SPEAKING,
                            reason = "tts_resumed_after_focus",
                            logicalOwner = LogicalAudioOwner.TTS_PLAYBACK,
                            micOwner = MicOwner.NONE,
                            listeningMode = null,
                            priority = AudioPriority.SPEECH_OUTPUT
                        )
                    } else {
                        stopTtsInternalLocked(abandonFocus = true)
                        lastAudioFocusStatus = AudioFocusStatus.NONE
                        settleIdleOrStandbyLocked("audio_focus_regained")
                    }
                } else if (_state.value == AudioSessionState.INTERRUPTED) {
                    audioFocusController.abandonFocus()
                    lastAudioFocusStatus = AudioFocusStatus.NONE
                    settleIdleOrStandbyLocked("audio_focus_regained")
                } else {
                    publishSnapshotLocked()
                }
            }
            AudioFocusStatus.NONE -> publishSnapshotLocked()
        }
    }

    /**
     * Handles wired headset / Bluetooth route updates and noisy disconnections.
     */
    fun onAudioRouteChanged(route: AudioRoute, disruptiveDisconnect: Boolean = false) = runSerialized {
        lastRoute = route
        if (disruptiveDisconnect && _state.value == AudioSessionState.SPEAKING) {
            stopTtsInternalLocked()
            transitionToLocked(
                target = AudioSessionState.INTERRUPTED,
                reason = "audio_route_disconnected",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
            settleIdleOrStandbyLocked("audio_route_settled")
        } else {
            publishSnapshotLocked()
        }
    }

    /**
     * Clears a surfaced [ERROR] / [INTERRUPTED] error banner and settles to safe rest state.
     */
    fun clearError() = runSerialized {
        clearLastErrorLocked()
        if (_playbackStatus.value.stage == VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
            )
        }
        if (_state.value == AudioSessionState.ERROR || _state.value == AudioSessionState.INTERRUPTED) {
            settleIdleOrStandbyLocked("error_cleared")
        } else {
            publishSnapshotLocked()
        }
    }

    private fun startSpeechSessionLocked(
        mode: ListeningMode,
        logicalOwner: LogicalAudioOwner,
        priority: AudioPriority,
        clearEmergencyStop: Boolean,
        approvalPlanId: String?,
        approvalDeadlineMs: Long,
        onPartialResult: (String) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
        ttsAlreadyPreStopped: Boolean = false
    ): Long? {
        if (clearEmergencyStop) {
            emergencyStopped = false
        }
        val granted = refreshMicPermissionLocked()
        if (!granted) {
            val message = "Microphone permission required"
            recordErrorTransitionLocked("mic_permission_missing", message)
            onError(message)
            return null
        }
        if (emergencyStopped) {
            val message = "Voice input stopped by emergency stop"
            onError(message)
            return null
        }
        if (currentPriority.level > priority.level) {
            val message = "Audio session busy with higher priority consumer"
            onError(message)
            return null
        }

        val focusGranted = audioFocusController.requestFocus(forSpeechOutput = false) { status ->
            onAudioFocusChanged(status)
        }
        lastAudioFocusStatus = if (focusGranted) AudioFocusStatus.GRANTED else AudioFocusStatus.LOST_TRANSIENT
        if (!focusGranted) {
            val message = "Unable to acquire audio focus"
            recordErrorTransitionLocked("audio_focus_denied", message)
            onError(message)
            return null
        }

        // Release lower-or-equal competing audio/mic consumers deterministically first.
        if (_state.value in setOf(
                AudioSessionState.LISTENING,
                AudioSessionState.TRANSCRIBING,
                AudioSessionState.SPEAKING
            )
        ) {
            stopWakeEngineLocked()
            stopTtsInternalLocked(abandonFocus = false, skipEngineStop = ttsAlreadyPreStopped)
            speechSessionToken += 1L
            speechEngine.cancel()
            transitionToLocked(
                target = AudioSessionState.INTERRUPTED,
                reason = "preempted_by_${mode.name.lowercase()}",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
        } else {
            stopWakeEngineLocked()
            stopTtsInternalLocked(abandonFocus = false, skipEngineStop = ttsAlreadyPreStopped)
        }

        clearLastErrorLocked()
        if (_playbackStatus.value.stage == VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
            )
        }
        speechSessionToken += 1L
        val sessionId = speechSessionToken
        val turnEpoch = mintTurnLocked("speech_${mode.name.lowercase()}")
        val turnId = activeTurnId
        activeSpeechCallbacksSessionId = sessionId
        pendingVoiceQueryResult = onResult
        pendingVoiceQueryError = onError
        activeApprovalPlanId = approvalPlanId
        activeApprovalDeadlineMs = approvalDeadlineMs

        val effectiveTimeoutMs = when {
            mode == ListeningMode.APPROVAL_LISTEN && approvalDeadlineMs > 0L ->
                (approvalDeadlineMs - clockMs()).coerceAtLeast(1L)
            mode == ListeningMode.DICTATION && speechTurnTimeoutMs == DEFAULT_SPEECH_TURN_TIMEOUT_MS ->
                DICTATION_FLOW_DEADLINE_MS
            speechTurnTimeoutMs > 0L -> speechTurnTimeoutMs
            else -> 0L
        }
        if (effectiveTimeoutMs > 0L) {
            scheduleTurnDeadlineLocked(
                expectedEpoch = turnEpoch,
                timeoutMs = effectiveTimeoutMs,
                reason = "speech_turn_deadline_${mode.name.lowercase()}",
                onTimeout = {
                    val timeoutMessage = if (mode == ListeningMode.APPROVAL_LISTEN) {
                        "Approval listening timed out"
                    } else {
                        "Speech session timed out"
                    }
                    cancelActiveSpeechSessionLocked(reason = "speech_deadline_expired", keepPartial = false)
                    recordErrorTransitionLocked("speech_deadline_expired", timeoutMessage)
                    onError(timeoutMessage)
                }
            )
        }

        transitionToLocked(
            target = AudioSessionState.LISTENING,
            reason = "start_${mode.name.lowercase()}",
            logicalOwner = logicalOwner,
            micOwner = MicOwner.SPEECH_RECOGNITION,
            listeningMode = mode,
            priority = priority,
            partialTranscript = ""
        )
        pipelineTracer?.markMicActivated()

        val nextPolicy = when (mode) {
            ListeningMode.DICTATION -> ListeningPolicy.FLOW
            ListeningMode.VOICE_QUERY, ListeningMode.APPROVAL_LISTEN -> ListeningPolicy.NATURAL
        }
        runCatching { speechEngine.setNextListeningPolicy(nextPolicy) }

        speechEngine.startListening(
            onPartialResult = { partial ->
                runSerialized {
                    if (sessionId != speechSessionToken || turnEpoch != sessionEpoch) return@runSerialized
                    if (_state.value != AudioSessionState.LISTENING &&
                        _state.value != AudioSessionState.TRANSCRIBING
                    ) {
                        return@runSerialized
                    }
                    _snapshot.value = _snapshot.value.copy(partialTranscript = partial)
                    onPartialResult(partial)
                }
            },
            onEndOfSpeech = {
                runSerialized {
                    if (sessionId != speechSessionToken || turnEpoch != sessionEpoch) return@runSerialized
                    if (_state.value == AudioSessionState.LISTENING) {
                        pipelineTracer?.markSpeechEndpoint()
                        transitionToLocked(
                            target = AudioSessionState.TRANSCRIBING,
                            reason = "end_of_speech",
                            logicalOwner = logicalOwner,
                            micOwner = MicOwner.NONE,
                            listeningMode = mode,
                            priority = priority,
                            partialTranscript = _snapshot.value.partialTranscript
                        )
                    }
                }
            },
            onResult = { transcript ->
                runSerialized {
                    if (sessionId != speechSessionToken || turnEpoch != sessionEpoch) return@runSerialized
                    if (_state.value !in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING)) {
                        return@runSerialized
                    }
                    if (mode == ListeningMode.APPROVAL_LISTEN && approvalDeadlineMs > 0L && clockMs() > approvalDeadlineMs) {
                        cancelActiveSpeechSessionLocked(reason = "approval_deadline_expired_on_result", keepPartial = false)
                        settleIdleOrStandbyLocked("approval_deadline_expired_settled")
                        onError("Approval listening timed out")
                        return@runSerialized
                    }
                    pipelineTracer?.markFinalTranscript()
                    activeDeadlineToken += 1L
                    speechSessionToken += 1L
                    audioFocusController.abandonFocus()
                    lastAudioFocusStatus = AudioFocusStatus.NONE
                    onResult(transcript)
                }
            },
            onError = { err ->
                runSerialized {
                    if (sessionId != speechSessionToken || turnEpoch != sessionEpoch) return@runSerialized
                    activeDeadlineToken += 1L
                    speechSessionToken += 1L
                    audioFocusController.abandonFocus()
                    lastAudioFocusStatus = AudioFocusStatus.NONE
                    recordErrorTransitionLocked("speech_error", err)
                    onError(err)
                }
            }
        )
        return sessionId
    }

    private fun ensureAudioRouteMonitorStartedLocked() {
        if (audioRouteMonitorStarted) return
        audioRouteMonitorStarted = true
        runCatching {
            audioRouteMonitor.start { route, disruptiveDisconnect ->
                onAudioRouteChanged(route, disruptiveDisconnect)
            }
        }
    }

    private fun speakInternalLocked(
        text: String,
        utteranceId: String,
        nextAction: PostSpeechAction?,
        voiceOverrideName: String? = null,
        forceLocalPreview: Boolean = false,
        messageId: String? = null
    ): String {
        if (emergencyStopped) {
            _playbackStatus.value = VoicePlaybackStatus(
                stage = VoicePlaybackStage.FAILED,
                activeMessageId = messageId,
                failureReason = "Emergency audio stop active"
            )
            return ""
        }
        ensureAudioRouteMonitorStartedLocked()
        // Never allow passive TTS output to interrupt active explicit user speech capture.
        if (currentPriority.level > AudioPriority.SPEECH_OUTPUT.level &&
            _state.value in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING)
        ) {
            return ""
        }

        // Pause wake recognition strictly before opening TTS playback.
        stopWakeEngineLocked()
        if (_state.value in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING)) {
            speechSessionToken += 1L
            speechEngine.cancel()
        }

        val focusGranted = audioFocusController.requestFocus(forSpeechOutput = true) { status ->
            onAudioFocusChanged(status)
        }
        lastAudioFocusStatus = if (focusGranted) AudioFocusStatus.GRANTED else AudioFocusStatus.LOST_TRANSIENT
        if (!focusGranted) {
            val focusReason = audioFocusController.blockedFocusReason()
            _playbackStatus.value = VoicePlaybackStatus(
                stage = VoicePlaybackStage.FAILED,
                activeMessageId = messageId,
                failureReason = focusReason
            )
            recordErrorTransitionLocked("tts_focus_denied", focusReason)
            return ""
        }

        clearLastErrorLocked()
        if (_playbackStatus.value.stage == VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
            )
        }
        val ttsEpoch = mintTurnLocked("tts")
        activeTtsUtteranceId = utteranceId
        activeTtsEpoch = ttsEpoch
        activeTtsTurnId = activeTurnId
        activePlaybackMessageId = messageId
        activeLovqTextHint = text
        ttsPlaybackActive = true
        ttsResourcesReleased = false
        postSpeechAction = nextAction
        _playbackStatus.value = VoicePlaybackStatus(
            stage = VoicePlaybackStage.PREPARING,
            activeUtteranceId = utteranceId,
            activeMessageId = messageId,
            backendLabel = "",
            failureReason = null,
            turnId = activeTtsTurnId,
            sessionEpoch = ttsEpoch
        )
        if (ttsTurnTimeoutMs > 0L) {
            scheduleTurnDeadlineLocked(
                expectedEpoch = ttsEpoch,
                timeoutMs = ttsTurnTimeoutMs,
                reason = "tts_turn_deadline",
                onTimeout = {
                    val timedOutMsgId = activePlaybackMessageId
                    stopTtsInternalLocked()
                    activePlaybackMessageId = null
                    _playbackStatus.value = VoicePlaybackStatus(
                        stage = VoicePlaybackStage.FAILED,
                        activeMessageId = timedOutMsgId,
                        failureReason = "Speech playback timed out",
                        lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId,
                        turnId = activeTurnId,
                        sessionEpoch = sessionEpoch
                    )
                    if (_state.value == AudioSessionState.SPEAKING) {
                        transitionToLocked(
                            target = AudioSessionState.INTERRUPTED,
                            reason = "tts_deadline_expired",
                            logicalOwner = LogicalAudioOwner.NONE,
                            micOwner = MicOwner.NONE,
                            listeningMode = null,
                            priority = AudioPriority.IDLE
                        )
                    }
                    settleIdleOrStandbyLocked("tts_deadline_settled")
                }
            )
        }

        wakeWordEngine.setSelfOutputPlaybackActive(true)
        transitionToLocked(
            target = AudioSessionState.SPEAKING,
            reason = "tts_speak",
            logicalOwner = LogicalAudioOwner.TTS_PLAYBACK,
            micOwner = MicOwner.NONE,
            listeningMode = null,
            priority = AudioPriority.SPEECH_OUTPUT
        )
        return if (forceLocalPreview) {
            ttsEngine.speakLocalPreview(text, voiceOverrideName, utteranceId)
        } else {
            ttsEngine.speak(text, utteranceId)
        }
    }

    private fun beginSpeechStreamLocked(utteranceId: String, messageId: String? = null): String {
        if (emergencyStopped) {
            _playbackStatus.value = VoicePlaybackStatus(
                stage = VoicePlaybackStage.FAILED,
                activeMessageId = messageId,
                failureReason = "Emergency audio stop active"
            )
            return ""
        }
        ensureAudioRouteMonitorStartedLocked()
        if (currentPriority.level > AudioPriority.SPEECH_OUTPUT.level &&
            _state.value in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING)
        ) {
            return ""
        }
        stopWakeEngineLocked()
        if (_state.value in setOf(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING)) {
            speechSessionToken += 1L
            speechEngine.cancel()
        }
        val focusGranted = audioFocusController.requestFocus(forSpeechOutput = true) { status ->
            onAudioFocusChanged(status)
        }
        lastAudioFocusStatus = if (focusGranted) AudioFocusStatus.GRANTED else AudioFocusStatus.LOST_TRANSIENT
        if (!focusGranted) {
            val focusReason = audioFocusController.blockedFocusReason()
            _playbackStatus.value = VoicePlaybackStatus(
                stage = VoicePlaybackStage.FAILED,
                activeMessageId = messageId,
                failureReason = focusReason
            )
            recordErrorTransitionLocked("tts_focus_denied", focusReason)
            return ""
        }
        clearLastErrorLocked()
        if (_playbackStatus.value.stage == VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId
            )
        }
        val ttsEpoch = mintTurnLocked("tts_stream")
        activeTtsUtteranceId = utteranceId
        activeTtsEpoch = ttsEpoch
        activeTtsTurnId = activeTurnId
        activePlaybackMessageId = messageId
        activeLovqTextHint = ""
        ttsPlaybackActive = true
        ttsResourcesReleased = false
        postSpeechAction = null
        _playbackStatus.value = VoicePlaybackStatus(
            stage = VoicePlaybackStage.PREPARING,
            activeUtteranceId = utteranceId,
            activeMessageId = messageId,
            backendLabel = "",
            failureReason = null,
            turnId = activeTtsTurnId,
            sessionEpoch = ttsEpoch
        )
        if (ttsTurnTimeoutMs > 0L) {
            scheduleTurnDeadlineLocked(
                expectedEpoch = ttsEpoch,
                timeoutMs = ttsTurnTimeoutMs,
                reason = "tts_stream_deadline",
                onTimeout = {
                    val timedOutMsgId = activePlaybackMessageId
                    stopTtsInternalLocked()
                    activePlaybackMessageId = null
                    _playbackStatus.value = VoicePlaybackStatus(
                        stage = VoicePlaybackStage.FAILED,
                        activeMessageId = timedOutMsgId,
                        failureReason = "Speech playback timed out",
                        lastSpokenMessageId = _playbackStatus.value.lastSpokenMessageId,
                        turnId = activeTurnId,
                        sessionEpoch = sessionEpoch
                    )
                    if (_state.value == AudioSessionState.SPEAKING) {
                        transitionToLocked(
                            target = AudioSessionState.INTERRUPTED,
                            reason = "tts_deadline_expired",
                            logicalOwner = LogicalAudioOwner.NONE,
                            micOwner = MicOwner.NONE,
                            listeningMode = null,
                            priority = AudioPriority.IDLE
                        )
                    }
                    settleIdleOrStandbyLocked("tts_deadline_settled")
                }
            )
        }
        wakeWordEngine.setSelfOutputPlaybackActive(true)
        transitionToLocked(
            target = AudioSessionState.SPEAKING,
            reason = "tts_stream_speak",
            logicalOwner = LogicalAudioOwner.TTS_PLAYBACK,
            micOwner = MicOwner.NONE,
            listeningMode = null,
            priority = AudioPriority.SPEECH_OUTPUT
        )
        return if (ttsEngine.beginSpeechStream(utteranceId)) utteranceId else ""
    }

    private fun completeSpeechTurnLocked(utteranceId: String) {
        activeDeadlineToken += 1L
        val next = postSpeechAction
        postSpeechAction = null
        val finishedMessageId = activePlaybackMessageId
        val finishedTurnId = activeTtsTurnId
        val finishedEpoch = activeTtsEpoch
        activeTtsUtteranceId = null
        activeTtsEpoch = 0L
        activeTtsTurnId = null
        activePlaybackMessageId = null
        if (_playbackStatus.value.stage != VoicePlaybackStage.FAILED) {
            _playbackStatus.value = VoicePlaybackStatus(
                lastSpokenMessageId = finishedMessageId ?: _playbackStatus.value.lastSpokenMessageId,
                turnId = finishedTurnId,
                sessionEpoch = finishedEpoch
            )
        }
        audioFocusController.abandonFocus()
        lastAudioFocusStatus = AudioFocusStatus.NONE

        when (next) {
            is PostSpeechAction.StartVoiceQuery -> {
                if (!emergencyStopped && micPermissionChecker.hasRecordAudioPermission()) {
                    startSpeechSessionLocked(
                        mode = ListeningMode.VOICE_QUERY,
                        logicalOwner = LogicalAudioOwner.VOICE_QUERY,
                        priority = AudioPriority.VOICE_QUERY,
                        clearEmergencyStop = false,
                        approvalPlanId = null,
                        approvalDeadlineMs = 0L,
                        onPartialResult = {},
                        onResult = { query ->
                            settleAfterSpeechSessionLocked("wake_query_result", moveToThinking = true)
                            next.onQuery(query)
                        },
                        onError = next.onError
                    )
                    return
                }
            }
            is PostSpeechAction.StartApprovalListen -> {
                val gateApproved = approvalListenGate.onUtteranceDone(utteranceId)
                val queuedPlanId = pendingApprovalListen.take()
                if (gateApproved &&
                    queuedPlanId == next.planId &&
                    isApprovalSessionValidLocked(next.planId, next.deadlineMs)
                ) {
                    startSpeechSessionLocked(
                        mode = ListeningMode.APPROVAL_LISTEN,
                        logicalOwner = LogicalAudioOwner.APPROVAL_LISTEN,
                        priority = AudioPriority.APPROVAL_LISTEN,
                        clearEmergencyStop = false,
                        approvalPlanId = next.planId,
                        approvalDeadlineMs = next.deadlineMs,
                        onPartialResult = {},
                        onResult = { utterance ->
                            if (isApprovalSessionValidLocked(next.planId, next.deadlineMs)) {
                                settleAfterSpeechSessionLocked("approval_utterance_accepted", moveToThinking = false)
                                next.onUtterance(next.planId, utterance)
                            } else {
                                settleAfterSpeechSessionLocked("approval_utterance_expired", moveToThinking = false)
                            }
                        },
                        onError = next.onError
                    )
                    return
                }
            }
            null -> Unit
        }

        if (lastAgentState is AgentState.Thinking || lastAgentState is AgentState.ExecutingPlan) {
            transitionToLocked(
                target = AudioSessionState.THINKING,
                reason = "tts_finished_agent_still_thinking",
                logicalOwner = LogicalAudioOwner.AGENT_THINKING,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
        } else {
            wakeWordEngine.setSelfOutputPlaybackActive(false)
            val echoMs = AoraAdaptiveEchoPolicy.computeCooldownMs(
                enabled = aoraAdaptiveEchoEnabled && !continuousModeEnabled,
                recentTurnsCount = aoraRecentTurnsCount,
                availableRamMb = aoraAvailableRamMb,
                batteryPct = aoraBatteryLevelPct,
                batterySaverActive = batterySaverActive,
                thermalZone = aoraThermalZone,
                inForegroundApp = aoraInForegroundApp
            )
            if (echoMs > 0L && shouldEnterStandbyLocked()) {
                aoraInEchoWindow = true
                aoraEchoTargetMs = echoMs
                aoraEchoExpiresAtMs = clockMs() + echoMs
                aoraEchoToken += 1L
                val echoToken = aoraEchoToken
                delayedTurnScheduler(echoMs) {
                    runSerialized {
                        if (echoToken == aoraEchoToken) {
                            aoraInEchoWindow = false
                            aoraEchoTargetMs = 0L
                            aoraEchoExpiresAtMs = 0L
                            publishSnapshotLocked()
                        }
                    }
                }
            } else {
                aoraInEchoWindow = false
                aoraEchoTargetMs = 0L
                aoraEchoExpiresAtMs = 0L
            }
            settleIdleOrStandbyLocked("tts_completed")
            scheduleContinuousFollowUpLocked()
        }
    }

    private fun scheduleContinuousFollowUpLocked() {
        val qHandler = continuousQueryHandler ?: serviceWakeQueryHandler
        val eHandler = continuousErrorHandler ?: serviceWakeErrorHandler ?: {}
        if (!continuousModeEnabled ||
            !continuousConversationArmed ||
            emergencyStopped ||
            !ttsResourcesReleased ||
            ttsPlaybackActive ||
            !micPermissionChecker.hasRecordAudioPermission() ||
            qHandler == null
        ) {
            return
        }
        continuousTurnToken += 1L
        val token = continuousTurnToken
        delayedTurnScheduler(POST_TTS_ECHO_GUARD_MS) {
            runSerialized {
                if (token != continuousTurnToken ||
                    !continuousModeEnabled ||
                    !continuousConversationArmed ||
                    emergencyStopped ||
                    ttsPlaybackActive ||
                    !ttsResourcesReleased ||
                    !micPermissionChecker.hasRecordAudioPermission() ||
                    _state.value in setOf(
                        AudioSessionState.SPEAKING,
                        AudioSessionState.LISTENING,
                        AudioSessionState.TRANSCRIBING,
                        AudioSessionState.THINKING
                    )
                ) {
                    return@runSerialized
                }
                pipelineTracer?.beginTurn(fromWake = false)
                startSpeechSessionLocked(
                    mode = ListeningMode.VOICE_QUERY,
                    logicalOwner = LogicalAudioOwner.VOICE_QUERY,
                    priority = AudioPriority.VOICE_QUERY,
                    clearEmergencyStop = false,
                    approvalPlanId = null,
                    approvalDeadlineMs = 0L,
                    onPartialResult = {},
                    onResult = { query ->
                        settleAfterSpeechSessionLocked("continuous_voice_query_result", moveToThinking = true)
                        qHandler(query)
                    },
                    onError = { err ->
                        continuousConversationArmed = false
                        eHandler(err)
                    }
                )
            }
        }
    }

    private fun handleWakeDetected(token: Long, expectedEpoch: Long) = runSerialized {
        if (token != wakeSessionToken || expectedEpoch != wakeSessionEpoch) return@runSerialized
        if (_state.value != AudioSessionState.STANDBY ||
            _snapshot.value.micOwner != MicOwner.WAKE_WORD ||
            !micPermissionChecker.hasRecordAudioPermission() ||
            emergencyStopped ||
            ttsPlaybackActive ||
            aoraTempSuspended
        ) {
            return@runSerialized
        }

        val ignitionT0 = System.nanoTime()
        aoraInEchoWindow = false
        aoraEchoToken += 1L
        aoraLastActivationEpochMs = clockMs()
        aoraRecentTurnsCount += 1
        aoraLastDetectedPhrase = (wakeWordEngine as? LocalWakeWordDetector)?.diagnostics?.value?.lastDetectedPhrase
            ?: aoraLastDetectedPhrase
            ?: "@Hey_Ameila"

        // Release wake word ownership before speaking or opening foreground ASR.
        val wakeTail = wakeWordEngine.consumeLastWakeAudioTail()
        stopWakeEngineLocked()
        pipelineTracer?.beginTurn(fromWake = true)
        transitionToLocked(
            target = AudioSessionState.WAKE_DETECTED,
            reason = "wake_phrase_detected",
            logicalOwner = LogicalAudioOwner.VOICE_QUERY,
            micOwner = MicOwner.NONE,
            listeningMode = null,
            priority = AudioPriority.VOICE_QUERY
        )

        val onQuery = { query: String -> serviceWakeQueryHandler?.invoke(query) ?: Unit }
        val onErr = { err: String ->
            continuousConversationArmed = false
            serviceWakeErrorHandler?.invoke(err) ?: Unit
        }
        continuousTurnToken += 1L
        continuousQueryHandler = onQuery
        continuousErrorHandler = onErr
        continuousConversationArmed = continuousModeEnabled

        // AORA-003 parallel prewarm: warm ASR + TTS simultaneously without blocking IGNITION -> LISTENING.
        runCatching { speechEngine.prewarm() }
        runCatching { ttsEngine.warmUp() }

        val hasContinuingSpeech = tailHasSpeechEnergy(wakeTail)

        if (wakeGreetingText.isNotBlank() && !hasContinuingSpeech) {
            wakeTail?.fill(0f)
            val greetingId = UUID.randomUUID().toString()
            speakInternalLocked(
                text = wakeGreetingText,
                utteranceId = greetingId,
                nextAction = PostSpeechAction.StartVoiceQuery(onQuery = onQuery, onError = onErr)
            )
        } else {
            speechEngine.acceptWakePreRoll(wakeTail)
            startSpeechSessionLocked(
                mode = ListeningMode.VOICE_QUERY,
                logicalOwner = LogicalAudioOwner.VOICE_QUERY,
                priority = AudioPriority.VOICE_QUERY,
                clearEmergencyStop = false,
                approvalPlanId = null,
                approvalDeadlineMs = 0L,
                onPartialResult = {},
                onResult = { query ->
                    settleAfterSpeechSessionLocked("wake_query_result", moveToThinking = true)
                    onQuery(query)
                },
                onError = onErr
            )
        }
        aoraLastIgnitionLatencyMs = ((System.nanoTime() - ignitionT0) / 1_000_000L).coerceAtLeast(1L)
        publishSnapshotLocked()
    }

    private fun handleWakeFailure(token: Long, expectedEpoch: Long, message: String) = runSerialized {
        if (token != wakeSessionToken || expectedEpoch != wakeSessionEpoch) return@runSerialized
        stopWakeEngineLocked()
        refreshMicPermissionLocked()
        recordErrorTransitionLocked("wake_provider_failure", message)
    }

    private fun settleAfterSpeechSessionLocked(reason: String, moveToThinking: Boolean) {
        activeApprovalPlanId = null
        activeApprovalDeadlineMs = 0L
        activeApprovalResult = null
        if (moveToThinking) {
            runCatching { ttsEngine.warmUp() }
            transitionToLocked(
                target = AudioSessionState.THINKING,
                reason = reason,
                logicalOwner = LogicalAudioOwner.AGENT_THINKING,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE,
                partialTranscript = ""
            )
        } else {
            settleIdleOrStandbyLocked(reason)
        }
    }

    private fun settleIdleOrStandbyLocked(reason: String) {
        if (shouldEnterStandbyLocked()) {
            if (_state.value == AudioSessionState.STANDBY && _snapshot.value.micOwner == MicOwner.WAKE_WORD) {
                publishSnapshotLocked()
                return
            }
            wakeSessionToken += 1L
            val token = wakeSessionToken
            wakeSessionEpoch = sessionEpoch
            val expectedWakeEpoch = wakeSessionEpoch
            transitionToLocked(
                target = AudioSessionState.STANDBY,
                reason = reason,
                logicalOwner = LogicalAudioOwner.WAKE_STANDBY,
                micOwner = MicOwner.WAKE_WORD,
                listeningMode = null,
                priority = AudioPriority.WAKE_STANDBY,
                partialTranscript = ""
            )
            wakeWordEngine.startListening(
                onWakeDetected = { handleWakeDetected(token, expectedWakeEpoch) },
                onFailure = { err -> handleWakeFailure(token, expectedWakeEpoch, err) }
            )
        } else {
            stopWakeEngineLocked()
            if (_state.value != AudioSessionState.DISABLED) {
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = reason,
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE,
                    partialTranscript = ""
                )
            } else {
                publishSnapshotLocked()
            }
        }
    }

    private fun shouldEnterStandbyLocked(): Boolean =
        serviceActive &&
            wakeOptInEnabled &&
            !externalSentinelHandlesStandby &&
            !aoraTempSuspended &&
            !emergencyStopped &&
            (!screenLocked || aoraAllowScreenOffStandby) &&
            !batterySaverActive &&
            micPermissionChecker.hasRecordAudioPermission() &&
            !ttsPlaybackActive &&
            ttsResourcesReleased &&
            lastAudioFocusStatus != AudioFocusStatus.LOST &&
            lastAudioFocusStatus != AudioFocusStatus.LOST_TRANSIENT &&
            lastAgentState !is AgentState.Thinking &&
            lastAgentState !is AgentState.ExecutingPlan

    private fun isApprovalSessionValidLocked(planId: String, deadlineMs: Long): Boolean {
        if (emergencyStopped || !micPermissionChecker.hasRecordAudioPermission()) return false
        if (clockMs() > deadlineMs) return false
        val currentPlan = (lastAgentState as? AgentState.PlanProposed)?.plan?.planId
        return currentPlan == planId
    }

    private fun failClosedForMissingPermissionLocked(message: String) {
        stopWakeEngineLocked()
        speechSessionToken += 1L
        speechEngine.cancel()
        audioFocusController.abandonFocus()
        approvalListenGate.disarm()
        armedApprovalPlanId = null
        activeApprovalPlanId = null
        postSpeechAction = null
        pendingApprovalListen.onAgentState(AgentState.Idle)

        if (_state.value in setOf(
                AudioSessionState.WAKE_DETECTED,
                AudioSessionState.LISTENING,
                AudioSessionState.TRANSCRIBING
            )
        ) {
            recordErrorTransitionLocked("permission_revoked", message)
        } else if (_state.value != AudioSessionState.DISABLED) {
            _snapshot.value = _snapshot.value.copy(lastError = message)
            transitionToLocked(
                target = AudioSessionState.INTERRUPTED,
                reason = "permission_revoked",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
            transitionToLocked(
                target = AudioSessionState.DISABLED,
                reason = "permission_revoked_disabled",
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE
            )
        } else {
            _snapshot.value = _snapshot.value.copy(lastError = message)
            publishSnapshotLocked()
        }
    }

    private fun interruptAllInternalLocked(
        reason: String,
        enterDisabledImmediately: Boolean,
        preserveEmergencyStop: Boolean,
        abandonFocus: Boolean = true
    ) {
        emergencyStopped = preserveEmergencyStop
        sessionEpoch += 1L
        activeTurnId = null
        activeDeadlineToken += 1L
        continuousConversationArmed = false
        continuousTurnToken += 1L
        aoraEchoToken += 1L
        stopWakeEngineLocked()
        cancelActiveSpeechSessionLocked(reason = reason, keepPartial = false, abandonFocus = abandonFocus)
        stopTtsInternalLocked(abandonFocus = abandonFocus)
        activePlaybackMessageId = null
        approvalListenGate.disarm()
        postSpeechAction = null
        if (abandonFocus) {
            audioFocusController.abandonFocus()
        }

        if (enterDisabledImmediately) {
            if (_state.value != AudioSessionState.DISABLED) {
                transitionToLocked(
                    target = AudioSessionState.DISABLED,
                    reason = reason,
                    logicalOwner = LogicalAudioOwner.NONE,
                    micOwner = MicOwner.NONE,
                    listeningMode = null,
                    priority = AudioPriority.IDLE,
                    partialTranscript = ""
                )
            } else {
                publishSnapshotLocked()
            }
        } else if (_state.value != AudioSessionState.DISABLED && _state.value != AudioSessionState.INTERRUPTED) {
            transitionToLocked(
                target = AudioSessionState.INTERRUPTED,
                reason = reason,
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE,
                partialTranscript = ""
            )
        } else {
            publishSnapshotLocked()
        }
    }

    private fun cancelActiveSpeechSessionLocked(
        reason: String,
        keepPartial: Boolean,
        abandonFocus: Boolean = true
    ) {
        val hadActiveSpeech = _state.value in setOf(
            AudioSessionState.LISTENING,
            AudioSessionState.TRANSCRIBING
        )
        sessionEpoch += 1L
        activeTurnId = null
        activeDeadlineToken += 1L
        speechSessionToken += 1L
        activeSpeechCallbacksSessionId = 0L
        pendingVoiceQueryResult = null
        pendingVoiceQueryError = null
        activeApprovalPlanId = null
        activeApprovalDeadlineMs = 0L
        activeApprovalResult = null
        runCatching { speechEngine.cancel() }
        if (abandonFocus) {
            audioFocusController.abandonFocus()
            lastAudioFocusStatus = AudioFocusStatus.NONE
        }
        if (hadActiveSpeech) {
            transitionToLocked(
                target = AudioSessionState.INTERRUPTED,
                reason = reason,
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE,
                partialTranscript = if (keepPartial) _snapshot.value.partialTranscript else ""
            )
        }
    }

    private fun stopWakeEngineLocked() {
        wakeSessionToken += 1L
        wakeSessionEpoch = -1L
        runCatching { wakeWordEngine.stopListening() }
    }

    private fun stopTtsInternalLocked(abandonFocus: Boolean = true, skipEngineStop: Boolean = false) {
        activeDeadlineToken += 1L
        ttsPausedForFocus = false
        ttsPausedUtteranceId = null
        ttsEngine.setTransientDucking(false)
        LovqOutputEnvelopeBridge.listener = null
        _playbackRmsLevel.value = 0f
        lovqController?.endLiveVoice(activeLovqVoiceSessionId)
        activeLovqVoiceSessionId = null
        activeLovqTextHint = ""
        activeTtsUtteranceId = null
        activeTtsEpoch = 0L
        activeTtsTurnId = null
        ttsPlaybackActive = false
        ttsResourcesReleased = true
        postSpeechAction = null
        wakeWordEngine.setSelfOutputPlaybackActive(false)
        if (!skipEngineStop) {
            runCatching { ttsEngine.stop() }
        }
        if (abandonFocus) {
            audioFocusController.abandonFocus()
        }
    }

    private fun mintTurnLocked(prefix: String): Long {
        sessionEpoch += 1L
        activeDeadlineToken += 1L
        activeTurnId = "${prefix}-${sessionEpoch}-${UUID.randomUUID().toString().take(8)}"
        return sessionEpoch
    }

    private fun isActiveTtsCallbackLocked(utteranceId: String): Boolean =
        utteranceId.isNotBlank() &&
            utteranceId == activeTtsUtteranceId &&
            ttsPlaybackActive &&
            activeTtsEpoch == sessionEpoch

    private fun scheduleTurnDeadlineLocked(
        expectedEpoch: Long,
        timeoutMs: Long,
        reason: String,
        onTimeout: () -> Unit
    ) {
        if (timeoutMs <= 0L) return
        activeDeadlineToken += 1L
        val token = activeDeadlineToken
        val deadlineMs = clockMs() + timeoutMs
        delayedTurnScheduler(timeoutMs) {
            runSerialized {
                if (token != activeDeadlineToken || expectedEpoch != sessionEpoch) return@runSerialized
                if (clockMs() < deadlineMs) return@runSerialized
                activeDeadlineToken += 1L
                onTimeout()
            }
        }
    }

    private fun recordErrorTransitionLocked(reason: String, errorMessage: String) {
        _snapshot.value = _snapshot.value.copy(lastError = errorMessage)
        stopWakeEngineLocked()
        if (_state.value != AudioSessionState.ERROR) {
            transitionToLocked(
                target = AudioSessionState.ERROR,
                reason = reason,
                logicalOwner = LogicalAudioOwner.NONE,
                micOwner = MicOwner.NONE,
                listeningMode = null,
                priority = AudioPriority.IDLE,
                partialTranscript = ""
            )
        } else {
            publishSnapshotLocked()
        }
    }

    private fun transitionToLocked(
        target: AudioSessionState,
        reason: String,
        logicalOwner: LogicalAudioOwner,
        micOwner: MicOwner,
        listeningMode: ListeningMode?,
        priority: AudioPriority,
        partialTranscript: String = _snapshot.value.partialTranscript
    ) {
        val current = _state.value
        check(current == target || canTransition(current, target)) {
            "Illegal audio state transition: $current -> $target (reason=$reason)"
        }
        currentPriority = priority
        val previous = _snapshot.value
        if (current != target) {
            val edge = AudioStateTransition(
                from = current,
                to = target,
                reason = reason,
                sessionId = speechSessionToken,
                timestampMs = clockMs(),
                turnId = activeTurnId,
                sessionEpoch = sessionEpoch
            )
            _transitionHistory.value = (_transitionHistory.value + edge).takeLast(MAX_TRANSITION_HISTORY)
        }
        _state.value = target
        lovqController?.syncState(
            when (target) {
                AudioSessionState.WAKE_DETECTED,
                AudioSessionState.LISTENING,
                AudioSessionState.TRANSCRIBING -> LovqState.LISTENING
                AudioSessionState.THINKING -> LovqState.THINKING
                AudioSessionState.SPEAKING -> LovqState.SPEAKING
                else -> LovqState.IDLE
            }
        )
        if (micOwner == MicOwner.NONE) {
            amplitudeMonitor?.reset()
        }
        _snapshot.value = previous.copy(
            state = target,
            logicalOwner = logicalOwner,
            micOwner = micOwner,
            listeningMode = listeningMode,
            activeSessionId = speechSessionToken,
            activeTurnId = activeTurnId,
            sessionEpoch = sessionEpoch,
            partialTranscript = partialTranscript,
            wakeOptInEnabled = wakeOptInEnabled,
            hasMicPermission = micPermissionChecker.hasRecordAudioPermission(),
            hasAudioFocus = lastAudioFocusStatus == AudioFocusStatus.GRANTED,
            audioFocusStatus = lastAudioFocusStatus,
            audioRoute = lastRoute,
            emergencyStopped = emergencyStopped,
            speechProviderMode = speechProviderMode,
            activeSpeechBackend = activeSpeechBackend,
            continuousMode = continuousModeEnabled
        )
        publishAoraSnapshotLocked()
    }

    private fun publishSnapshotLocked() {
        val micGranted = runCatching { micPermissionChecker.hasRecordAudioPermission() }.getOrDefault(false)
        _snapshot.value = _snapshot.value.copy(
            activeTurnId = activeTurnId,
            sessionEpoch = sessionEpoch,
            wakeOptInEnabled = wakeOptInEnabled,
            hasMicPermission = micGranted,
            hasAudioFocus = lastAudioFocusStatus == AudioFocusStatus.GRANTED,
            audioFocusStatus = lastAudioFocusStatus,
            audioRoute = lastRoute,
            emergencyStopped = emergencyStopped,
            speechProviderMode = speechProviderMode,
            activeSpeechBackend = activeSpeechBackend,
            continuousMode = continuousModeEnabled
        )
        publishAoraSnapshotLocked()
    }

    private fun tailHasSpeechEnergy(tail: FloatArray?): Boolean {
        if (tail == null || tail.isEmpty()) return false
        val startIdx = (tail.size - 1600).coerceAtLeast(0)
        var sumSq = 0.0
        var count = 0
        for (i in startIdx until tail.size) {
            val v = tail[i]
            sumSq += v * v
            count += 1
        }
        if (count == 0) return false
        val rms = sqrt((sumSq / count).coerceAtLeast(1e-12)).toFloat()
        return rms >= 0.014f
    }

    private fun computeAoraStateLocked(nowMs: Long): AoraState {
        if (aoraRecovering) return AoraState.RECOVERING
        if (emergencyStopped || !wakeOptInEnabled) return AoraState.DISABLED
        if (aoraTempSuspended || batterySaverActive ||
            (screenLocked && !aoraAllowScreenOffStandby) ||
            lastAudioFocusStatus == AudioFocusStatus.LOST ||
            lastAudioFocusStatus == AudioFocusStatus.LOST_TRANSIENT
        ) {
            return if (_state.value in setOf(
                    AudioSessionState.LISTENING,
                    AudioSessionState.TRANSCRIBING,
                    AudioSessionState.THINKING,
                    AudioSessionState.SPEAKING
                )
            ) {
                when (_state.value) {
                    AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING -> AoraState.LISTENING
                    AudioSessionState.THINKING -> AoraState.THINKING
                    AudioSessionState.SPEAKING -> AoraState.SPEAKING
                    else -> AoraState.SUSPENDED
                }
            } else {
                AoraState.SUSPENDED
            }
        }
        return when (_state.value) {
            AudioSessionState.DISABLED -> if (aoraIsolatedSentinelRunning) AoraState.ZERO else AoraState.DISABLED
            AudioSessionState.INTERRUPTED, AudioSessionState.ERROR -> AoraState.SUSPENDED
            AudioSessionState.STANDBY -> if (aoraInEchoWindow && nowMs < aoraEchoExpiresAtMs) AoraState.ECHO else AoraState.ZERO
            AudioSessionState.WAKE_DETECTED -> AoraState.IGNITION
            AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING -> AoraState.LISTENING
            AudioSessionState.THINKING -> AoraState.THINKING
            AudioSessionState.SPEAKING -> AoraState.SPEAKING
        }
    }

    private fun publishAoraSnapshotLocked() {
        val nowMs = clockMs()
        val remainingEcho = if (aoraInEchoWindow && aoraEchoExpiresAtMs > nowMs) {
            (aoraEchoExpiresAtMs - nowMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val baseMetrics: AoraEnergyMetrics = if (externalSentinelHandlesStandby && aoraIsolatedSentinelRunning && aoraExternalMetrics != null) {
            aoraExternalMetrics!!
        } else {
            runCatching { wakeWordEngine.currentAoraMetrics() }
                .getOrDefault(AoraEnergyMetrics())
        }
        _aoraSnapshot.value = AoraStatusSnapshot(
            state = computeAoraStateLocked(nowMs),
            enabled = wakeOptInEnabled && !emergencyStopped,
            tempSuspended = aoraTempSuspended,
            suspendReason = aoraSuspendReason,
            isolatedSentinelEnabled = aoraIsolatedSentinelEnabled,
            isolatedSentinelRunning = aoraIsolatedSentinelRunning,
            screenOffStandbyEnabled = aoraAllowScreenOffStandby,
            isDefaultAssistant = aoraIsDefaultAssistant,
            ignoringBatteryOptimizations = aoraIgnoringBatteryOptimizations,
            deviceLocked = screenLocked,
            batteryLevelPct = aoraBatteryLevelPct,
            thermalZone = aoraThermalZone,
            lastDetectedPhrase = aoraLastDetectedPhrase,
            lastActivationEpochMs = aoraLastActivationEpochMs,
            lastIgnitionLatencyMs = aoraLastIgnitionLatencyMs,
            echoCooldownRemainingMs = remainingEcho,
            echoTargetCooldownMs = aoraEchoTargetMs,
            metrics = baseMetrics.copy(
                sentinelProcessPssMb = aoraSentinelPssMb
            )
        )
    }

    private fun clearLastErrorLocked() {
        _snapshot.value = _snapshot.value.copy(lastError = null)
    }

    private fun refreshMicPermissionLocked(): Boolean {
        val granted = runCatching { micPermissionChecker.hasRecordAudioPermission() }.getOrDefault(false)
        updateMicPermissionLocked(granted)
        return granted
    }

    private fun updateMicPermissionLocked(granted: Boolean) {
        _snapshot.value = _snapshot.value.copy(hasMicPermission = granted)
    }

    private fun runSerialized(block: () -> Unit) {
        if (executionLock.isHeldByCurrentThread && draining) {
            pendingQueue.addLast(block)
            return
        }
        executionLock.lock()
        try {
            pendingQueue.addLast(block)
            if (!draining) {
                draining = true
                try {
                    while (pendingQueue.isNotEmpty()) {
                        pendingQueue.removeFirst().invoke()
                    }
                } finally {
                    draining = false
                }
            }
        } finally {
            executionLock.unlock()
        }
    }

    companion object {
        const val DEFAULT_APPROVAL_TIMEOUT_MS = 30_000L
        const val DEFAULT_SPEECH_TURN_TIMEOUT_MS = 45_000L
        const val DICTATION_FLOW_DEADLINE_MS = 190_000L
        const val DEFAULT_TTS_TURN_TIMEOUT_MS = 120_000L
        const val DEFAULT_WAKE_GREETING = ""
        const val POST_TTS_ECHO_GUARD_MS = 240L
        private const val TRANSIENT_FOCUS_RESUME_WINDOW_MS = 15_000L
        private const val MAX_TRANSITION_HISTORY = 64

        val VALID_TRANSITIONS: Map<AudioSessionState, Set<AudioSessionState>> = mapOf(
            AudioSessionState.DISABLED to setOf(
                AudioSessionState.STANDBY,
                AudioSessionState.LISTENING,
                AudioSessionState.SPEAKING,
                AudioSessionState.THINKING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.STANDBY to setOf(
                AudioSessionState.WAKE_DETECTED,
                AudioSessionState.LISTENING,
                AudioSessionState.SPEAKING,
                AudioSessionState.THINKING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.WAKE_DETECTED to setOf(
                AudioSessionState.SPEAKING,
                AudioSessionState.LISTENING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.LISTENING to setOf(
                AudioSessionState.TRANSCRIBING,
                AudioSessionState.THINKING,
                AudioSessionState.SPEAKING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.TRANSCRIBING to setOf(
                AudioSessionState.THINKING,
                AudioSessionState.SPEAKING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.THINKING to setOf(
                AudioSessionState.SPEAKING,
                AudioSessionState.LISTENING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.SPEAKING to setOf(
                AudioSessionState.LISTENING,
                AudioSessionState.THINKING,
                AudioSessionState.INTERRUPTED,
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.ERROR
            ),
            AudioSessionState.INTERRUPTED to setOf(
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.LISTENING,
                AudioSessionState.SPEAKING,
                AudioSessionState.ERROR
            ),
            AudioSessionState.ERROR to setOf(
                AudioSessionState.STANDBY,
                AudioSessionState.DISABLED,
                AudioSessionState.LISTENING,
                AudioSessionState.SPEAKING,
                AudioSessionState.INTERRUPTED
            )
        )

        fun canTransition(from: AudioSessionState, to: AudioSessionState): Boolean =
            VALID_TRANSITIONS[from]?.contains(to) == true
    }
}
