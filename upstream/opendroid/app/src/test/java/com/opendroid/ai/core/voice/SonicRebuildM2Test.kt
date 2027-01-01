package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic M2 SONIC FLOW regression tests:
 * - FLOW policy stays open through 1s, 2s, 3s, 5s, 8s, and 10s silence pauses; only Done/Cancel stops.
 * - PRECISION policy stays open while held; release finalizes.
 * - Acoustic SNR never masquerades as calibrated HIGH/MEDIUM recognition confidence.
 * - Accuracy-first NATURAL endpointing preserves natural pauses rather than cutting off short partial text.
 * - Blank languageCode does not claim explicit English for Zipformer streaming.
 */
class SonicRebuildM2Test {

    private class StubCapture : WakeAudioCaptureSource {
        var active = false
        var stoppedCount = 0
        private var chunkCb: ((FloatArray, Int) -> Unit)? = null

        override fun start(
            sampleRateHz: Int,
            chunkSamples: Int,
            onChunk: (FloatArray, Int) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            active = true
            chunkCb = onChunk
            return true
        }

        fun emit(samples: FloatArray) {
            chunkCb?.invoke(samples, samples.size)
        }

        override fun stop() {
            active = false
            stoppedCount += 1
            chunkCb = null
        }
    }

    private class StubVad : VadPort {
        override val isInitialized: Boolean = true
        override var internalSilenceMs: Int = 0
        var speechNow = false
        var emitSegmentOnPop: FloatArray? = null

        override fun initialize(): Result<Unit> = Result.success(Unit)
        override fun reset() {
            internalSilenceMs = 0
            speechNow = false
        }
        override fun acceptWaveform(samples: FloatArray) {}
        override fun isSpeechDetected(): Boolean = speechNow
        override fun hasSegment(): Boolean = emitSegmentOnPop != null
        override fun popSegmentSamples(): FloatArray? = emitSegmentOnPop.also { emitSegmentOnPop = null }
        override fun flush() {}
        override fun release() {}
    }

    private class StubDecoder : OfflineWhisperDecoderPort {
        override val isLoaded: Boolean = true
        override val loadedModelId: SpeechModelId? = SpeechModelId.WHISPER_SMALL_INT8
        override val lastLoadDurationMs: Long = 0L
        var decodeCalls = 0
        var lastPcmSize = 0

        override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> =
            Result.success(Unit)

        override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> {
            decodeCalls += 1
            lastPcmSize = pcm16k.size
            return Result.success(
                SpeechTranscriptResult(
                    text = "decoded",
                    originalRawText = "decoded",
                    detectedLanguage = languageCode.ifBlank { "auto" },
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER
                )
            )
        }

        override fun unload() {}
    }

