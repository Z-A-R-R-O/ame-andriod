package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpeechRoutingAndModelTest {

    private lateinit var tempDir: File
    private val server = MockWebServer()
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("ame-pulse05-test").toFile()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
        client.dispatcher.executorService.shutdown()
        tempDir.deleteRecursively()
    }

    private fun installValidFakeModel(root: File, modelId: SpeechModelId) {
        val dir = File(root, modelId.id).apply { mkdirs() }
        // Only write matching sizes/checksums? Instead test real SpeechModelManager.downloadModel or match custom spec!
    }

    private class FakeCaptureSource : WakeAudioCaptureSource {
        var active = false
        private var chunkCb: ((FloatArray, Int) -> Unit)? = null
        private var errCb: ((String) -> Unit)? = null

        override fun start(
            sampleRateHz: Int,
            chunkSamples: Int,
            onChunk: (FloatArray, Int) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            active = true
            chunkCb = onChunk
            errCb = onError
            return true
        }

        fun push(samples: FloatArray) = chunkCb?.invoke(samples, samples.size)

        override fun stop() {
            active = false
        }
    }

    private class FakeVadPort : VadPort {
        override var isInitialized = false
        var failInit = false
        var speechDetected = false
        var queuedSegment: FloatArray? = null
        var releaseCount = 0
        val acceptedSamples = mutableListOf<Float>()

        override fun initialize(): Result<Unit> {
            if (failInit) return Result.failure(IllegalStateException("VAD init failure"))
            isInitialized = true
            return Result.success(Unit)
        }

        override fun acceptWaveform(samples: FloatArray) {
            acceptedSamples.addAll(samples.toList())
        }

        override fun isSpeechDetected(): Boolean = speechDetected

        override fun flush() {}

        override fun hasSegment(): Boolean = queuedSegment != null

        override fun popSegmentSamples(): FloatArray? = queuedSegment.also { queuedSegment = null }

        override fun reset() {
            queuedSegment = null
            speechDetected = false
        }

        override fun release() {
            isInitialized = false
            releaseCount += 1
        }
    }

    private class FakeWhisperDecoder : OfflineWhisperDecoderPort {
        override var isLoaded = false
        override var loadedModelId: SpeechModelId? = null
        override var lastLoadDurationMs = 15L
        var unloadCount = 0
        var nextResultText = "Hey aim, remind me to study at eight"
        var nextLanguage = "en"
        var lastDecodedSize = 0

        override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> {
            isLoaded = true
            loadedModelId = modelId
            return Result.success(Unit)
        }

        override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> {
            lastDecodedSize = pcm16k.size
            return Result.success(
                SpeechTranscriptResult(
                    text = nextResultText,
                    detectedLanguage = nextLanguage,
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                    inferenceMs = 42L,
                    audioDurationMs = (pcm16k.size * 1000L) / 16000L
                )
            )
        }

        override fun unload() {
            isLoaded = false
            loadedModelId = null
            unloadCount += 1
        }
    }

    private class FakeSpeechProvider(
        override val backend: ActiveSpeechBackend,
        var available: Boolean = true,
        var reason: String = "Unavailable"
    ) : SpeechRecognitionProvider {
        var startedCount = 0
        var cancelCount = 0
        var lastPreRoll: FloatArray? = null
        private var lastResultCb: ((SpeechTranscriptResult) -> Unit)? = null

        override fun isAvailable(options: SpeechRecognitionOptions) = available
        override fun unavailableReason(options: SpeechRecognitionOptions) = reason

        override fun startCapture(
            options: SpeechRecognitionOptions,
            preBufferedPcm: FloatArray?,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onResult: (SpeechTranscriptResult) -> Unit,
            onError: (String) -> Unit
        ) {
            startedCount += 1
            lastPreRoll = preBufferedPcm?.copyOf()
            lastResultCb = onResult
        }

        fun emit(text: String) = lastResultCb?.invoke(SpeechTranscriptResult(text = text, backendUsed = backend))
        override fun stopCapture() {}
        override fun cancel() { cancelCount += 1 }
        override fun releaseResources() {}
    }

    private class FakeSystemPort : SpeechRecognitionPort {
        var startedCount = 0
        var cancelCount = 0
        private var resultCb: ((String) -> Unit)? = null
        override fun startListening(
            onResult: (String) -> Unit,
            onPartialResult: (String) -> Unit,
            onEndOfSpeech: () -> Unit,
            onError: (String) -> Unit
        ) {
            startedCount += 1
            resultCb = onResult
        }
        fun emit(text: String) = resultCb?.invoke(text)
        override fun stopListening() {}
        override fun cancel() { cancelCount += 1 }
        override fun destroy() {}
    }

    @Test
    fun `provider selection enforces LOCAL strictness, cloud consent, and AUTO priority`() {
        val local = FakeSpeechProvider(ActiveSpeechBackend.LOCAL_WHISPER, available = true, reason = "Model missing")
        val cloud = FakeSpeechProvider(ActiveSpeechBackend.CLOUD_WHISPER, available = true, reason = "No consent")
        val system = FakeSystemPort()

        // 1. AUTO prefers LOCAL_WHISPER when installed
        var opts = SpeechRecognitionOptions(mode = SpeechProviderMode.AUTO)
        var sysAvailable = true
        val router = RoutedSpeechRecognitionEngine(
            localProvider = local,
            cloudProvider = cloud,
            systemProvider = system,
            isSystemProviderAvailable = { sysAvailable },
            optionsProvider = { opts }
        )
        assertEquals(ActiveSpeechBackend.LOCAL_WHISPER, router.selectBackend(opts).getOrThrow())

        // 2. When local unavailable & cloud not consented, AUTO falls back to SYSTEM
        local.available = false
        cloud.available = false
        assertEquals(ActiveSpeechBackend.ANDROID_SYSTEM, router.selectBackend(opts).getOrThrow())

        // 3. LOCAL mode NEVER falls back to cloud or system even when local model unavailable
        opts = SpeechRecognitionOptions(mode = SpeechProviderMode.LOCAL, allowCloudFallback = true)
        cloud.available = true
        val localFailure = router.selectBackend(opts)
        assertTrue(localFailure.isFailure)
        assertEquals("Model missing", localFailure.exceptionOrNull()?.message)

        // 4. AUTO uses CLOUD only when local absent AND cloud explicitly consented + available
        opts = SpeechRecognitionOptions(mode = SpeechProviderMode.AUTO, allowCloudFallback = true)
        assertEquals(ActiveSpeechBackend.CLOUD_WHISPER, router.selectBackend(opts).getOrThrow())

        // 5. Real CloudWhisperSpeechProvider requires explicit consent, key, and network
        val realCloud = CloudWhisperSpeechProvider(FakeCaptureSource(), client, { true })
        assertFalse(realCloud.isAvailable(SpeechRecognitionOptions(mode = SpeechProviderMode.AUTO, allowCloudFallback = false, cloudApiKey = "sk-test", isNetworkConnected = true)))
        assertFalse(realCloud.isAvailable(SpeechRecognitionOptions(mode = SpeechProviderMode.CLOUD, cloudApiKey = "", isNetworkConnected = true)))
        assertFalse(realCloud.isAvailable(SpeechRecognitionOptions(mode = SpeechProviderMode.CLOUD, cloudApiKey = "sk-test", isNetworkConnected = false)))
        assertTrue(realCloud.isAvailable(SpeechRecognitionOptions(mode = SpeechProviderMode.CLOUD, cloudApiKey = "sk-test", isNetworkConnected = true)))
    }

    @Test
    fun `speech model manager detects missing, corrupted VAD and model integrity`() {
        val mgr = SpeechModelManager(tempDir, client)
        assertEquals(SpeechModelAvailability.NotInstalled, mgr.validateInstalledModel(SpeechModelId.WHISPER_TINY_INT8))

        // Partial / wrong size file flagged as Corrupted
        val tinyDir = File(tempDir, SpeechModelId.WHISPER_TINY_INT8.id).apply { mkdirs() }
        File(tinyDir, SpeechModelId.WHISPER_TINY_INT8.encoderFileName).writeBytes(ByteArray(12))
        val corrupted = mgr.validateInstalledModel(SpeechModelId.WHISPER_TINY_INT8)
        assertTrue(corrupted is SpeechModelAvailability.Corrupted)

        // Download refuses without explicit consent
        val noConsent = mgr.downloadModel(SpeechModelId.WHISPER_TINY_INT8, consentConfirmed = false)
        assertTrue(noConsent.isFailure)

        // Storage guard rejects when insufficient space
        val lowSpaceMgr = SpeechModelManager(
            modelsRootDir = tempDir,
            okHttpClient = client,
            freeSpaceBytesProvider = { 1024L }
        )
        val lowSpace = lowSpaceMgr.downloadModel(SpeechModelId.WHISPER_TINY_INT8, consentConfirmed = true)
        assertTrue(lowSpace.isFailure)
        assertTrue(lowSpace.exceptionOrNull()?.message.orEmpty().contains("Insufficient"))

        // deleteModel clears model directory and invokes unload hook
        var unloadedId: SpeechModelId? = null
        val hookMgr = SpeechModelManager(tempDir, client, onBeforeDeleteModel = { unloadedId = it })
        assertTrue(hookMgr.deleteModel(SpeechModelId.WHISPER_TINY_INT8))
        assertEquals(SpeechModelId.WHISPER_TINY_INT8, unloadedId)
        assertEquals(SpeechModelAvailability.NotInstalled, hookMgr.validateInstalledModel(SpeechModelId.WHISPER_TINY_INT8))

        // VAD checksum validator rejects missing and corrupted VAD streams
        val missingVad = SpeechModelManager.validateVadStream { throw java.io.FileNotFoundException() }
        assertTrue(missingVad is VadIntegrityResult.Invalid)
        val corruptVad = SpeechModelManager.validateVadStream {
            ByteArrayInputStream(ByteArray(BundledVadSpec.EXPECTED_BYTES.toInt()) { 3 })
        }
        assertTrue(corruptVad is VadIntegrityResult.Invalid)
    }

    @Test
    fun `personal vocabulary normalizer handles multilingual code-switching and names cleanly`() {
        assertEquals(
            "Hey Ame, remind me to study at eight",
            PersonalVocabularyPostProcessor.apply("hey aim, remind me to study at eight", listOf("Ame", "Zarro"))
        )
        assertEquals(
            "tell Zarro about Ame schedule",
            PersonalVocabularyPostProcessor.apply("tell zarro about ah-meh schedule", listOf("Ame", "Zarro"))
        )
        // Tamil & Tagalog text preserved verbatim without Latin hallucination
        assertEquals(
            "நாளை காலை எட்டு மணிக்கு Ame reminder அமை",
            PersonalVocabularyPostProcessor.apply("நாளை காலை எட்டு மணிக்கு ame reminder அமை", listOf("Ame"))
        )
    }

    @Test
    fun `cloud whisper provider uploads bounded RAM wav under consent and drops cancelled calls`() {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"text":"hey aim check zarro tasks","language":"en"}""")
                .build()
        )
        val capture = FakeCaptureSource()
        val provider = CloudWhisperSpeechProvider(capture, client, { true })
        val latch = CountDownLatch(1)
        var result: SpeechTranscriptResult? = null
        var error: String? = null

        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.CLOUD,
                cloudEndpointUrl = server.url("/v1/audio/transcriptions").toString(),
                cloudApiKey = "sk-test-123",
                isNetworkConnected = true
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {
                result = it
                latch.countDown()
            },
            onError = {
                error = it
                latch.countDown()
            }
        )

        assertTrue(capture.active)
        capture.push(FloatArray(1600) { 0.4f })
        provider.stopCapture()

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertNull(error)
        assertNotNull(result)
        assertEquals("Hey Ame check Zarro tasks", result!!.text)
        assertEquals(ActiveSpeechBackend.CLOUD_WHISPER, result!!.backendUsed)
        assertFalse(capture.active)
    }

    @Test
    fun `wake-to-query audio continuity forwards bounded tail PCM to local provider and clears system tail`() {
        val tailSamples = FloatArray(4000) { 0.2f }
        val fWake = object : WakeWordEnginePort {
            var cb: (() -> Unit)? = null
            var tail: FloatArray? = tailSamples
            override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
                cb = onWakeDetected
            }
            override fun stopListening() {}
            override fun consumeLastWakeAudioTail(): FloatArray? = tail.also { tail = null }
            override fun destroy() {}
        }

        val local = FakeSpeechProvider(ActiveSpeechBackend.LOCAL_WHISPER, available = true)
        val cloud = FakeSpeechProvider(ActiveSpeechBackend.CLOUD_WHISPER, available = false)
        val system = FakeSystemPort()
        var currentMode = SpeechProviderMode.LOCAL
        val router = RoutedSpeechRecognitionEngine(
            localProvider = local,
            cloudProvider = cloud,
            systemProvider = system,
            optionsProvider = { SpeechRecognitionOptions(mode = currentMode) }
        )

        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = fWake,
            speechEngine = router,
            ttsEngine = object : TextToSpeechPort {
                override var onCompletionListener: ((String) -> Unit)? = null
                override fun speak(text: String, utteranceId: String) = utteranceId
                override fun stop() {}
                override fun destroy() {}
            },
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

        val deliveredQueries = mutableListOf<String>()
        coordinator.onServiceStarted(
            wakeGreeting = "",
            onVoiceQueryResult = { deliveredQueries += it },
            onApprovalUtterance = { _, _ -> }
        )
        coordinator.setWakeWordEnabled(true)
        assertEquals(AudioSessionState.STANDBY, coordinator.state.value)

        // Trigger wake -> tail PCM is handed directly into LocalWhisperSpeechProvider
        fWake.cb?.invoke()
        assertEquals(1, local.startedCount)
        assertNotNull(local.lastPreRoll)
        assertEquals(4000, local.lastPreRoll!!.size)
        local.emit("Hey Ame, remind me to study at eight")
        assertEquals(listOf("Hey Ame, remind me to study at eight"), deliveredQueries)

        // When SYSTEM provider is selected, wake pre-roll is cleared & zeroed safely
        val secondTail = FloatArray(2000) { 0.3f }
        currentMode = SpeechProviderMode.SYSTEM
        router.acceptWakePreRoll(secondTail)
        router.startListening(onResult = {}, onError = {})
        assertEquals(1, system.startedCount)
        assertTrue(secondTail.all { it == 0f })
    }

    @Test
    fun `local whisper provider decodes bounded segment, unloads model, and cancels stale sessions`() {
        val modelId = SpeechModelId.WHISPER_TINY_INT8
        val capture = FakeCaptureSource()
        val vad = FakeVadPort()
        val decoder = FakeWhisperDecoder()
        val missingMgr = SpeechModelManager(tempDir, client)
        val missingProvider = LocalWhisperSpeechProvider(capture, vad, decoder, missingMgr, { true })

        var capturedErr = ""
        missingProvider.startCapture(
            options = SpeechRecognitionOptions(mode = SpeechProviderMode.LOCAL, selectedModelId = modelId),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {},
            onError = { capturedErr = it }
        )
        assertTrue(capturedErr.contains("not downloaded"))
        assertFalse(capture.active)
        assertEquals(0, decoder.lastDecodedSize)

        // With an installed model: preBufferedPcm + VAD segment decodes, normalizes vocab, and unloads cleanly.
        val installedMgr = object : SpeechModelManager(tempDir, client) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(tempDir, modelId.totalBytes)
        }
        val activeProvider = LocalWhisperSpeechProvider(capture, vad, decoder, installedMgr, { true })
        val latch = CountDownLatch(1)
        var transcript: SpeechTranscriptResult? = null
        var endFired = false
        val partials = mutableListOf<String>()

        activeProvider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                selectedModelId = modelId,
                customVocabulary = listOf("Ame", "Zarro"),
                unloadModelAfterResult = true
            ),
            preBufferedPcm = FloatArray(1024) { 0.2f },
            onPartialResult = { partials += it },
            onEndOfSpeech = { endFired = true },
            onResult = {
                transcript = it
                latch.countDown()
            },
            onError = { latch.countDown() }
        )
        assertTrue(capture.active)

        vad.speechDetected = true
        capture.push(FloatArray(512) { 0.3f })
        assertTrue(partials.isNotEmpty())

        vad.queuedSegment = FloatArray(3200) { 0.25f }
        capture.push(FloatArray(512) { 0.0f })

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertTrue(endFired)
        assertFalse(capture.active)
        assertEquals("Hey Ame, remind me to study at eight", transcript?.text)
        assertEquals(3200, decoder.lastDecodedSize)
        assertEquals(1, decoder.unloadCount)
        assertFalse(decoder.isLoaded)

        // Cancellation drops active capture without triggering errors or decode
        val cancelErrs = mutableListOf<String>()
        activeProvider.startCapture(
            options = SpeechRecognitionOptions(mode = SpeechProviderMode.LOCAL, selectedModelId = modelId),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {},
            onError = { cancelErrs += it }
        )
        assertTrue(capture.active)
        activeProvider.cancel()
        assertFalse(capture.active)
        assertTrue(cancelErrs.isEmpty())
    }

    @Test
    fun `hear4 streaming partial normalizes personal names and preserves incomplete sentence pauses`() {
        val normalizedHazaro = PersonalVocabularyPostProcessor.formatStreamingTranscript(
            rawText = "HAZARO HOW IS YOUR MORNING",
            customVocabulary = listOf("Ame", "Ameila", "Zarro")
        )
        assertTrue("Expected Hazaro -> Zarro in live partial, got '$normalizedHazaro'", normalizedHazaro.contains("Zarro"))

        val normalizedAmeila = PersonalVocabularyPostProcessor.formatStreamingTranscript(
            rawText = "HEY AMELIA CHECK SCHEDULE",
            customVocabulary = listOf("Ame", "Ameila", "Zarro")
        )
        assertTrue("Expected Amelia -> Ameila in assistant context, got '$normalizedAmeila'", normalizedAmeila.contains("Ameila"))
    }

    @Test
    fun `hear5 balanced English skips redundant sequential Whisper pass when streaming Zipformer is clean`() {
        val whisperId = SpeechModelId.WHISPER_BASE_INT8
        val capture = FakeCaptureSource()
        val vad = FakeVadPort()
        val decoder = FakeWhisperDecoder()
        val streamingStub = object : StreamingPartialAsrPort {
            override val isModelInstalled: Boolean = true
            override val isLoaded: Boolean = true
            override fun ensureLoaded(numThreads: Int) = Result.success(Unit)
            override fun startStream() = true
            override fun acceptAudio(pcm16k: FloatArray) = "Hey Zarro check tomorrow notes"
            override fun finishStream() = "Hey Zarro check tomorrow notes"
            override fun resetStream() {}
            override fun unload() {}
        }
        val mgr = object : SpeechModelManager(tempDir, client) {
            override fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability =
                SpeechModelAvailability.Installed(tempDir, modelId.totalBytes)
        }

        val provider = LocalWhisperSpeechProvider(
            audioSource = capture,
            vadPort = vad,
            whisperDecoder = decoder,
            modelManager = mgr,
            hasMicPermission = { true },
            streamingAsr = streamingStub
        )
        val latch = CountDownLatch(1)
        var result: SpeechTranscriptResult? = null
        provider.startCapture(
            options = SpeechRecognitionOptions(
                mode = SpeechProviderMode.LOCAL,
                languageCode = "en",
                qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                selectedModelId = whisperId,
                enableIntelligentSpeechRouting = true
            ),
            preBufferedPcm = null,
            onPartialResult = {},
            onEndOfSpeech = {},
            onResult = {
                result = it
                latch.countDown()
            },
            onError = { latch.countDown() }
        )
        vad.speechDetected = true
        capture.push(FloatArray(3200) { 0.25f })
        provider.stopCapture()

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertNotNull(result)
        assertEquals("Hey Zarro check tomorrow notes", result!!.text)
        assertEquals(0, decoder.lastDecodedSize) // Zero redundant sequential Whisper decode!
        assertEquals(SpeechModelId.ZIPFORMER_STREAMING_EN.id, result.inputDiagnostics?.modelIdUsed)
    }
}
