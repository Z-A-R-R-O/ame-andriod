package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSessionCoordinatorTest {

    private class ExclusiveMicTracker {
        var activeWakeCount = 0
        var activeSpeechCount = 0
        var maxConcurrentMicConsumers = 0

        fun onWakeStarted() {
            activeWakeCount += 1
            recordMax()
            check(activeWakeCount + activeSpeechCount <= 1) {
                "Overlap detected: wake=$activeWakeCount speech=$activeSpeechCount"
            }
        }

        fun onWakeStopped() {
            activeWakeCount = (activeWakeCount - 1).coerceAtLeast(0)
        }

        fun onSpeechStarted() {
            activeSpeechCount += 1
            recordMax()
            check(activeWakeCount + activeSpeechCount <= 1) {
                "Overlap detected: wake=$activeWakeCount speech=$activeSpeechCount"
            }
        }

        fun onSpeechStopped() {
            activeSpeechCount = (activeSpeechCount - 1).coerceAtLeast(0)
        }

        private fun recordMax() {
            val total = activeWakeCount + activeSpeechCount
            if (total > maxConcurrentMicConsumers) {
                maxConcurrentMicConsumers = total
            }
        }
    }

    private class FakeWakeEngine(private val tracker: ExclusiveMicTracker) : WakeWordEnginePort {
        var isActive = false
        var startCount = 0
        var stopCount = 0
        var destroyCount = 0
        private var activeToken = 0
        private val retainedWakeCallbacks = mutableListOf<() -> Unit>()
        var failNextStartMessage: String? = null

        override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
            failNextStartMessage?.let { msg ->
                failNextStartMessage = null
                onFailure(msg)
                return
            }
            if (!isActive) {
                tracker.onWakeStarted()
                isActive = true
            }
            startCount += 1
            activeToken += 1
            val token = activeToken
            retainedWakeCallbacks += {
                onWakeDetected()
            }
            latestWakeCallback = {
                if (token == activeToken) onWakeDetected()
            }
            staleWakeCallback = retainedWakeCallbacks.first()
        }

        var latestWakeCallback: (() -> Unit)? = null
        var staleWakeCallback: (() -> Unit)? = null

        fun simulateWakeDetected() {
            latestWakeCallback?.invoke()
        }

        fun simulateStaleWakeDetected() {
            staleWakeCallback?.invoke()
        }

        override fun stopListening() {
            stopCount += 1
            activeToken += 1
            if (isActive) {
                isActive = false
                tracker.onWakeStopped()
            }
        }

        override fun destroy() {
            stopListening()
            destroyCount += 1
        }
    }

    private class FakeSpeechEngine(private val tracker: ExclusiveMicTracker) : SpeechRecognitionPort {
        var isActive = false
        var startCount = 0
        var cancelCount = 0
        var destroyCount = 0

        var failOnStartMessage: String? = null

        private var latestOnResult: ((String) -> Unit)? = null
        private var latestOnPartial: ((String) -> Unit)? = null
        private var latestOnEndOfSpeech: (() -> Unit)? = null
        private var latestOnError: ((String) -> Unit)? = null

        var staleOnResult: ((String) -> Unit)? = null
        var staleOnPartial: ((String) -> Unit)? = null
        var staleOnError: ((String) -> Unit)? = null

        override fun startListening(
            onResult: (String) -> Unit,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onError: (String) -> Unit
        ) {
            failOnStartMessage?.let { err ->
                failOnStartMessage = null
                onError(err)
                return
            }
            if (!isActive) {
                tracker.onSpeechStarted()
                isActive = true
            }
            startCount += 1
            if (staleOnResult == null) staleOnResult = onResult
            if (staleOnPartial == null) staleOnPartial = onPartialResult
            if (staleOnError == null) staleOnError = onError
            latestOnResult = onResult
            latestOnPartial = onPartialResult
            latestOnEndOfSpeech = onEndOfSpeech
            latestOnError = onError
        }

        fun emitPartial(text: String) {
            latestOnPartial?.invoke(text)
        }

        fun emitEndOfSpeech() {
            latestOnEndOfSpeech?.invoke()
        }

        fun emitResult(text: String) {
            if (isActive) {
                isActive = false
                tracker.onSpeechStopped()
            }
            latestOnResult?.invoke(text)
        }

        fun emitError(message: String) {
            if (isActive) {
                isActive = false
                tracker.onSpeechStopped()
            }
            latestOnError?.invoke(message)
        }

        override fun stopListening() {
            if (isActive) {
                isActive = false
                tracker.onSpeechStopped()
            }
        }

        override fun cancel() {
            cancelCount += 1
            stopListening()
        }

        override fun destroy() {
            cancel()
            destroyCount += 1
        }
    }

    private class FakeTtsEngine : TextToSpeechPort {
        override var onCompletionListener: ((String) -> Unit)? = null
        val spokenTexts = mutableListOf<Pair<String, String>>()
        var stopCount = 0
        var destroyCount = 0
        var isSpeaking = false
        var lastUtteranceId: String? = null

        override fun speak(text: String, utteranceId: String): String {
            isSpeaking = true
            lastUtteranceId = utteranceId
            spokenTexts += text to utteranceId
            return utteranceId
        }

        fun completeLast(utteranceId: String = lastUtteranceId.orEmpty()) {
            isSpeaking = false
            onCompletionListener?.invoke(utteranceId)
        }

        override fun stop() {
            stopCount += 1
            isSpeaking = false
        }

        override fun destroy() {
            stop()
            destroyCount += 1
        }
    }

    private class FakeAudioFocusController : AudioFocusController {
        var grantNextFocus = true
        var activeFocus = false
        var abandonCount = 0
        private var focusListener: ((AudioFocusStatus) -> Unit)? = null

        override fun requestFocus(
            forSpeechOutput: Boolean,
            onFocusChanged: (AudioFocusStatus) -> Unit
        ): Boolean {
            if (!grantNextFocus) return false
            activeFocus = true
            focusListener = onFocusChanged
            return true
        }

        fun simulateFocusChange(status: AudioFocusStatus) {
            focusListener?.invoke(status)
        }

        override fun abandonFocus() {
            activeFocus = false
            focusListener = null
            abandonCount += 1
        }
    }

    private class FakeAudioRouteMonitor : AudioRouteMonitor {
        var started = false
        var stopCount = 0
        private var routeCallback: ((AudioRoute, Boolean) -> Unit)? = null

        override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {
            started = true
            routeCallback = onRouteChanged
            onRouteChanged(AudioRoute.BUILTIN, false)
        }

        fun emitRoute(route: AudioRoute, disruptiveDisconnect: Boolean = false) {
            routeCallback?.invoke(route, disruptiveDisconnect)
        }

        override fun stop() {
            started = false
            routeCallback = null
            stopCount += 1
        }
    }

    private class Fixture(
        var micGranted: Boolean = true,
        var nowMs: Long = 1_000L,
        approvalTimeoutMs: Long = 10_000L
    ) {
        val tracker = ExclusiveMicTracker()
        val wake = FakeWakeEngine(tracker)
        val speech = FakeSpeechEngine(tracker)
        val tts = FakeTtsEngine()
        val focus = FakeAudioFocusController()
        val route = FakeAudioRouteMonitor()

        val queryResults = mutableListOf<String>()
        val approvalResults = mutableListOf<Pair<String, String>>()

        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = wake,
            speechEngine = speech,
            ttsEngine = tts,
            audioFocusController = focus,
            audioRouteMonitor = route,
            micPermissionChecker = MicPermissionChecker { micGranted },
            clockMs = { nowMs },
            approvalTimeoutMs = approvalTimeoutMs
        )

        fun startService(wakeEnabled: Boolean = true, wakeGreeting: String = "OpenDroid online.") {
            coordinator.onServiceStarted(
                wakeGreeting = wakeGreeting,
                onVoiceQueryResult = { q -> queryResults += q },
                onVoiceQueryError = {},
                onApprovalUtterance = { id, u -> approvalResults += id to u },
                onApprovalError = {}
            )
            coordinator.setWakeWordEnabled(wakeEnabled)
        }

        fun proposedPlan(id: String = "plan-1") = AgentState.PlanProposed(
            Plan(
                planId = id,
                goal = "Open settings",
                estimatedDuration = "1m",
                estimatedSteps = 1,
                steps = emptyList(),
                status = PlanStatus.PROPOSED
            )
        )
    }

    @Test
    fun `transition table permits valid edges and rejects invalid jumps`() {
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.DISABLED, AudioSessionState.STANDBY))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.STANDBY, AudioSessionState.WAKE_DETECTED))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.WAKE_DETECTED, AudioSessionState.SPEAKING))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.SPEAKING, AudioSessionState.LISTENING))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.LISTENING, AudioSessionState.TRANSCRIBING))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.TRANSCRIBING, AudioSessionState.THINKING))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.THINKING, AudioSessionState.SPEAKING))
        assertTrue(AudioSessionCoordinator.canTransition(AudioSessionState.INTERRUPTED, AudioSessionState.DISABLED))

        // Invalid edges must never be allowed
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.DISABLED, AudioSessionState.WAKE_DETECTED))
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.DISABLED, AudioSessionState.TRANSCRIBING))
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.STANDBY, AudioSessionState.TRANSCRIBING))
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.THINKING, AudioSessionState.TRANSCRIBING))
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.SPEAKING, AudioSessionState.WAKE_DETECTED))
        assertFalse(AudioSessionCoordinator.canTransition(AudioSessionState.DISABLED, AudioSessionState.DISABLED))
    }

    @Test
    fun `exclusive microphone ownership never permits wake and speech capture simultaneously`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)

        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertEquals(MicOwner.WAKE_WORD, f.coordinator.snapshot.value.micOwner)
        assertTrue(f.coordinator.snapshot.value.hasAndroidMicOwnership)
        assertTrue(f.wake.isActive)

        // User push-to-talk preempts wake standby with exclusive mic ownership
        val results = mutableListOf<String>()
        f.coordinator.startDictation(onResult = { results += it }, onError = {})
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
        assertEquals(LogicalAudioOwner.USER_DICTATION, f.coordinator.snapshot.value.logicalOwner)
        assertEquals(MicOwner.SPEECH_RECOGNITION, f.coordinator.snapshot.value.micOwner)
        assertFalse(f.wake.isActive)
        assertTrue(f.speech.isActive)

        // End of speech releases Android mic capture cleanly while transcribing
        f.speech.emitPartial("check calendar")
        f.speech.emitEndOfSpeech()
        assertEquals(AudioSessionState.TRANSCRIBING, f.coordinator.state.value)
        assertEquals("check calendar", f.coordinator.snapshot.value.partialTranscript)

        f.speech.emitResult("check my calendar")
        assertEquals(listOf("check my calendar"), results)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertEquals(1, f.tracker.maxConcurrentMicConsumers)
    }

    @Test
    fun `concurrent activation arbitration prioritizes user mic over TTS and wake`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)

        f.coordinator.speak("Playing summary", utteranceId = "tts-1")
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        assertEquals(LogicalAudioOwner.TTS_PLAYBACK, f.coordinator.snapshot.value.logicalOwner)
        assertEquals(MicOwner.NONE, f.coordinator.snapshot.value.micOwner)
        assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)
        assertFalse(f.wake.isActive)

        // Explicit user mic interrupts TTS playback cleanly
        var captured = ""
        f.coordinator.startDictation(onResult = { captured = it }, onError = {})
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
        assertFalse(f.tts.isSpeaking)
        assertEquals(1, f.tts.stopCount)

        // Unsolicited passive TTS must NOT knock down active user push-to-talk dictation
        val rejectedSpeakId = f.coordinator.speak("Background chat output", utteranceId = "bg-1")
        assertEquals("", rejectedSpeakId)
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)

        f.speech.emitResult("open notes")
        assertEquals("open notes", captured)
    }

    @Test
    fun `cancellation and stale callbacks from old sessions or TTS are dropped`() {
        val f = Fixture()
        f.startService(wakeEnabled = false)

        val delivered = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val s1 = f.coordinator.startDictation(
            onResult = { delivered += it },
            onError = { errors += it }
        )
        assertTrue(s1 != null)
        f.speech.emitPartial("hello")

        val preserved = f.coordinator.cancelDictation(s1)
        assertEquals("hello", preserved)
        assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)

        // Stale callbacks from s1 arriving asynchronously must have zero effect
        f.speech.staleOnPartial?.invoke("stale partial")
        f.speech.staleOnResult?.invoke("stale result")
        f.speech.staleOnError?.invoke("stale error")

        assertTrue(delivered.isEmpty())
        assertTrue(errors.isEmpty())
        assertNull(f.coordinator.snapshot.value.lastError)

        // Stale TTS completion after stop() must not trigger standby or post-speech action
        f.coordinator.setWakeWordEnabled(true)
        f.coordinator.speak("Prompt", utteranceId = "u-stale")
        f.coordinator.stopSpeaking()
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        f.tts.completeLast("u-stale")
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
    }

    @Test
    fun `wake resumes only after TTS playback completion and confirmed resource release`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)
        assertEquals(1, f.wake.startCount)

        f.coordinator.speak("Hello Zarro", utteranceId = "u-release")
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        assertFalse(f.wake.isActive)

        // Playback finishes, but underlying audio hardware/player release is NOT yet confirmed
        f.coordinator.onTtsPlaybackFinished("u-release", resourcesReleased = false)
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        assertFalse(f.wake.isActive)
        assertEquals(1, f.wake.startCount)

        // Now confirm resource release -> wake standby resumes cleanly
        f.coordinator.confirmTtsResourcesReleased("u-release")
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertTrue(f.wake.isActive)
        assertEquals(2, f.wake.startCount)

        // Stale wake callback captured before TTS pause is ignored cleanly
        f.wake.simulateStaleWakeDetected()
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)

        // Valid wake phrase enters WAKE_DETECTED -> speaks greeting BEFORE opening query mic
        f.wake.simulateWakeDetected()
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        assertFalse(f.speech.isActive)

        f.tts.completeLast()
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
        assertEquals(ListeningMode.VOICE_QUERY, f.coordinator.snapshot.value.listeningMode)
        assertTrue(f.speech.isActive)

        f.speech.emitResult("what is my next meeting")
        assertEquals(listOf("what is my next meeting"), f.queryResults)
        assertEquals(AudioSessionState.THINKING, f.coordinator.state.value)
        f.coordinator.onAgentStateChanged(AgentState.Idle)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
    }

    @Test
    fun `expired approval session refuses mic opening and ignores late approval results`() {
        val f = Fixture(nowMs = 1_000L, approvalTimeoutMs = 5_000L)
        f.startService(wakeEnabled = true)

        val plan = f.proposedPlan("plan-expire")
        f.coordinator.onAgentStateChanged(plan)
        val promptId = f.tts.lastUtteranceId!!
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)

        // Advance time past expiration while prompt plays
        f.nowMs = 7_500L
        f.tts.completeLast(promptId)

        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertFalse("Mic must not open for an expired approval session", f.speech.isActive)

        // Also verify mid-listen expiration discards the spoken approval utterance
        f.nowMs = 10_000L
        val plan2 = f.proposedPlan("plan-mid-expire")
        f.coordinator.onAgentStateChanged(plan2)
        val promptId2 = f.tts.lastUtteranceId!!
        f.nowMs = 11_000L
        f.tts.completeLast(promptId2)
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
        assertEquals(ListeningMode.APPROVAL_LISTEN, f.coordinator.snapshot.value.listeningMode)

        // Deadline was 10_000 + 5_000 = 15_000; expire at 16_000 before result arrives
        f.nowMs = 16_000L
        f.speech.emitResult("approve")
        assertTrue("Expired approval utterance must never authorize plan", f.approvalResults.isEmpty())
    }

    @Test
    fun `permission revocation fails closed and prevents silent reactivation`() {
        val f = Fixture(micGranted = true)
        f.startService(wakeEnabled = true)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertTrue(f.wake.isActive)

        // Revoke RECORD_AUDIO while standby is active
        f.micGranted = false
        f.coordinator.onPermissionRevoked()

        assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)
        assertFalse(f.wake.isActive)
        assertFalse(f.coordinator.snapshot.value.hasMicPermission)
        assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)

        // Enabling wake or requesting dictation while revoked must fail closed
        f.coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)
        assertFalse(f.wake.isActive)

        var micErr = ""
        val session = f.coordinator.startDictation(onResult = {}, onError = { micErr = it })
        assertNull(session)
        assertEquals(AudioSessionState.ERROR, f.coordinator.state.value)
        assertEquals("Microphone permission required", micErr)
        assertFalse(f.speech.isActive)

        // Revoke mid-active LISTENING session fails closed immediately
        f.micGranted = true
        f.coordinator.refreshMicPermission()
        f.coordinator.startDictation(onResult = {}, onError = {})
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
        f.micGranted = false
        f.coordinator.refreshMicPermission()
        assertEquals(AudioSessionState.ERROR, f.coordinator.state.value)
        assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)
    }

    @Test
    fun `service shutdown cleans up wake, speech, TTS, focus, and route monitor`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)
        assertTrue(f.route.started)

        f.coordinator.startVoiceQuery(onResult = {}, onError = {})
        assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)

        f.coordinator.onServiceDestroyed()

        assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)
        assertFalse(f.wake.isActive)
        assertFalse(f.speech.isActive)
        assertFalse(f.route.started)
        assertFalse(f.focus.activeFocus)
        assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)
    }

    @Test
    fun `provider failures, audio focus loss, and noisy route disconnects handled deterministically`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)

        // Audio focus transient loss during active speech interrupts playback and regains standby on focus return
        f.coordinator.speak("Hold for call", utteranceId = "focus-tts")
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        f.focus.simulateFocusChange(AudioFocusStatus.LOST_TRANSIENT)
        assertEquals(AudioSessionState.INTERRUPTED, f.coordinator.state.value)
        assertFalse(f.tts.isSpeaking)
        assertFalse(f.wake.isActive)

        f.focus.simulateFocusChange(AudioFocusStatus.GRANTED)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertTrue(f.wake.isActive)

        // Disruptive BT/headset disconnect during TTS interrupts playback instead of leaking speaker audio
        f.coordinator.speak("Private answer", utteranceId = "priv-1")
        f.route.emitRoute(AudioRoute.BUILTIN, disruptiveDisconnect = true)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
        assertFalse(f.tts.isSpeaking)

        // Provider error surfaces ERROR without stuck mic
        f.speech.failOnStartMessage = "Speech recognition not available on this device"
        var recordedErr = ""
        f.coordinator.startDictation(onResult = {}, onError = { recordedErr = it })
        assertEquals(AudioSessionState.ERROR, f.coordinator.state.value)
        assertEquals("Speech recognition not available on this device", recordedErr)
        assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)

        f.coordinator.clearError()
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
    }

    @Test
    fun `repeated rapid start stop and emergency stop cycles preserve single-owner invariants`() {
        val f = Fixture()
        f.startService(wakeEnabled = false)

        repeat(40) { idx ->
            val session = f.coordinator.startDictation(onResult = {}, onError = {})
            assertTrue("cycle $idx should start", session != null)
            assertEquals(AudioSessionState.LISTENING, f.coordinator.state.value)
            if (idx % 2 == 0) {
                f.coordinator.cancelDictation(session)
                assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)
            } else {
                f.coordinator.emergencyStop()
                assertEquals(AudioSessionState.DISABLED, f.coordinator.state.value)
            }
            assertFalse(f.coordinator.snapshot.value.hasAndroidMicOwnership)
        }

        assertEquals(1, f.tracker.maxConcurrentMicConsumers)
    }

    @Test
    fun `flash v stopSpeaking cuts active tts output immediately`() {
        val f = Fixture()
        f.startService(wakeEnabled = true)
        f.coordinator.speak("Long assistant reply in progress.", utteranceId = "flash5-cut")
        assertEquals(AudioSessionState.SPEAKING, f.coordinator.state.value)
        assertTrue(f.tts.isSpeaking)

        f.coordinator.stopSpeaking()
        assertFalse(f.tts.isSpeaking)
        assertEquals(AudioSessionState.STANDBY, f.coordinator.state.value)
    }

    @Test
    fun `lifelike blocked audio focus exposes caller reason cleanly without mutating state`() {
        val tracker = ExclusiveMicTracker()
        val wake = FakeWakeEngine(tracker)
        val speech = FakeSpeechEngine(tracker)
        val tts = FakeTtsEngine()
        val callFocusCtrl = object : AudioFocusController {
            override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean = false
            override fun abandonFocus() {}
            override fun blockedFocusReason(): String = "Paused during active phone or voice call"
        }
        val coord = AudioSessionCoordinator(
            wakeWordEngine = wake,
            speechEngine = speech,
            ttsEngine = tts,
            audioFocusController = callFocusCtrl,
            audioRouteMonitor = FakeAudioRouteMonitor(),
            micPermissionChecker = MicPermissionChecker { true }
        )
        coord.onServiceStarted(onVoiceQueryResult = {}, onApprovalUtterance = { _, _ -> })
        coord.speakMessage(messageId = "msg-call", text = "Hi Zarro, checking updates.")

        assertEquals(VoicePlaybackStage.FAILED, coord.playbackStatus.value.stage)
        assertEquals("Paused during active phone or voice call", coord.playbackStatus.value.failureReason)
        assertEquals(AudioSessionState.ERROR, coord.state.value)
        assertFalse(tts.isSpeaking)
    }
}
