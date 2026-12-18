package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class LocalWakeWordDetectorTest {

    private class FakeAudioCaptureSource : WakeAudioCaptureSource {
        var started = false
        var startCount = 0
        var stopCount = 0
        private var chunkCb: ((FloatArray, Int) -> Unit)? = null
        private var errorCb: ((String) -> Unit)? = null

        override fun start(
            sampleRateHz: Int,
            chunkSamples: Int,
            onChunk: (FloatArray, Int) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            started = true
            startCount += 1
            chunkCb = onChunk
            errorCb = onError
            return true
        }

        fun pushChunk(samples: FloatArray) {
            chunkCb?.invoke(samples, samples.size)
        }

        fun pushError(message: String) {
            errorCb?.invoke(message)
        }

        override fun stop() {
            started = false
            stopCount += 1
        }
    }

    private class FakeKeywordSpotterEngine : KeywordSpotterEngine {
        override var isInitialized: Boolean = false
        override var initDurationMs: Long = 12L
        var failInitWith: Throwable? = null
        var throwOnChunkWith: Throwable? = null
        var nextMatchPhrase: String? = null
        var resetCount = 0
        var releaseCount = 0
        val chunksProcessed = mutableListOf<Int>()

        override fun initialize(config: WakeEngineConfig): Result<Unit> {
            failInitWith?.let { return Result.failure(it) }
            isInitialized = true
            return Result.success(Unit)
        }

        override fun acceptAudioChunk(samples: FloatArray, sampleCount: Int, sampleRateHz: Int): String? {
            throwOnChunkWith?.let { throw it }
            chunksProcessed += sampleCount
            val match = nextMatchPhrase
            nextMatchPhrase = null
            return match
        }

        override fun resetStream() {
            resetCount += 1
        }

        override fun release() {
            isInitialized = false
            releaseCount += 1
        }
    }

    @Test
    fun `detects wake keyword offline and rejects non-keyword chunks`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        var nowMs = 10_000L
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true },
            clockMs = { nowMs }
        )

        var detected = 0
        val failures = mutableListOf<String>()
        detector.startListening(onWakeDetected = { detected += 1 }, onFailure = { failures += it })

        assertTrue(audio.started)
        assertTrue(detector.diagnostics.value.modelReady)

        // Non-keyword speech/noise chunk produces no wake trigger
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES) { 0.01f })
        assertEquals(0, detected)
        assertTrue(audio.started)

        // Valid wake phrase triggers once and releases capture
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(WakeModelSpec.CHUNK_SAMPLES) { 0.25f })
        assertEquals(1, detected)
        assertFalse(audio.started)
        assertEquals(1L, detector.diagnostics.value.detectionsCount)
        assertEquals("@Hey_Ame", detector.diagnostics.value.lastDetectedPhrase)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `duplicate detections inside cooldown window are suppressed without firing twice`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        var nowMs = 1_000L
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true },
            clockMs = { nowMs },
            initialConfig = WakeEngineConfig(cooldownMs = 2_000L)
        )

        var detected = 0
        detector.startListening(onWakeDetected = { detected += 1 })
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(1600))
        assertEquals(1, detected)

        // Immediately re-arm within cooldown (500ms elapsed < 2000ms cooldown)
        nowMs = 1_500L
        detector.startListening(onWakeDetected = { detected += 1 })
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(1600))

        assertEquals(1, detected)
        assertEquals(1L, detector.diagnostics.value.suppressedDuplicateCount)
        assertTrue(audio.started)

        // Once cooldown elapses, the next valid detection fires normally
        nowMs = 3_500L
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(1600))
        assertEquals(2, detected)
        assertFalse(audio.started)
    }

    @Test
    fun `cancellation invalidates stale audio chunks and stops capture`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true }
        )

        var detected = 0
        detector.startListening(onWakeDetected = { detected += 1 })
        assertTrue(audio.started)

        detector.stopListening()
        assertFalse(audio.started)

        // Stale chunk delivered asynchronously after cancellation must be dropped
        kws.nextMatchPhrase = "@Hey_Ame"
        audio.pushChunk(FloatArray(1600))
        assertEquals(0, detected)
    }

    @Test
    fun `permission missing or revoked fails closed immediately`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        var granted = false
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { granted }
        )

        val failures = mutableListOf<String>()
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertFalse(audio.started)
        assertEquals(listOf("Microphone permission required"), failures)

        // Revoke mid-listening
        granted = true
        detector.startListening(onWakeDetected = {}, onFailure = { failures += it })
        assertTrue(audio.started)

        granted = false
        audio.pushChunk(FloatArray(1600))
        assertFalse(audio.started)
        assertEquals("Microphone permission revoked", failures.last())
    }

    @Test
    fun `provider initialization and inference failures fail closed cleanly`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        kws.failInitWith = IllegalStateException("Checksum mismatch")
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true }
        )

        val errors = mutableListOf<String>()
        detector.startListening(onWakeDetected = {}, onFailure = { errors += it })
        assertFalse(audio.started)
        assertEquals(listOf("Checksum mismatch"), errors)
        assertFalse(detector.diagnostics.value.modelReady)

        // Inference exception mid-stream releases capture and surfaces failure
        kws.failInitWith = null
        detector.startListening(onWakeDetected = {}, onFailure = { errors += it })
        assertTrue(audio.started)
        kws.throwOnChunkWith = IllegalStateException("ONNX decode failure")
        audio.pushChunk(FloatArray(1600))
        assertFalse(audio.started)
        assertTrue(errors.last().contains("ONNX decode failure"))
    }

    @Test
    fun `releaseResources frees native engine cleanly when disabled`() {
        val audio = FakeAudioCaptureSource()
        val kws = FakeKeywordSpotterEngine()
        val detector = LocalWakeWordDetector(
            audioSource = audio,
            kwsEngine = kws,
            hasMicPermission = { true }
        )
        detector.startListening(onWakeDetected = {})
        assertTrue(kws.isInitialized)

        detector.releaseResources()
        assertFalse(audio.started)
        assertFalse(kws.isInitialized)
        assertEquals(1, kws.releaseCount)
    }

    @Test
    fun `bounded pcm ring buffer never exceeds capacity and zeroes storage on clear`() {
        val ring = BoundedPcmRingBuffer(capacitySamples = 4000)
        repeat(5) {
            ring.write(FloatArray(1600) { 0.5f })
        }
        assertEquals(4000, ring.size())

        ring.clear()
        assertEquals(0, ring.size())
    }

    @Test
    fun `model integrity validator catches missing and corrupted files`() {
        val missing = WakeModelIntegrityValidator.validate { _ ->
            throw java.io.FileNotFoundException("missing")
        }
        assertTrue(missing is ModelIntegrityResult.Invalid)
        assertTrue((missing as ModelIntegrityResult.Invalid).reason.contains("Missing"))

        val wrongSize = WakeModelIntegrityValidator.validate { name ->
            ByteArrayInputStream("corrupt".toByteArray())
        }
        assertTrue(wrongSize is ModelIntegrityResult.Invalid)
        assertTrue((wrongSize as ModelIntegrityResult.Invalid).reason.contains("Corrupted"))

        // Matching byte sizes with wrong digest must fail checksum verification
        val wrongHash = WakeModelIntegrityValidator.validate { name ->
            val expected = WakeModelSpec.REQUIRED_MODEL_FILES.first { it.fileName == name }
            ByteArrayInputStream(ByteArray(expected.expectedBytes.toInt()) { 7 })
        }
        assertTrue(wrongHash is ModelIntegrityResult.Invalid)
        assertTrue((wrongHash as ModelIntegrityResult.Invalid).reason.contains("Checksum mismatch"))
    }

    @Test
    fun `wake keyword catalog validates phonemes separately for Hey Ame, Hey Ameila, and standalone names`() {
        val validTokens = setOf("HH", "EY1", "AA1", "AA0", "AE1", "AH1", "M", "EH0", "EH1", "EH2", "AH0", "EY0", "IY0", "IY1", "L")

        val heyOnly = WakeKeywordCatalog.buildKeywordLines(
            WakeEngineConfig(phraseMode = WakePhraseMode.HEY_AME, pronunciation = WakePronunciation.AH_MEH)
        )
        assertTrue(heyOnly.all { it.endsWith("@Hey_Ame") || it.endsWith("@Hey_Ameila") || it.endsWith("@Hey_Amy") })
        assertTrue(heyOnly.any { it.endsWith("@Hey_Ameila") })
        assertTrue(heyOnly.any { it.endsWith("@Hey_Amy") })
        assertTrue(WakeKeywordCatalog.validateKeywordTokens(heyOnly, validTokens).isEmpty())

        val ameOnly = WakeKeywordCatalog.buildKeywordLines(
            WakeEngineConfig(phraseMode = WakePhraseMode.AME_ONLY, pronunciation = WakePronunciation.AH_MEH)
        )
        assertTrue(ameOnly.all { it.endsWith("@Ame") || it.endsWith("@Ameila") || it.endsWith("@Amy") })
        assertTrue(ameOnly.any { it.endsWith("@Ameila") })
        assertTrue(ameOnly.any { it.endsWith("@Amy") })
        assertTrue(WakeKeywordCatalog.validateKeywordTokens(ameOnly, validTokens).isEmpty())

        val invalid = WakeKeywordCatalog.validateKeywordTokens(
            listOf("INVALID_PHONE M EH0 @Ame"),
            validTokens
        )
        assertEquals(listOf("INVALID_PHONE"), invalid)
    }

    @Test
    fun `direct wake handoff skips unnecessary greeting when default greeting is empty`() {
        val fWake = object : WakeWordEnginePort {
            var cb: (() -> Unit)? = null
            override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
                cb = onWakeDetected
            }
            override fun stopListening() {
                cb = null
            }
            override fun destroy() {
                cb = null
            }
        }
        val speechStarted = mutableListOf<String>()
        val fSpeech = object : SpeechRecognitionPort {
            override fun startListening(
                onResult: (String) -> Unit,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onError: (String) -> Unit
            ) {
                speechStarted += "started"
            }
            override fun stopListening() {}
            override fun cancel() {}
            override fun destroy() {}
        }
        var ttsCalled = false
        val fTts = object : TextToSpeechPort {
            override var onCompletionListener: ((String) -> Unit)? = null
            override fun speak(text: String, utteranceId: String): String {
                ttsCalled = true
                return utteranceId
            }
            override fun stop() {}
            override fun destroy() {}
        }
        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = fWake,
            speechEngine = fSpeech,
            ttsEngine = fTts,
            audioFocusController = object : AudioFocusController {
                override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit) = true
                override fun abandonFocus() {}
            },
            audioRouteMonitor = object : AudioRouteMonitor {
                override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
                override fun stop() {}
            },
            micPermissionChecker = MicPermissionChecker { true }
        )

        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)

        // Default greeting is empty -> wake directly opens LISTENING without speaking
        fWake.cb?.invoke()
        assertFalse(ttsCalled)
        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)
        assertEquals(listOf("started"), speechStarted)

        // Screen lock pauses standby cleanly and unlock restores it
        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
        coordinator.setScreenLocked(true)
        assertEquals(AudioSessionState.DISABLED, coordinator.state.value)
        assertNull(fWake.cb)
        coordinator.setScreenLocked(false)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)
    }
}
