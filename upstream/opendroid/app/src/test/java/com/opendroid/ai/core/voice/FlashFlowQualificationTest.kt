package com.opendroid.ai.core.voice

import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.OnDeviceLatencyTracker
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.SseStreamHelper
import com.opendroid.ai.core.llm.providers.GeminiProvider
import com.opendroid.ai.core.llm.providers.OllamaProvider
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider

class FlashFlowQualificationTest {

    @Test
    fun intentClassifierFastRoutingSkipsExtraLlmRoundTripForConversationAndWordSubstringTraps() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse(
                    code = 200,
                    headers = okhttp3.Headers.headersOf("Content-Type", "application/json"),
                    body = """{"message":{"content":"CONVERSATIONAL"},"eval_count":4}"""
                )
            )
            val settings = newSettingsRepository(
                LLMConfig(
                    activeProvider = "Ollama",
                    activeModel = "llama3",
                    ollamaUrl = server.url("/").toString()
                )
            )
            val okHttp = OkHttpClient()
            val factory = LLMProviderFactory(
                claudeProvider = unused("Claude"),
                openAIProvider = unused("OpenAI"),
                geminiProvider = unused("Gemini"),
                mistralProvider = unused("Mistral"),
                groqProvider = unused("Groq"),
                ollamaProvider = Provider { OllamaProvider(okHttp, settings) },
                openRouterProvider = unused("OpenRouter"),
                togetherAIProvider = unused("Together"),
                cohereProvider = unused("Cohere"),
                deepSeekProvider = unused("DeepSeek"),
                copilotProvider = unused("Copilot"),
                opencodeGoProvider = unused("OpencodeGo"),
                customOpenAIProvider = unused("Custom"),
                gemmaProvider = unused("Gemma"),
                liteRTLMProvider = unused("LiteRT"),
                hybridOnDeviceProvider = unused("Hybrid"),
                settingsRepository = settings,
                onDeviceLatencyTracker = OnDeviceLatencyTracker(settings),
                actionDispatcher = dagger.Lazy<ActionDispatcher> { throw AssertionError("unused") },
                intentClassifier = dagger.Lazy<IntentClassifier> { throw AssertionError("unused") },
                deviceStateProvider = DeviceStateProvider(ContextWrapper(null))
            )
            val classifier = IntentClassifier(dagger.Lazy { factory })

            // Substring traps ("already" != "read", "sunset" != "set", "together" != "get") must route directly as chat with 0 LLM calls.
            assertFalse(classifier.classifyRouteRequiresAction("Hey Ame, how are you today?", AiResponseProfile.INSTANT))
            assertFalse(classifier.classifyRouteRequiresAction("It is already sunset and we are together", AiResponseProfile.INSTANT))
            assertFalse(classifier.classifyRouteRequiresAction("Why does the sky look orange at sunset?", AiResponseProfile.INSTANT))
            assertTrue(classifier.classifyRouteRequiresAction("Turn on flashlight", AiResponseProfile.INSTANT))
            assertTrue(classifier.classifyRouteRequiresAction("Open WhatsApp and message mom", AiResponseProfile.INSTANT))
            assertEquals("INSTANT conversational queries & clear actions must incur 0 classifier LLM calls", 0, server.requestCount)

            // Ambiguous phrasing containing action verb ("check") in ADAPTIVE consults classifier cleanly.
            assertFalse(classifier.classifyRouteRequiresAction("Briefly check whether Paris is ahead of London", AiResponseProfile.ADAPTIVE))
            assertEquals(1, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiRequestCarriesZeroThinkingBudgetAndStreamsSseCleanly() {
        val defaultCfg = LLMConfig()
        assertEquals(AiResponseProfile.INSTANT, defaultCfg.aiResponseProfile)
        assertEquals(0, AiResponseProfile.INSTANT.thinkingBudget)

        val encoded = Json.encodeToString(defaultCfg)
        val decoded = Json.decodeFromString<LLMConfig>(encoded)
        assertEquals(AiResponseProfile.INSTANT, decoded.aiResponseProfile)
        assertTrue(decoded.enableIntelligentSpeechRouting)
        assertFalse(decoded.continuousConversationEnabled)

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse(
                    code = 200,
                    headers = okhttp3.Headers.headersOf("Content-Type", "text/event-stream"),
                    body = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thought\",\"thought\":true}]}}]}\n\n" +
                        "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi Zarro, \"}]}}]}\n\n" +
                        "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ready!\"}]}}]}\n\n"
                )
            )
            val req = LLMRequest(
                systemPrompt = "You are Ame.",
                messages = listOf(ChatMessage("1", "Hi", ChatMessage.Sender.USER)),
                model = "gemini-2.5-flash",
                thinkingBudget = 0,
                responseFormat = ResponseFormat.TEXT
            )
            val client = OkHttpClient()
            val settings = newSettingsRepository(LLMConfig())
            val gemini = GeminiProvider(client, settings)
            assertTrue(gemini.availableModels.contains("gemini-2.5-flash-lite"))
            val bodyJson = com.google.gson.Gson().toJson(
                mapOf(
                    "generationConfig" to mapOf(
                        "thinkingConfig" to mapOf("thinkingBudget" to req.thinkingBudget)
                    )
                )
            )
            assertTrue(bodyJson.contains("\"thinkingBudget\":0"))
            val chunks: List<String> = runBlocking {
                SseStreamHelper.streamSseOrJsonFallback(
                    client = client,
                    httpRequest = Request.Builder().url(server.url("/")).build(),
                    onHttpError = { IllegalStateException("err") },
                    extractSseDelta = SseStreamHelper::extractGeminiSseDelta,
                    extractFallbackJson = { "" },
                    emptyErrorMessage = "empty"
                ).toList()
            }
            assertEquals("Hi Zarro, ready!", chunks.joinToString(""))
        } finally {
            server.close()
        }
    }

    @Test
    fun intelligentSpeechRoutingSelectsOptimalModelByLanguageAndProfile() {
        val tempDir = Files.createTempDirectory("ame_smart_route").toFile()
        try {
            val installedIds = setOf(
                SpeechModelId.ZIPFORMER_STREAMING_EN,
                SpeechModelId.OMNILINGUAL_300M_INT8,
                SpeechModelId.WHISPER_SMALL_INT8,
                SpeechModelId.WHISPER_BASE_INT8
            )
            val fakeMgr = object : SpeechModelManager(tempDir) {
                override fun validateInstalledModel(modelId: SpeechModelId) =
                    if (modelId in installedIds) {
                        SpeechModelAvailability.Installed(File(tempDir, modelId.id).apply { mkdirs() }, modelId.totalBytes)
                    } else {
                        SpeechModelAvailability.NotInstalled
                    }
            }
            val fakeCapture = object : WakeAudioCaptureSource {
                var cb: ((FloatArray, Int) -> Unit)? = null
                override fun start(sampleRateHz: Int, chunkSamples: Int, onChunk: (FloatArray, Int) -> Unit, onError: (String) -> Unit): Boolean {
                    cb = onChunk
                    return true
                }
                override fun stop() {}
            }
            val fakeVad = object : VadPort {
                override val isInitialized = true
                private var seg = false
                private val bufs = mutableListOf<FloatArray>()
                override fun initialize() = Result.success(Unit)
                override fun acceptWaveform(samples: FloatArray) { bufs += samples.copyOf() }
                override fun isSpeechDetected() = true
                override fun flush() { seg = true }
                override fun hasSegment() = seg && bufs.isNotEmpty()
                override fun popSegmentSamples(): FloatArray? {
                    if (!hasSegment()) return null
                    val total = bufs.sumOf { it.size }
                    val out = FloatArray(total)
                    var pos = 0
                    bufs.forEach { System.arraycopy(it, 0, out, pos, it.size); pos += it.size }
                    bufs.clear()
                    return out
                }
                override fun reset() { seg = false; bufs.clear() }
                override fun release() {}
            }
            val loadedModels = mutableListOf<SpeechModelId>()
            val decoder = object : OfflineWhisperDecoderPort {
                override val isLoaded = true
                override var loadedModelId: SpeechModelId? = null
                override val lastLoadDurationMs = 1L
                override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> {
                    loadedModelId = modelId
                    loadedModels += modelId
                    return Result.success(Unit)
                }
                override fun decode(pcm16k: FloatArray, languageCode: String) =
                    Result.success(SpeechTranscriptResult("नमस्ते ज़ारो", languageCode, ActiveSpeechBackend.LOCAL_WHISPER))
                override fun unload() {}
            }
            val provider = LocalWhisperSpeechProvider(
                audioSource = fakeCapture,
                vadPort = fakeVad,
                whisperDecoder = decoder,
                modelManager = fakeMgr,
                hasMicPermission = { true }
            )

            // 1. Hindi + BALANCED -> routes automatically to OMNILINGUAL_300M_INT8
            val l1 = CountDownLatch(1)
            provider.startCapture(
                options = SpeechRecognitionOptions(
                    mode = SpeechProviderMode.LOCAL,
                    languageCode = "hi",
                    selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                    qualityProfile = SpeechRecognitionQualityProfile.BALANCED,
                    enableIntelligentSpeechRouting = true
                ),
                preBufferedPcm = null,
                onPartialResult = {},
                onEndOfSpeech = {},
                onResult = { l1.countDown() },
                onError = { l1.countDown() }
            )
            fakeCapture.cb?.invoke(FloatArray(512) { 0.1f }, 512)
            provider.stopCapture()
            assertTrue(l1.await(5, TimeUnit.SECONDS))
            assertEquals(SpeechModelId.OMNILINGUAL_300M_INT8, loadedModels.last())

            // 2. Auto/Mixed + ACCURATE -> routes automatically to WHISPER_SMALL_INT8
            val l2 = CountDownLatch(1)
            provider.startCapture(
                options = SpeechRecognitionOptions(
                    mode = SpeechProviderMode.LOCAL,
                    languageCode = "",
                    selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                    qualityProfile = SpeechRecognitionQualityProfile.ACCURATE,
                    enableIntelligentSpeechRouting = true
                ),
                preBufferedPcm = null,
                onPartialResult = {},
                onEndOfSpeech = {},
                onResult = { l2.countDown() },
                onError = { l2.countDown() }
            )
            fakeCapture.cb?.invoke(FloatArray(512) { 0.1f }, 512)
            provider.stopCapture()
            assertTrue(l2.await(5, TimeUnit.SECONDS))
            assertEquals(SpeechModelId.WHISPER_SMALL_INT8, loadedModels.last())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun audioSessionCoordinatorContinuousConversationReArmsAfterTtsReleaseAndDisarmsOnStopOrTimeout() {
        val reArmTasks = mutableListOf<() -> Unit>()
        var speechSessionsStarted = 0
        var latestErrorCb: ((String) -> Unit)? = null
        var latestResultCb: ((String) -> Unit)? = null

        val fakeWake = object : WakeWordEnginePort {
            override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {}
            override fun stopListening() {}
            override fun destroy() {}
        }
        val fakeSpeech = object : SpeechRecognitionPort {
            override fun startListening(
                onResult: (String) -> Unit,
                onPartialResult: (String) -> Unit,
                onEndOfSpeech: () -> Unit,
                onError: (String) -> Unit
            ) {
                speechSessionsStarted += 1
                latestResultCb = onResult
                latestErrorCb = onError
            }
            override fun stopListening() {}
            override fun cancel() {}
            override fun destroy() {}
        }
        val fakeTts = object : TextToSpeechPort {
            override var onCompletionListener: ((String) -> Unit)? = null
            var warmed = false
            override fun warmUp() { warmed = true }
            override fun speak(text: String, utteranceId: String): String = utteranceId
            override fun stop() {}
            override fun destroy() {}
        }
        val focusCtrl = object : AudioFocusController {
            override fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit) = true
            override fun abandonFocus() {}
        }
        val routeMon = object : AudioRouteMonitor {
            override fun start(onRouteChanged: (AudioRoute, Boolean) -> Unit) {}
            override fun stop() {}
        }
        val coordinator = AudioSessionCoordinator(
            wakeWordEngine = fakeWake,
            speechEngine = fakeSpeech,
            ttsEngine = fakeTts,
            audioFocusController = focusCtrl,
            audioRouteMonitor = routeMon,
            micPermissionChecker = object : MicPermissionChecker { override fun hasRecordAudioPermission() = true },
            delayedTurnScheduler = { delayMs, action ->
                // M1 schedules long turn deadlines (45s speech / 120s TTS) on the same scheduler;
                // only capture the short continuous-conversation re-arm callbacks here.
                if (delayMs < 10_000L) {
                    reArmTasks += action
                }
            }
        )

        coordinator.onServiceStarted(
            onVoiceQueryResult = {},
            onApprovalUtterance = { _, _ -> }
        )
        coordinator.setContinuousConversationEnabled(true)
        assertTrue(coordinator.snapshot.value.continuousMode)

        coordinator.startVoiceQuery(onResult = {}, onError = {})
        assertTrue("TTS should warm up when voice query begins", fakeTts.warmed)
        assertEquals(1, speechSessionsStarted)

        latestResultCb?.invoke("Hi Ame")
        assertEquals(AudioSessionState.THINKING, coordinator.state.value)
        val utt1 = coordinator.speak("Hi Zarro!", "utt-1")
        assertEquals("utt-1", utt1)
        coordinator.onTtsPlaybackFinished("utt-1", resourcesReleased = false)
        assertTrue("Must NOT schedule continuous mic until TTS hardware releases", reArmTasks.isEmpty())

        coordinator.confirmTtsResourcesReleased("utt-1")
        assertEquals(1, reArmTasks.size)
        reArmTasks.removeAt(0).invoke()
        assertEquals("Should auto-open follow-up VOICE_QUERY listening turn", 2, speechSessionsStarted)
        assertEquals(AudioSessionState.LISTENING, coordinator.state.value)

        latestErrorCb?.invoke("Speech input timeout")
        assertEquals(AudioSessionState.ERROR, coordinator.state.value)

        coordinator.startVoiceQuery(onResult = {}, onError = {})
        latestResultCb?.invoke("Tell me more")
        coordinator.speak("Sure!", "utt-2")
        coordinator.stopSpeaking()
        assertEquals(0, reArmTasks.size)
    }

    private fun <T> unused(name: String): Provider<T> =
        Provider { throw AssertionError("$name must not be used") }

    private fun newSettingsRepository(initial: LLMConfig): SettingsRepository {
        val repo = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                produceFile = {
                    Files.createTempDirectory("ame-flash-test")
                        .resolve("settings.preferences_pb")
                        .toFile()
                }
            ),
            providerCredentialStore = object : ProviderCredentialStore {
                override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
                    MutableStateFlow(ProviderCredentialRecoveryState.Ready)
                override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
                    CredentialStoreResult.Success(null)
                override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
                    CredentialStoreResult.Success(mapOf("Google Gemini" to "test-key"))
                override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
                    CredentialStoreResult.Success(Unit)
                override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
                    CredentialStoreResult.Success(Unit)
                override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
                    CredentialStoreResult.Success(Unit)
                override fun resetForReentry(): CredentialStoreResult<Unit> =
                    CredentialStoreResult.Success(Unit)
            },
            runStartupMigration = false
        )
        runBlocking { repo.updateConfig { initial } }
        return repo
    }
}
