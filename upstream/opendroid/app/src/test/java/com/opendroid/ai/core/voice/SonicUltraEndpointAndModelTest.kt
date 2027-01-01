package com.opendroid.ai.core.voice

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SonicUltraEndpointAndModelTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("ame-sonic-ultra-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private class FakeCaptureSource : WakeAudioCaptureSource {
        var active = false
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

        fun push(samples: FloatArray) = chunkCb?.invoke(samples, samples.size)

        override fun stop() {
            active = false
        }
    }

    private class FakeVadPort(private val silenceMs: Int = 260) : VadPort {
        override var isInitialized = true
        override val internalSilenceMs: Int get() = silenceMs
        var speechDetected = false

        override fun initialize(): Result<Unit> = Result.success(Unit).also { isInitialized = true }
        override fun acceptWaveform(samples: FloatArray) {}
        override fun isSpeechDetected(): Boolean = speechDetected
        override fun flush() {}
        override fun hasSegment(): Boolean = false
        override fun popSegmentSamples(): FloatArray? = null
        override fun reset() { speechDetected = false }
        override fun release() { isInitialized = false }
    }

    private class StubDecoder(
        override val activeBackendDetail: String,
        private val decodeDelayMs: Long = 0L,
        private val textToReturn: String = "open WhatsApp"
    ) : OfflineWhisperDecoderPort {
        override var isLoaded = false
        override var loadedModelId: SpeechModelId? = null
        override var lastLoadDurationMs = 10L
        var abortedCount = AtomicInteger(0)
        var unloadCount = 0

        override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> {
            isLoaded = true
            loadedModelId = modelId
            return Result.success(Unit)
        }

        override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> {
            if (decodeDelayMs > 0L) {
                try {
                    Thread.sleep(decodeDelayMs)
                } catch (_: InterruptedException) {
                    return Result.failure(IllegalStateException("Interrupted"))
                }
            }
            if (abortedCount.get() > 0) {
                return Result.failure(IllegalStateException("Aborted"))
            }
            return Result.success(
                SpeechTranscriptResult(
                    text = textToReturn,
                    detectedLanguage = languageCode.ifBlank { "en" },
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                    inferenceMs = 25L,
                    audioDurationMs = (pcm16k.size * 1000L) / 16000L
                )
            )
        }

        override fun abortDecode() {
            abortedCount.incrementAndGet()
        }

        override fun unload() {
            isLoaded = false
            loadedModelId = null
            unloadCount += 1
        }
    }

    @Test
    fun `whisper turbo q5 metadata and ggml decoder routing are pinned and mutually exclusive`() {
        val turbo = SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5
        assertEquals(SpeechModelArchitecture.WHISPER_GGML, turbo.architecture)
        assertEquals("ggml-large-v3-turbo-q5_0.bin", turbo.encoderFileName)
        assertEquals(574_041_195L, turbo.totalBytes)
        assertEquals(
            "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
            turbo.files.single().expectedSha256
        )

        val sherpaStub = StubDecoder("Sherpa-ONNX (INT8 CPU)")
        val cppStub = StubDecoder("whisper.cpp (CPU NEON)")
        val routed = RoutedOfflineWhisperDecoder(sherpaStub, cppStub)

        assertTrue(routed.ensureLoaded(SpeechModelId.WHISPER_BASE_INT8, "en").isSuccess)
        assertTrue(sherpaStub.isLoaded)
        assertFalse(cppStub.isLoaded)
        assertEquals("Sherpa-ONNX (INT8 CPU)", routed.activeBackendDetail)

        assertTrue(routed.ensureLoaded(SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5, "").isSuccess)
        assertFalse(sherpaStub.isLoaded)
        assertEquals(1, sherpaStub.unloadCount)
        assertTrue(cppStub.isLoaded)
        assertEquals("whisper.cpp (CPU NEON)", routed.activeBackendDetail)
    }

    @Test
    fun `acoustic silence ceiling terminates listening even if silero vad sticks active`() {
        val installedMgr = object : SpeechModelManager(tempDir, OkHttpClient()) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(tempDir, modelId.totalBytes)
        }
        val capture = FakeCaptureSource()
        val vad = FakeVadPort()
        val decoder = StubDecoder("whisper.cpp (CPU NEON)", textToReturn = "open WhatsApp")
        val provider = LocalWhisperSpeechProvider(
            audioSource = capture,
            vadPort = vad,
            whisperDecoder = decoder,
            modelManager = installedMgr,
            hasMicPermission = { true },
            initialNoSpeechTimeoutMs = 0L,
            finalizationWatchdogMs = 3_000L
        )

        val endCount = AtomicInteger(0)
        val latch = CountDownLatch(1)
        var finalResult: SpeechTranscriptResult? = null
        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_LARGE_V3_TURBO_Q5
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = { endCount.incrementAndGet() },
            onResult = {
                finalResult = it
                latch.countDown()
            },
            onError = { latch.countDown() }
        )

        // Feed 1.2s of active speech followed by quiet room audio while faulty VAD remains true!
        vad.speechDetected = true
        repeat(38) {
            capture.push(FloatArray(512) { 0.12f })
        }
        // Keep vad.speechDetected = true (buggy VAD scenario), feed ~1.34s near-zero room signal
        // (above the M2 BALANCED acoustic silence ceiling of 0.95s + 0.35s = 1.30s).
        repeat(42) {
            capture.push(FloatArray(512) { 0.001f })
        }

        assertTrue("Expected acoustic ceiling endpoint to finish", latch.await(4, TimeUnit.SECONDS))
        assertEquals(1, endCount.get())
        assertFalse(capture.active)
        assertNotNull(finalResult)
        assertEquals("acoustic_silence_ceiling", finalResult?.inputDiagnostics?.endpointReason)
        assertEquals("whisper.cpp (CPU NEON)", finalResult?.inputDiagnostics?.backendDetail)
    }

    @Test
    fun `no speech watchdog fires timeout cleanly and releases mic when silent`() {
        val installedMgr = object : SpeechModelManager(tempDir, OkHttpClient()) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(tempDir, modelId.totalBytes)
        }
        val capture = FakeCaptureSource()
        val vad = FakeVadPort()
        val decoder = StubDecoder("whisper.cpp (CPU NEON)")
        val provider = LocalWhisperSpeechProvider(
            audioSource = capture,
            vadPort = vad,
            whisperDecoder = decoder,
            modelManager = installedMgr,
            hasMicPermission = { true },
            initialNoSpeechTimeoutMs = 150L,
            finalizationWatchdogMs = 2_000L
        )

        val latch = CountDownLatch(1)
        var errMsg = ""
        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_BASE_INT8
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = { latch.countDown() },
            onError = {
                errMsg = it
                latch.countDown()
            }
        )
        assertTrue(capture.active)
        assertTrue(latch.await(2, TimeUnit.SECONDS))
        assertEquals("Speech input timeout", errMsg)
        assertFalse(capture.active)
    }

    @Test
    fun `bounded finalization watchdog aborts hung decode and reports error once`() {
        val installedMgr = object : SpeechModelManager(tempDir, OkHttpClient()) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(tempDir, modelId.totalBytes)
        }
        val capture = FakeCaptureSource()
        val vad = FakeVadPort()
        val decoder = StubDecoder("whisper.cpp (CPU NEON)", decodeDelayMs = 2_000L)
        val provider = LocalWhisperSpeechProvider(
            audioSource = capture,
            vadPort = vad,
            whisperDecoder = decoder,
            modelManager = installedMgr,
            hasMicPermission = { true },
            initialNoSpeechTimeoutMs = 0L,
            finalizationWatchdogMs = 180L
        )

        val latch = CountDownLatch(1)
        var errMsg = ""
        val resultCount = AtomicInteger(0)
        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = SpeechModelId.WHISPER_BASE_INT8
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {
                resultCount.incrementAndGet()
                latch.countDown()
            },
            onError = {
                errMsg = it
                latch.countDown()
            }
        )
        vad.speechDetected = true
        capture.push(FloatArray(3200) { 0.2f })
        provider.stopCapture()

        assertTrue(latch.await(3, TimeUnit.SECONDS))
        assertEquals(0, resultCount.get())
        assertEquals("Speech finalization timeout", errMsg)
        assertTrue(decoder.abortedCount.get() >= 1)
    }

    @Test
    fun `flow lingua handles tamil script and tanglish whatsApp commands and negations`() {
        val tamilScript = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Hey Ameila, வாட்ஸ்அப் ஓபன் பண்ணு",
            installedAppNames = listOf("WhatsApp", "Chrome"),
            wakeTriggered = true
        )
        assertEquals(FlowIntentKind.OPEN_APP, tamilScript.structuredIntent.kind)
        assertEquals("WhatsApp", tamilScript.structuredIntent.targetAppName)

        val negated = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Hey Ameila, don't open WhatsApp.",
            installedAppNames = listOf("WhatsApp", "Chrome"),
            wakeTriggered = true
        )
        assertEquals(FlowIntentKind.NEGATED_ABORT, negated.structuredIntent.kind)

        val corrected = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Hey Ameila, open Chrome... actually WhatsApp.",
            installedAppNames = listOf("WhatsApp", "Chrome"),
            wakeTriggered = true
        )
        assertEquals(FlowIntentKind.OPEN_APP, corrected.structuredIntent.kind)
        assertEquals("WhatsApp", corrected.structuredIntent.targetAppName)
    }
}
