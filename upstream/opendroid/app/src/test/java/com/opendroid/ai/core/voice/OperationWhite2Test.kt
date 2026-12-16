package com.opendroid.ai.core.voice

import com.opendroid.ai.core.llm.SseStreamHelper
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class OperationWhite2Test {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.close()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun spokenClauseSegmenterExtractsEarlyClausesWithoutSplittingDecimalsUrlsOrCode() {
        val seg = SpokenClauseSegmenter()

        // Partial text with decimal & abbreviation must not prematurely split at Dr. or 3.14
        val c1 = seg.appendDelta("Dr. Smith said value is 3.14")
        assertTrue("Expected no split mid-sentence: $c1", c1.isEmpty())

        val c2 = seg.appendDelta(" today. Here is the summary ")
        assertEquals(listOf("Dr. Smith said value is 3.14 today."), c2)

        // Partial URL should stay held until completed with whitespace
        val c3 = seg.appendDelta("at https://example.com/docs")
        assertTrue(c3.isEmpty())
        val c4 = seg.appendDelta(" for you! Next item is")
        assertEquals(listOf("Here is the summary at for you!"), c4)

        // Code block inside stream waits for closing fence and becomes concise spoken cue
        val c5 = seg.appendDelta(" ```kotlin\nval x = 1\n``` All done.")
        val tail = c5 + seg.flush()
        assertTrue(tail.any { it.contains("code snippet omitted") })
        assertTrue(tail.any { it.contains("All done.") })
    }

    @Test
    fun sseStreamHelperStreamsOpenAiAndGeminiDeltasAndFallsBackToJson() = runBlocking {
        val sseBody = """
            data: {"choices":[{"delta":{"content":"Hi "}}]}

            data: {"choices":[{"delta":{"content":"Zarro."}}]}

            data: [DONE]
        """.trimIndent() + "\n"

        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/event-stream")
                .body(sseBody)
                .build()
        )
        val req = LLMRequest(
            systemPrompt = "Be Ame.",
            messages = listOf(ChatMessage(id = "m1", text = "Hello", sender = ChatMessage.Sender.USER))
        )
        val deltas = SseStreamHelper.streamOpenAiChat(
            client = client,
            endpointUrl = server.url("/v1/chat/completions").toString(),
            request = req,
            selectedModel = "gpt-4o",
            providerName = "OpenAI",
            apiKey = "test-key",
            errorProvider = ProviderErrorDetail.Provider.OPENAI
        ).toList()
        assertEquals(listOf("Hi ", "Zarro."), deltas)

        // JSON fallback works immediately without SSE headers
        val jsonBody = """
            {"choices":[{"message":{"content":"Single shot JSON works."}}],"usage":{"total_tokens":12}}
        """.trimIndent()
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body(jsonBody)
                .build()
        )
        val fallback = SseStreamHelper.streamOpenAiChat(
            client = client,
            endpointUrl = server.url("/v1/chat/completions").toString(),
            request = req,
            selectedModel = "gpt-4o",
            providerName = "OpenAI",
            apiKey = "test-key",
            errorProvider = ProviderErrorDetail.Provider.OPENAI
        ).toList()
        assertEquals(listOf("Single shot JSON works."), fallback)

        // Gemini SSE parser extracts non-thought parts cleanly
        val geminiDelta = SseStreamHelper.extractGeminiSseDelta(
            """{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking"},{"text":"Ready!"}]}}]}"""
        )
        assertEquals("Ready!", geminiDelta)
    }

    @Test
    fun voicePipelineTracerCapturesAllMonotonicStagesDeterministically() {
        val nowNs = AtomicLong(1_000_000_000L)
        val tracer = VoicePipelineTracer(nanoClock = { nowNs.get() })

        val turnId = tracer.beginTurn(fromWake = true)
        nowNs.addAndGet(5_000_000L)
        tracer.markMicActivated(turnId)
        nowNs.addAndGet(120_000_000L)
        tracer.markFirstSpeechSample(turnId)
        nowNs.addAndGet(450_000_000L)
        tracer.markSpeechEndpoint(turnId)
        tracer.markAsrInit(cold = false, durationMs = 0L, turnId = turnId)
        nowNs.addAndGet(380_000_000L)
        tracer.markFinalTranscript(turnId)
        tracer.markAiRequestSubmitted(turnId)
        nowNs.addAndGet(190_000_000L)
        tracer.markFirstAiToken()
        nowNs.addAndGet(110_000_000L)
        tracer.markFirstSpeakableClause()
        tracer.markClauseQueued()
        tracer.markTtsInit(cold = false, durationMs = 0L)
        nowNs.addAndGet(320_000_000L)
        tracer.markFirstGeneratedAudio()
        nowNs.addAndGet(120_000_000L)
        tracer.markAudioTrackStart()
        nowNs.addAndGet(1_500_000_000L)
        tracer.markPlaybackCompleted(underruns = 0)

        val snap = tracer.snapshot()
        assertNotNull(snap)
        assertEquals(5L, snap!!.wakeToMicMs)
        assertEquals(450L, snap.speechEndpointWaitMs)
        assertEquals(380L, snap.asrDecodeMs)
        assertEquals(190L, snap.aiSubmitToFirstTokenMs)
        assertEquals(300L, snap.aiSubmitToFirstClauseMs)
        assertEquals(320L, snap.clauseToFirstAudioMs)
        assertEquals(440L, snap.clauseToPlaybackStartMs)
        assertEquals(1500L, snap.playbackDurationMs)
        assertEquals(0, snap.underrunCount)
        assertFalse(snap.asrColdLoad)
        assertFalse(snap.ttsColdLoad)
    }

    @Test
    fun kokoroClauseJoinTrimmedSilenceAndThreadCountWithinSafeBounds() {
        val threads = SherpaKokoroTtsEngine.optimalThreadCount()
        assertTrue("Expected thread count in 2..4, got $threads", threads in 2..4)

        val sr = 24_000
        // 0.2s tone followed by 0.3s trailing silence
        val raw = FloatArray(sr / 2) { i -> if (i < sr / 5) 0.5f else 0.0001f }
        val trimmed = SherpaKokoroTtsEngine.trimAndSmoothClauseJoin(raw, sr, prependPauseMs = 35)
        // Trimmed result should drop most trailing dead silence while including 35ms lead cushion + 20ms tail margin
        assertTrue("Expected trimmed samples < raw samples (${trimmed.size} vs ${raw.size})", trimmed.size < raw.size)
        val leadZeroSamples = (sr * 35) / 1000
        assertEquals(0f, trimmed[0], 0.0001f)
        // Smooth edge fade ramp avoids step jump
        assertTrue(abs(trimmed[leadZeroSamples]) < abs(trimmed[leadZeroSamples + 10]))
    }

    @Test
    fun personalVocabularyAndQualityProfilesAndModelSpecsBehaveDeterministically() {
        assertEquals(
            "please tomorrow morning set reminder.",
            PersonalVocabularyPostProcessor.apply(
                rawText = "Hey, Amme please tomorrow morning set reminder.",
                customVocabulary = listOf("Ame", "Zarro"),
                stripLeadingWakePrefix = true
            )
        )
        assertEquals(
            "Hey Ame check my schedule",
            PersonalVocabularyPostProcessor.apply(
                rawText = "Hey, Ami check my schedule",
                customVocabulary = listOf("Ame", "Zarro"),
                stripLeadingWakePrefix = false
            )
        )

        val small = SpeechModelId.WHISPER_SMALL_INT8
        assertEquals(375_485_327L, small.files.sumOf { it.expectedBytes })
        assertEquals(small.totalBytes, small.files.sumOf { it.expectedBytes })

        val cfg = LLMConfig(speechQualityProfile = SpeechRecognitionQualityProfile.ACCURATE)
        val encoded = Json.encodeToString(cfg)
        val decoded = Json.decodeFromString<LLMConfig>(encoded)
        assertEquals(SpeechRecognitionQualityProfile.ACCURATE, decoded.speechQualityProfile)
    }

    @Test
    fun upgradedAsrAndKittenModelSpecsHaveExactFileTotalsAndIntegrityValidation() {
        val omni = SpeechModelId.OMNILINGUAL_300M_INT8
        assertEquals(SpeechModelArchitecture.OMNILINGUAL_CTC, omni.architecture)
        assertEquals(omni.totalBytes, omni.files.sumOf { it.expectedBytes })
        assertEquals("tokens.txt", omni.tokensFileName)

        val zipformer = SpeechModelId.ZIPFORMER_STREAMING_EN
        assertEquals(SpeechModelArchitecture.STREAMING_ZIPFORMER, zipformer.architecture)
        assertTrue(zipformer.isStreamingCompanion)
        assertEquals(zipformer.totalBytes, zipformer.files.sumOf { it.expectedBytes })
        assertEquals("tokens.txt", zipformer.tokensFileName)

        // Verify BundledDenoiserSpec checksum helper rejects bad sizes & hashes
        val badLen = SpeechModelManager.validateAssetStream(
            assetPath = BundledDenoiserSpec.ASSET_PATH,
            expectedBytes = BundledDenoiserSpec.EXPECTED_BYTES,
            expectedSha256 = BundledDenoiserSpec.EXPECTED_SHA256,
            label = "Denoiser"
        ) { ByteArrayInputStream(ByteArray(128)) }
        assertTrue(badLen is VadIntegrityResult.Invalid)

        val sample = "ok-asset".toByteArray()
        val sampleSha = MessageDigest.getInstance("SHA-256").digest(sample).joinToString("") { "%02x".format(it) }
        val ok = SpeechModelManager.validateAssetStream(
            assetPath = "test.onnx",
            expectedBytes = sample.size.toLong(),
            expectedSha256 = sampleSha,
            label = "Test"
        ) { ByteArrayInputStream(sample) }
        assertEquals(VadIntegrityResult.Valid, ok)

        // Kitten voice presets preserve Kokoro Ame White default while offering fast Kitten v0.8 profiles
        assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.DEFAULT)
        assertEquals(TtsModelArchitecture.KOKORO_82M, KokoroVoiceProfile.AME_WHITE.architecture)
        assertEquals(TtsModelArchitecture.KITTEN_V0_8, KokoroVoiceProfile.AME_KITTEN_SPARK.architecture)
        assertEquals(TtsModelArchitecture.KITTEN_V0_8, KokoroVoiceProfile.AME_KITTEN_CALM.architecture)

        // All-caps Zipformer transcript formatting preserves personal vocabulary
        assertEquals(
            "Check my calendar with Ame and Zarro",
            PersonalVocabularyPostProcessor.formatStreamingTranscript(
                rawText = "CHECK MY CALENDAR WITH AME AND ZARRO",
                customVocabulary = listOf("Ame", "Zarro")
            )
        )
    }

    @Test
    fun localWhisperProviderWiresNeuralDenoiserAndLiveStreamingZipformerPartials() {
        val tempDir = Files.createTempDirectory("ame_white2_hear").toFile()
        try {
            val omniDir = File(tempDir, SpeechModelId.OMNILINGUAL_300M_INT8.id).apply { mkdirs() }
            val fakeMgr = object : SpeechModelManager(tempDir) {
                override fun validateInstalledModel(modelId: SpeechModelId) =
                    if (modelId == SpeechModelId.OMNILINGUAL_300M_INT8 || modelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                        SpeechModelAvailability.Installed(omniDir, modelId.totalBytes)
                    } else {
                        SpeechModelAvailability.NotInstalled
                    }
            }
            val fakeCapture = object : WakeAudioCaptureSource {
                var onChunkCb: ((FloatArray, Int) -> Unit)? = null
                override fun start(sampleRateHz: Int, chunkSamples: Int, onChunk: (FloatArray, Int) -> Unit, onError: (String) -> Unit): Boolean {
                    onChunkCb = onChunk
                    return true
                }
                override fun stop() {}
            }
            val fakeVad = object : VadPort {
                override val isInitialized = true
                private var segReady = false
                private val collected = mutableListOf<FloatArray>()
                override fun initialize() = Result.success(Unit)
                override fun acceptWaveform(samples: FloatArray) { collected += samples.copyOf() }
                override fun isSpeechDetected() = true
                override fun flush() { segReady = true }
                override fun hasSegment() = segReady && collected.isNotEmpty()
                override fun popSegmentSamples(): FloatArray? {
                    if (!hasSegment()) return null
                    val total = collected.sumOf { it.size }
                    val merged = FloatArray(total)
                    var pos = 0
                    collected.forEach { System.arraycopy(it, 0, merged, pos, it.size); pos += it.size }
                    collected.clear()
                    return merged
                }
                override fun reset() { segReady = false; collected.clear() }
                override fun release() {}
            }
            var denoisedFrames = 0
            val fakeDenoiser = object : SpeechDenoiserPort {
                override fun prepare() = Result.success(Unit)
                override fun processFrame(pcm16k: FloatArray): FloatArray {
                    denoisedFrames += 1
                    return FloatArray(pcm16k.size) { 0.25f }
                }
                override fun flush() = FloatArray(0)
                override fun reset() {}
                override fun release() {}
            }
            val fakeStreaming = object : StreamingPartialAsrPort {
                override val isModelInstalled = true
                override val isLoaded = true
                override fun ensureLoaded(numThreads: Int) = Result.success(Unit)
                override fun startStream() = true
                override fun acceptAudio(pcm16k: FloatArray) = "OPEN SETTINGS WITH AME"
                override fun finishStream() = "OPEN SETTINGS WITH AME"
                override fun resetStream() {}
                override fun unload() {}
            }
            val fakeDecoder = object : OfflineWhisperDecoderPort {
                override val isLoaded = true
                override val loadedModelId = SpeechModelId.OMNILINGUAL_300M_INT8
                override val lastLoadDurationMs = 5L
                override fun ensureLoaded(modelId: SpeechModelId, languageCode: String) = Result.success(Unit)
                override fun decode(pcm16k: FloatArray, languageCode: String) =
                    Result.success(SpeechTranscriptResult(text = "Open settings with Ame", backendUsed = ActiveSpeechBackend.LOCAL_WHISPER))
                override fun unload() {}
            }

            val provider = LocalWhisperSpeechProvider(
                audioSource = fakeCapture,
                vadPort = fakeVad,
                whisperDecoder = fakeDecoder,
                modelManager = fakeMgr,
                hasMicPermission = { true },
                speechDenoiser = fakeDenoiser,
                streamingAsr = fakeStreaming
            )

            // 1. FAST + en with streaming companion finalizes fast and runs GTCRN denoiser
            val partials = mutableListOf<String>()
            var resultText: String? = null
            val latch = CountDownLatch(1)
            provider.startCapture(
                options = SpeechRecognitionOptions(
                    mode = SpeechProviderMode.LOCAL,
                    languageCode = "en",
                    selectedModelId = SpeechModelId.OMNILINGUAL_300M_INT8,
                    qualityProfile = SpeechRecognitionQualityProfile.FAST,
                    enableNeuralNoiseSuppression = true
                ),
                preBufferedPcm = null,
                onPartialResult = { partials += it },
                onEndOfSpeech = {},
                onResult = { resultText = it.text; latch.countDown() },
                onError = { latch.countDown() }
            )
            fakeCapture.onChunkCb?.invoke(FloatArray(512) { 0.1f }, 512)
            provider.stopCapture()
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue("Expected live formatted streaming partial", partials.contains("Open settings with Ame"))
            assertEquals("Open settings with Ame", resultText)
            assertTrue("Expected GTCRN denoiser to process audio frame", denoisedFrames >= 1)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
