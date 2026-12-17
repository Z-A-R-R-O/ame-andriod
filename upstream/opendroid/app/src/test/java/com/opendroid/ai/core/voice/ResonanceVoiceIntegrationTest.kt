package com.opendroid.ai.core.voice

import com.opendroid.ai.core.cognition.NexusVoiceCommandRouter
import com.opendroid.ai.core.cognition.VoiceControlIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResonanceVoiceIntegrationTest {

    private class FakeWakeEngine : WakeWordEnginePort {
        override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {}
        override fun stopListening() {}
        override fun destroy() {}
    }

    private class FakeSpeechEngine : SpeechRecognitionPort {
        override fun startListening(
            onResult: (String) -> Unit,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onError: (String) -> Unit
        ) {}

        override fun stopListening() {}
        override fun cancel() {}
        override fun destroy() {}
    }

    private class FakeAudioFocusController(var grantFocus: Boolean = true) : AudioFocusController {
        var abandonCount = 0
        override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean = grantFocus
        override fun abandonFocus() {
            abandonCount += 1
        }
    }

    private class FakeRouteMonitor : AudioRouteMonitor {
        var started = false
        override fun start(onRouteChanged: (route: AudioRoute, disruptiveDisconnect: Boolean) -> Unit) {
            started = true
        }
        override fun stop() {
            started = false
        }
    }

    private class FakeMicPermissionChecker(var granted: Boolean = false) : MicPermissionChecker {
        override fun hasRecordAudioPermission(): Boolean = granted
    }

    private class FakeTtsPort : TextToSpeechPort {
        override var onCompletionListener: ((String) -> Unit)? = null
        private var startedListener: ((utteranceId: String, backendLabel: String) -> Unit)? = null
        private var failureListener: ((utteranceId: String, reason: String) -> Unit)? = null

        val spoken = mutableListOf<Pair<String, String>>()
        val streamedClauses = mutableListOf<Pair<String, String>>()
        var stopCount = 0

        override fun setPlaybackStartedListener(listener: ((utteranceId: String, backendLabel: String) -> Unit)?) {
            startedListener = listener
        }

        override fun setFailureListener(listener: ((utteranceId: String, reason: String) -> Unit)?) {
            failureListener = listener
        }

        override fun speak(text: String, utteranceId: String): String {
            spoken += text to utteranceId
            return utteranceId
        }

        override fun beginSpeechStream(utteranceId: String): Boolean = true

        override fun enqueueSpeechClause(utteranceId: String, clauseText: String) {
            streamedClauses += utteranceId to clauseText
        }

        override fun finishSpeechStream(utteranceId: String) {}

        override fun stop() {
            stopCount += 1
        }

        override fun destroy() {}

        fun triggerPlaybackStarted(utteranceId: String, backend: String) {
            startedListener?.invoke(utteranceId, backend)
        }

        fun triggerFailure(utteranceId: String, reason: String) {
            failureListener?.invoke(utteranceId, reason)
        }

        fun triggerComplete(utteranceId: String) {
            onCompletionListener?.invoke(utteranceId)
        }
    }

    private fun buildCoordinator(
        tts: FakeTtsPort = FakeTtsPort(),
        focus: FakeAudioFocusController = FakeAudioFocusController(),
        micGranted: Boolean = false
    ): AudioSessionCoordinator = AudioSessionCoordinator(
        wakeWordEngine = FakeWakeEngine(),
        speechEngine = FakeSpeechEngine(),
        ttsEngine = tts,
        audioFocusController = focus,
        audioRouteMonitor = FakeRouteMonitor(),
        micPermissionChecker = FakeMicPermissionChecker(micGranted)
    )

    @Test
    fun `voice command router handles required natural owner commands`() {
        assertEquals(VoiceControlIntent.ENABLE_SPEAK, NexusVoiceCommandRouter.parseCommand("Can you speak?").intent)
        assertEquals(VoiceControlIntent.READ_LAST_MESSAGE, NexusVoiceCommandRouter.parseCommand("Say that aloud.").intent)
        assertEquals(VoiceControlIntent.READ_LAST_MESSAGE, NexusVoiceCommandRouter.parseCommand("Read your last message.").intent)
        assertEquals(VoiceControlIntent.ENABLE_SPEAK, NexusVoiceCommandRouter.parseCommand("Talk to me.").intent)
        assertEquals(VoiceControlIntent.STOP_SPEAKING, NexusVoiceCommandRouter.parseCommand("Stop speaking.").intent)
        assertEquals(VoiceControlIntent.MUTE, NexusVoiceCommandRouter.parseCommand("Mute voice").intent)
        assertEquals(VoiceControlIntent.UNMUTE, NexusVoiceCommandRouter.parseCommand("Unmute voice").intent)
        assertEquals(VoiceControlIntent.SET_TEXT_ONLY, NexusVoiceCommandRouter.parseCommand("Text only mode").intent)
        assertEquals(VoiceControlIntent.NONE, NexusVoiceCommandRouter.parseCommand("Explain quantum entanglement").intent)
    }

    @Test
    fun `response modality policy governs automatic spoken replies accurately`() {
        assertTrue(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.ALWAYS_SPEAK,
                muted = false,
                inputWasVoice = false,
                explicitSpeechRequested = false
            )
        )
        assertFalse(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.ALWAYS_SPEAK,
                muted = true,
                inputWasVoice = true,
                explicitSpeechRequested = true
            )
        )
        assertTrue(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.ADAPTIVE,
                muted = false,
                inputWasVoice = true,
                explicitSpeechRequested = false
            )
        )
        assertFalse(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.ADAPTIVE,
                muted = false,
                inputWasVoice = false,
                explicitSpeechRequested = false
            )
        )
        assertFalse(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.TEXT_ONLY,
                muted = false,
                inputWasVoice = true,
                explicitSpeechRequested = false
            )
        )
        assertTrue(
            NexusVoiceCommandRouter.shouldSpeakAutoResponse(
                policy = ResponseModalityPolicy.TEXT_ONLY,
                muted = false,
                inputWasVoice = false,
                explicitSpeechRequested = true
            )
        )
    }

    @Test
    fun `speakMessage works without mic permission and tracks message playback lifecycle`() {
        val tts = FakeTtsPort()
        val coordinator = buildCoordinator(tts = tts, micGranted = false)

        val uttId = coordinator.speakMessage(messageId = "msg-42", text = "Hey Zarro, I'm here!")
        assertTrue(uttId.isNotBlank())
        assertEquals(VoicePlaybackStage.PREPARING, coordinator.playbackStatus.value.stage)
        assertEquals("msg-42", coordinator.playbackStatus.value.activeMessageId)

        tts.triggerPlaybackStarted(uttId, "ANGELIC (OmniVoice)")
        assertEquals(VoicePlaybackStage.SPEAKING, coordinator.playbackStatus.value.stage)
        assertEquals("ANGELIC (OmniVoice)", coordinator.playbackStatus.value.backendLabel)

        tts.triggerComplete(uttId)
        assertEquals(VoicePlaybackStage.IDLE, coordinator.playbackStatus.value.stage)
        assertNull(coordinator.playbackStatus.value.activeMessageId)
        assertEquals("msg-42", coordinator.playbackStatus.value.lastSpokenMessageId)
    }

    @Test
    fun `focus denial surfaces clear playback error status`() {
        val tts = FakeTtsPort()
        val focus = FakeAudioFocusController(grantFocus = false)
        val coordinator = buildCoordinator(tts = tts, focus = focus)

        val uttId = coordinator.speakMessage(messageId = "msg-err", text = "Testing")
        assertEquals("", uttId)
        assertEquals(VoicePlaybackStage.FAILED, coordinator.playbackStatus.value.stage)
        assertNotNull(coordinator.playbackStatus.value.failureReason)
        assertTrue(coordinator.playbackStatus.value.failureReason!!.contains("focus", ignoreCase = true))
    }

    @Test
    fun `replayMessage stops prior turn and replays target message cleanly`() {
        val tts = FakeTtsPort()
        val coordinator = buildCoordinator(tts = tts)

        val firstUtt = coordinator.speakMessage(messageId = "m1", text = "First")
        tts.triggerPlaybackStarted(firstUtt, "Kokoro White")
        val replayUtt = coordinator.replayMessage(messageId = "m1", text = "First")

        assertTrue(replayUtt.isNotBlank())
        assertTrue(tts.stopCount >= 1)
        assertEquals("m1", coordinator.playbackStatus.value.activeMessageId)

        coordinator.stopSpeaking()
        assertEquals(VoicePlaybackStage.IDLE, coordinator.playbackStatus.value.stage)
        assertNull(coordinator.playbackStatus.value.activeMessageId)
    }
}