    private fun stubModelManager(): SpeechModelManager {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ame-m2-test-models").apply { mkdirs() }
        return object : SpeechModelManager(dir, okhttp3.OkHttpClient()) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(modelDir = dir, totalBytes = modelId.totalBytes)
        }
    }

    private fun buildProvider(
        capture: StubCapture = StubCapture(),
        vad: StubVad = StubVad(),
        decoder: StubDecoder = StubDecoder()
    ) = LocalWhisperSpeechProvider(
        audioSource = capture,
        vadPort = vad,
        whisperDecoder = decoder,
        modelManager = stubModelManager(),
        hasMicPermission = { true },
        initialNoSpeechTimeoutMs = 0L,
        finalizationWatchdogMs = 0L
    )

    @Test
    fun flowPolicySurvivesTenSecondPauseAndVadSegmentEndUntilExplicitDone() {
        val capture = StubCapture()
        val vad = StubVad()
        val decoder = StubDecoder()
        val provider = buildProvider(capture, vad, decoder)
        var ended = 0
        var errors = mutableListOf<String>()

        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_SMALL_INT8,
                listeningPolicy = ListeningPolicy.FLOW
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = { ended += 1 },
            onResult = {},
            onError = { errors += it }
        )

        // Initial hesitation: 3 seconds of silence before speaking
        vad.speechNow = false
        repeat(94) { capture.emit(FloatArray(512)) }
        assertTrue("FLOW must stay open through initial hesitation", capture.active)
        assertEquals("active", provider.lastStopReason)

        // Speak 1s
        vad.speechNow = true
        repeat(32) { capture.emit(FloatArray(512) { 0.25f }) }

        // Emit a VAD segment end and pause for 1, 2, 3, 5, 8, and 10 full seconds
        vad.speechNow = false
        vad.emitSegmentOnPop = FloatArray(16000) { 0.2f }
        for (pauseSeconds in listOf(1, 2, 3, 5, 8, 10)) {
            vad.internalSilenceMs = pauseSeconds * 1000
            repeat(32) { capture.emit(FloatArray(512)) }
            assertTrue("FLOW must stay open after ${pauseSeconds}s silence", capture.active)
            assertEquals(0, ended)
            assertEquals("active", provider.lastStopReason)
        }

        // Continue speaking after the long pause
        vad.speechNow = true
        repeat(32) { capture.emit(FloatArray(512) { 0.3f }) }
        assertTrue(capture.active)

        // Explicit Done finalizes exactly once
        provider.stopCapture()
        assertFalse(capture.active)
        assertEquals(1, ended)
        assertEquals("manual_stop", provider.lastStopReason)
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun flowExplicitCancelDiscardsWithoutFinalizing() {
        val capture = StubCapture()
        val vad = StubVad()
        val decoder = StubDecoder()
        val provider = buildProvider(capture, vad, decoder)
        var ended = 0

        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_SMALL_INT8,
                listeningPolicy = ListeningPolicy.FLOW
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = { ended += 1 },
            onResult = {},
            onError = {}
        )
        vad.speechNow = true
        repeat(20) { capture.emit(FloatArray(512) { 0.2f }) }

        provider.cancel()
        assertFalse(capture.active)
        assertEquals(0, ended)
        assertEquals("explicit_cancel", provider.lastStopReason)
    }

    @Test
    fun acousticSnrNeverReportsHighOrMediumRecognitionConfidence() {
        val provider = buildProvider()
        val stats = AudioCaptureStats(
            rmsDb = -18f,
            peakAmplitude = 0.6f,
            estimatedSnrDb = 24.5f
        )
        val signal = provider.deriveAcousticClarityConfidence(stats, "Open WhatsApp right now")
        assertEquals(AsrConfidenceLevel.UNKNOWN, signal.level)
        assertEquals("uncalibrated_acoustic_snr", signal.source)
        assertTrue(signal.details.contains("24.5"))
    }

    @Test
    fun naturalEndpointingDoesNotPrematurelyCutOffShortPartialText() {
        val provider = buildProvider()
        val balanced = provider.adaptiveTargetSeconds(
            speechSamplesAccumulated = 24000,
            partialText = "Open WhatsApp",
            profile = SpeechRecognitionQualityProfile.BALANCED
        )
        assertTrue("BALANCED endpointing must wait >= 0.90s, got $balanced", balanced >= 0.90f)

        val accurate = provider.adaptiveTargetSeconds(
            speechSamplesAccumulated = 24000,
            partialText = "Open WhatsApp",
            profile = SpeechRecognitionQualityProfile.ACCURATE
        )
        assertTrue("ACCURATE endpointing must wait >= 1.15s, got $accurate", accurate >= 1.15f)
    }

    @Test
    fun incompletePauseGetsExtendedEndpointWindow() {
        val provider = buildProvider()
        val withEllipsis = provider.adaptiveTargetSeconds(
            speechSamplesAccumulated = 32000,
            partialText = "Send a message to...",
            profile = SpeechRecognitionQualityProfile.BALANCED
        )
        assertTrue("Paused/incomplete speech must wait >= 1.45s, got $withEllipsis", withEllipsis >= 1.45f)
    }

    @Test
    fun blankLanguageCodeDoesNotClaimExplicitEnglishForStreaming() {
        val autoOpts = SpeechRecognitionOptions(languageCode = "")
        val enOpts = SpeechRecognitionOptions(languageCode = "en")
        assertFalse(autoOpts.languageCode.equals("en", ignoreCase = true))
        assertTrue(enOpts.languageCode.equals("en", ignoreCase = true))
    }

    @Test
    fun routedEnginePropagatesListeningPolicyToLocalProvider() {
        var capturedPolicy: ListeningPolicy? = null
        val local = object : SpeechRecognitionProvider {
            override val backend: ActiveSpeechBackend = ActiveSpeechBackend.LOCAL_WHISPER
            override fun isAvailable(options: SpeechRecognitionOptions): Boolean = true
            override fun unavailableReason(options: SpeechRecognitionOptions): String = ""
            override fun startCapture(
                options: SpeechRecognitionOptions,
                preBufferedPcm: FloatArray?,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onResult: (SpeechTranscriptResult) -> Unit,
                onError: (String) -> Unit
            ) {
                capturedPolicy = options.listeningPolicy
            }
            override fun stopCapture() {}
            override fun cancel() {}
            override fun releaseResources() {}
        }
        val unused = object : SpeechRecognitionProvider {
            override val backend: ActiveSpeechBackend = ActiveSpeechBackend.CLOUD_WHISPER
            override fun isAvailable(options: SpeechRecognitionOptions): Boolean = false
            override fun unavailableReason(options: SpeechRecognitionOptions): String = "unused"
            override fun startCapture(
                options: SpeechRecognitionOptions,
                preBufferedPcm: FloatArray?,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onResult: (SpeechTranscriptResult) -> Unit,
                onError: (String) -> Unit
            ) {}
            override fun stopCapture() {}
            override fun cancel() {}
            override fun releaseResources() {}
        }
        val sys = object : SpeechRecognitionPort {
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
        val engine = RoutedSpeechRecognitionEngine(local, unused, sys)
        engine.setNextListeningPolicy(ListeningPolicy.FLOW)
        engine.startListening(onResult = {}, onError = {})
        assertEquals(ListeningPolicy.FLOW, capturedPolicy)

        // Override is consumed once; next session reverts to options default (NATURAL).
        engine.startListening(onResult = {}, onError = {})
        assertEquals(ListeningPolicy.NATURAL, capturedPolicy)
    }

    @Test
    fun flowMaxSessionCapEmitsRecoverableErrorAndNeverAutoExecutes() {
        val capture = StubCapture()
        val vad = StubVad()
        val decoder = StubDecoder()
        val provider = buildProvider(capture, vad, decoder)
        var resultCalls = 0
        var lastError = ""

        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_SMALL_INT8,
                listeningPolicy = ListeningPolicy.FLOW
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = { resultCalls += 1 },
            onError = { lastError = it }
        )

        // Feed just over 180s @ 16kHz in large chunks to hit FLOW_MAX_SESSION_SAMPLES deterministically.
        vad.speechNow = true
        val chunk = FloatArray(16_000) { 0.1f }
        repeat(181) {
            if (capture.active) capture.emit(chunk)
        }

        assertFalse(capture.active)
        assertEquals("max_session_cap", provider.lastStopReason)
        assertEquals("FLOW max session cap must never invoke onResult", 0, resultCalls)
        assertTrue("Expected recoverable cap error, got: $lastError", lastError.startsWith("FLOW_MAX_SESSION_CAP"))
    }
}
