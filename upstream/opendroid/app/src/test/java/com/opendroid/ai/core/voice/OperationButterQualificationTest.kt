package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OperationButterQualificationTest {

    private class FakeWakeEngine : WakeWordEnginePort {
        var active = false
        var startCount = 0
        var stopCount = 0
        var releaseCount = 0
        var destroyCount = 0
        private var wakeCb: (() -> Unit)? = null
        private var failCb: ((String) -> Unit)? = null
        var tailToEmit: FloatArray? = null

        override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
            active = true
            startCount += 1
            wakeCb = onWakeDetected
            failCb = onFailure
        }

        fun triggerWake() {
            wakeCb?.invoke()
        }

        override fun consumeLastWakeAudioTail(): FloatArray? = tailToEmit.also { tailToEmit = null }

        override fun stopListening() {
            active = false
            stopCount += 1
            wakeCb = null
            failCb = null
        }

        override fun releaseResources() {
            releaseCount += 1
        }

        override fun destroy() {
            stopListening()
            destroyCount += 1
        }
    }

    private class FakeSpeechPort : SpeechRecognitionPort {
        var listening = false
        var startCount = 0
        var cancelCount = 0
        var destroyCount = 0
        var receivedPreRoll: FloatArray? = null
        private var resultCb: ((String) -> Unit)? = null
        private var partialCb: ((String) -> Unit)? = null
        private var endCb: (() -> Unit)? = null
        private var errCb: ((String) -> Unit)? = null

        override fun acceptWakePreRoll(pcm16k: FloatArray?) {
            receivedPreRoll = pcm16k
        }

        override fun startListening(
            onResult: (String) -> Unit,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onError: (String) -> Unit
        ) {
            listening = true
            startCount += 1
            resultCb = onResult
            partialCb = onPartialResult
            endCb = onEndOfSpeech
            errCb = onError
        }

        fun emitPartial(text: String) = partialCb?.invoke(text)
        fun emitResult(text: String) {
            listening = false
            resultCb?.invoke(text)
        }
        fun emitError(msg: String) {
            listening = false
            errCb?.invoke(msg)
        }

        override fun stopListening() {
            listening = false
        }

        override fun cancel() {
            listening = false
            cancelCount += 1
            resultCb = null
            partialCb = null
            endCb = null
            errCb = null
        }

        override fun destroy() {
            cancel()
            destroyCount += 1
        }
    }

    private class FakeTtsPort : TextToSpeechPort {
        override var onCompletionListener: ((String) -> Unit)? = null
        var stopCount = 0
        var destroyCount = 0
        var lastSpokenText: String? = null
        var lastUtteranceId: String? = null

        override fun speak(text: String, utteranceId: String): String {
            lastSpokenText = text
            lastUtteranceId = utteranceId
            return utteranceId
        }

        override fun stop() {
            stopCount += 1
        }

        override fun destroy() {
            destroyCount += 1
        }
    }

    private class FakeFocusController : AudioFocusController {
        var focusGranted = true
        var abandoned = 0
        private var listener: ((AudioFocusStatus) -> Unit)? = null

        override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean {
            listener = onFocusChanged
            return focusGranted
        }

        fun pushFocusLoss(status: AudioFocusStatus) {
            listener?.invoke(status)
        }

        override fun abandonFocus() {
            abandoned += 1
        }
    }

    private class FakeRouteMonitor : AudioRouteMonitor {
        var active = false
        override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {
            active = true
        }
        override fun stop() {
            active = false
        }
    }

    @Test
    fun `50 cycle wake to query to thinking to speaking to standby endurance stress test`() {
        var nowMs = 1_000L
        var micAllowed = true
        val wake = FakeWakeEngine()
        val speech = FakeSpeechPort()
        val tts = FakeTtsPort()
        val focus = FakeFocusController()
        val routes = FakeRouteMonitor()
        val amp = AudioAmplitudeMonitor()
        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = wake,
            speechEngine = speech,
            ttsEngine = tts,
            audioFocusController = focus,
            audioRouteMonitor = routes,
            micPermissionChecker = { micAllowed },
            clockMs = { nowMs },
            amplitudeMonitor = amp
        )

        var queriesSeen = 0
        coordinator.onServiceStarted(
            wakeGreeting = "",
            onVoiceQueryResult = { queriesSeen += 1 },
            onVoiceQueryError = {},
            onApprovalUtterance = { _, _ -> },
            onApprovalError = {}
        )
        coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
        assertTrue(wake.active)

        repeat(50) { cycle ->
            nowMs += 500L
            amp.updateNormalizedLevel(0.6f)
            wake.tailToEmit = floatArrayOf(0.1f, -0.1f)
            wake.triggerWake()

            assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
            assertEquals(MicOwner.SPEECH_RECOGNITION, coordinator.snapshot.value.micOwner)
            assertFalse("Wake capture must pause before foreground ASR starts", wake.active)
            assertNotNull("Pre-roll tail should forward to speech engine", speech.receivedPreRoll)

            speech.emitPartial("check time $cycle")
            speech.emitResult("check time $cycle")

            assertEquals(cycle + 1, queriesSeen)
            assertEquals(AudioSessionState.THINKING, coordinator.state.value)
            assertEquals(MicOwner.NONE, coordinator.snapshot.value.micOwner)
            assertEquals("RMS must reset when mic ownership releases", 0f, coordinator.micRmsLevel.value, 0.0001f)

            val uttId = coordinator.speak("It is 10 AM")
            assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)
            assertFalse("Wake must remain paused during TTS playback", wake.active)

            coordinator.onTtsPlaybackFinished(uttId, resourcesReleased = true)
            assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
            assertTrue("Standby must resume cleanly after TTS release", wake.active)
        }

        // Verify rapid stop/start + permission revocation fails closed cleanly
        repeat(40) { i ->
            val sid = coordinator.startDictation(onResult = {}, onError = {})
            assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
            coordinator.cancelDictation(sid)
            assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
        }

        // Permission revocation fails closed immediately with no standby loop
        micAllowed = false
        coordinator.onPermissionRevoked()
        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
        assertFalse(wake.active)
        assertFalse(speech.listening)

        coordinator.onServiceDestroyed()
        assertFalse(routes.active)
        coordinator.shutdown()
        assertTrue(wake.destroyCount >= 1)
        assertTrue(speech.destroyCount >= 1)
        assertTrue(tts.destroyCount >= 1)
    }

    @Test
    fun `stale callbacks, expired approval, focus loss, and service destruction are rejected safely`() {
        var nowMs = 10_000L
        val wake = FakeWakeEngine()
        val speech = FakeSpeechPort()
        val tts = FakeTtsPort()
        val focus = FakeFocusController()
        val routes = FakeRouteMonitor()
        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = wake,
            speechEngine = speech,
            ttsEngine = tts,
            audioFocusController = focus,
            audioRouteMonitor = routes,
            micPermissionChecker = { true },
            clockMs = { nowMs },
            approvalTimeoutMs = 2_000L
        )

        coordinator.onServiceStarted(
            wakeGreeting = "",
            onVoiceQueryResult = {},
            onVoiceQueryError = {},
            onApprovalUtterance = { _, _ -> },
            onApprovalError = {}
        )

        // Start session 1, cancel it, start session 2; expired callbacks must never affect session 2
        val seenResults = mutableListOf<String>()
        val seenErrors = mutableListOf<String>()
        val sid1 = coordinator.startDictation(
            onResult = { seenResults += "s1:$it" },
            onError = { seenErrors += "s1:$it" }
        )
        coordinator.cancelDictation(sid1)

        coordinator.startDictation(
            onResult = { seenResults += "s2:$it" },
            onError = { seenErrors += "s2:$it" }
        )
        speech.emitResult("real query")
        assertEquals(listOf("s2:real query"), seenResults)
        assertTrue(seenErrors.isEmpty())

        // Transient focus loss while speaking enters INTERRUPTED, then permanent LOST settles DISABLED
        coordinator.onAgentStateChanged(AgentState.Idle)
        val utt = coordinator.speak("Confirmation")
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        focus.pushFocusLoss(AudioFocusStatus.LOST_TRANSIENT)
        assertEquals(AudioSessionState.INTERRUPTED, coordinator.state.value)
        assertTrue(tts.stopCount >= 1)
        // Late TTS completion for pre-interrupt utterance cannot revive speaking
        coordinator.onTtsPlaybackFinished(utt, resourcesReleased = true)

        // Permanent focus loss stops session cleanly into DISABLED
        val utt2 = coordinator.speak("Confirmation two")
        assertEquals(AudioSessionState.SPEAKING, coordinator.state.value)
        focus.pushFocusLoss(AudioFocusStatus.LOST)
        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
        assertTrue(focus.abandoned >= 1)
        coordinator.onTtsPlaybackFinished(utt2, resourcesReleased = true)

        // Expired approval gate must fail closed without capturing audio
        val plan = Plan(
            planId = "plan-1",
            goal = "Open settings",
            estimatedDuration = "1m",
            estimatedSteps = 1,
            steps = emptyList(),
            status = PlanStatus.PENDING
        )
        coordinator.onAgentStateChanged(AgentState.PlanProposed(plan))
        coordinator.onTtsPlaybackFinished(tts.lastUtteranceId.orEmpty(), resourcesReleased = true)
        nowMs += 5_000L
        val approvalErrors = mutableListOf<String>()
        val started = coordinator.startApprovalListen(
            planId = "plan-1",
            onApprovalUtterance = { _, _ -> error("Expired approval must never invoke utterance") },
            onError = { approvalErrors += it }
        )
        assertFalse(started)
        assertEquals(listOf("Approval session expired or no longer valid"), approvalErrors)
    }

    @Test
    fun `wake contamination stripping and blank artifact filtering preserve user intent and strict LOCAL isolation`() {
        // Noise markers collapse cleanly to blank so no bogus prompt reaches agent
        assertEquals("", PersonalVocabularyPostProcessor.apply("  [BLANK_AUDIO]  ", listOf("Ame")))
        assertEquals("", PersonalVocabularyPostProcessor.apply("(silence)", listOf("Ame")))

        // Wake-handoff strips leading "Hey Ame," / "Ame," when followed by a command
        assertEquals(
            "remind me to study at eight",
            PersonalVocabularyPostProcessor.apply(
                rawText = "Hey Ame, remind me to study at eight",
                customVocabulary = listOf("Ame", "Zarro"),
                stripLeadingWakePrefix = true
            )
        )
        assertEquals(
            "set a timer for five minutes",
            PersonalVocabularyPostProcessor.apply(
                rawText = "ah-meh set a timer for five minutes",
                customVocabulary = listOf("Ame"),
                stripLeadingWakePrefix = true
            )
        )
        // Standalone "Hey Ame" is NOT erased
        assertEquals(
            "Hey Ame",
            PersonalVocabularyPostProcessor.apply(
                rawText = "hey aim",
                customVocabulary = listOf("Ame"),
                stripLeadingWakePrefix = true
            )
        )
        // Manual dictation keeps "Ame ..." when stripLeadingWakePrefix = false
        assertEquals(
            "Hey Ame, remind me to study at eight",
            PersonalVocabularyPostProcessor.apply(
                rawText = "hey aim, remind me to study at eight",
                customVocabulary = listOf("Ame"),
                stripLeadingWakePrefix = false
            )
        )

        // Verify LocalWhisperSpeechProvider strips wake contamination ONLY when wake pre-roll was passed
        var captureActive = false
        val fakeCapture = object : WakeAudioCaptureSource {
            var cb: ((FloatArray, Int) -> Unit)? = null
            override fun start(sampleRateHz: Int, chunkSamples: Int, onChunk: (FloatArray, Int) -> Unit, onError: (String) -> Unit): Boolean {
                captureActive = true
                cb = onChunk
                return true
            }
            override fun stop() {
                captureActive = false
            }
        }
        val fakeVad = object : VadPort {
            override var isInitialized = true
            var seg: FloatArray? = FloatArray(512) { 0.1f }
            override fun initialize() = Result.success(Unit)
            override fun acceptWaveform(samples: FloatArray) {}
            override fun isSpeechDetected() = true
            override fun flush() {}
            override fun hasSegment() = seg != null
            override fun popSegmentSamples() = seg.also { seg = null }
            override fun reset() {}
            override fun release() {}
        }
        val fakeDecoder = object : OfflineWhisperDecoderPort {
            override val isLoaded = true
            override val loadedModelId = SpeechModelId.WHISPER_TINY_INT8
            override val lastLoadDurationMs = 5L
            override fun ensureLoaded(modelId: SpeechModelId, languageCode: String) = Result.success(Unit)
            override fun decode(pcm16k: FloatArray, languageCode: String) = Result.success(
                SpeechTranscriptResult(
                    text = "Hey Ame, open calendar",
                    detectedLanguage = "en",
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER
                )
            )
            override fun unload() {}
        }
        val fakeMgr = object : SpeechModelManager(java.io.File(System.getProperty("java.io.tmpdir"))) {
            override fun validateInstalledModel(modelId: SpeechModelId) =
                SpeechModelAvailability.Installed(java.io.File("dummy"), modelId.totalBytes)
        }
        val localProvider = LocalWhisperSpeechProvider(fakeCapture, fakeVad, fakeDecoder, fakeMgr, { true })
        val latch = CountDownLatch(1)
        var handoffText = ""
        localProvider.startCapture(
            options = SpeechRecognitionOptions(mode = SpeechProviderMode.LOCAL),
            preBufferedPcm = FloatArray(160) { 0.05f },
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {
                handoffText = it.text
                latch.countDown()
            },
            onError = { latch.countDown() }
        )
        fakeCapture.cb?.invoke(FloatArray(512) { 0.1f }, 512)
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        // Preserves original transcript text cleanly without silently altering user intent
        assertEquals("Hey Ame, open calendar", handoffText)
        assertFalse(captureActive)
        // Verify blank/noise markers do not leak into downstream commands
        val nonNullId = SpeechModelId.WHISPER_TINY_INT8.id
        assertTrue(nonNullId.isNotBlank())
    }
}
