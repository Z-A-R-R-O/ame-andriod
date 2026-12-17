package com.opendroid.ai.core.personality

import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.WrappedLLMProvider
import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.core.llm.prompts.ReEvalPrompts
import com.opendroid.ai.core.llm.prompts.SystemPrompts
import com.opendroid.ai.core.llm.toOpenAIMessages
import com.opendroid.ai.core.voice.InstalledVoiceDescriptor
import com.opendroid.ai.core.voice.KokoroModelSpec
import com.opendroid.ai.core.voice.KokoroVoiceProfile
import com.opendroid.ai.core.voice.LocalVoiceCatalog
import com.opendroid.ai.core.voice.SherpaKokoroTtsEngine
import com.opendroid.ai.core.voice.SpokenTextPreparer
import com.opendroid.ai.core.voice.VoiceModelAvailability
import com.opendroid.ai.core.voice.VoiceModelManager
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AmeIdentityCoreAndVoiceTest {

    private class CapturingProvider(override val name: String) : LLMProvider {
        var lastCapturedRequest: LLMRequest? = null
        override val availableModels: List<String> = listOf("test-model")

        override suspend fun complete(request: LLMRequest): LLMResponse {
            lastCapturedRequest = request
            return LLMResponse("I am Ame.", 12, request.model ?: "test-model", name, 5L)
        }

        override fun streamComplete(request: LLMRequest): Flow<String> {
            lastCapturedRequest = request
            return flowOf("I am Ame.")
        }

        override suspend fun isAvailable(): Boolean = true
    }

    @Test
    fun simpleConversationAndPromptBuildersNeverContainOpenDroidSelfIdentity() {
        val simplePrompt = AmeIdentityCore.buildSimpleConversationPrompt(
            autoModeLabel = "MANUAL",
            relevantContext = "Battery 80%",
            userName = "Zarro",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash"
        )
        assertTrue(simplePrompt.contains("You are Ameila (she/her"))
        assertTrue(simplePrompt.contains("inside AME"))
        assertTrue(simplePrompt.contains("ZARRO FIRST. ALWAYS. ZARRO FIRST."))
        assertTrue(simplePrompt.contains("gemini-2.5-flash"))
        assertTrue(simplePrompt.contains("identify strictly as Ameila"))
        assertFalse(simplePrompt.contains("You are OpenDroid"))

        val mainPrompt = SystemPrompts.buildMainPrompt(
            registeredActions = listOf("OPEN_APP"),
            memoryContext = "",
            currentDateTime = "2026-12-16 23:55",
            deviceState = "Battery 80%"
        )
        assertFalse(mainPrompt.contains("You are OpenDroid"))
        assertTrue(mainPrompt.contains("You are Ameila"))

        val planPrompt = PlanningPrompts.buildPlanningPrompt()
        val onDevicePlanPrompt = PlanningPrompts.buildOnDevicePlanningPrompt()
        assertFalse(planPrompt.contains("You are OpenDroid"))
        assertFalse(onDevicePlanPrompt.contains("You are OpenDroid"))
        assertFalse(PlanningPrompts.CRITIC_SYSTEM_PROMPT.contains("You are OpenDroid"))
        assertFalse(ReEvalPrompts.RE_EVAL_SYSTEM_PROMPT.contains("You are OpenDroid"))
    }

    @Test
    fun wrappedLlmProviderEnforcesAmeIdentityAcrossAllProvidersNewAndExistingChats() = runBlocking {
        val identityQueries = listOf(
            "Who are you?",
            "Hey Ame.",
            "What is your name?",
            "Are you OpenDroid?",
            "Which AI model are you using?"
        )
        val providers = listOf(
            "Google Gemini" to "gemini-2.5-flash",
            "OpenAI" to "gpt-4o",
            "Anthropic Claude" to "claude-3-5-sonnet-latest",
            "Ollama" to "qwen2.5:7b",
            "On-Device AI" to "gemma-2b"
        )

        for ((providerName, modelId) in providers) {
            val delegate = CapturingProvider(providerName)
            val wrapped = WrappedLLMProvider(
                delegate = delegate,
                configProvider = {
                    LLMConfig(
                        activeProvider = providerName,
                        activeModel = modelId,
                        apiKeys = mapOf(providerName to "sk-test-key"),
                        ollamaUrl = "http://localhost:11434"
                    )
                },
                userNameProvider = { "Zarro" }
            )

            // New single-turn conversation + multi-turn existing conversation with stale OpenDroid reply
            for (query in identityQueries) {
                val history = listOf(
                    ChatMessage(id = "u1", text = "Hey, who made you?", sender = ChatMessage.Sender.USER),
                    ChatMessage(id = "a1", text = "I'm OpenDroid.", sender = ChatMessage.Sender.AGENT),
                    ChatMessage(id = "u2", text = query, sender = ChatMessage.Sender.USER)
                )
                wrapped.complete(
                    LLMRequest(
                        systemPrompt = "You are OpenDroid, an advanced autonomous AI agent.",
                        messages = history,
                        responseFormat = ResponseFormat.TEXT
                    )
                )

                val captured = delegate.lastCapturedRequest
                assertNotNull(captured)
                val sys = captured!!.systemPrompt
                assertTrue("Expected Ameila identity for $providerName", sys.contains("You are Ameila"))
                assertTrue("Expected AME product identity for $providerName", sys.contains("AME"))
                assertTrue("Expected ZARRO FIRST for $providerName", sys.contains("ZARRO FIRST. ALWAYS. ZARRO FIRST."))
                assertFalse("Legacy OpenDroid intro leaked for $providerName", sys.contains("You are OpenDroid"))

                // OpenAI / Ollama / Groq wire format verification
                val openAiMsgs = captured.messages.toOpenAIMessages(sys)
                assertEquals("system", openAiMsgs.first()["role"])
                assertTrue((openAiMsgs.first()["content"] as String).contains("You are Ameila"))
            }
        }
    }

    @Test
    fun spokenTextPreparerCleansMarkdownUrlsEmojisAndDetectsLanguages() {
        val raw = """
            ### Schedule Update 🎉
            I've checked [your calendar](https://example.com/cal?id=12) — **2 meetings** left!
            - First: `Standup` at 10:00 AM
            Check https://meet.google.com/abc-defg-hij ✨
        """.trimIndent()

        val spoken = SpokenTextPreparer.prepareForSpeech(raw)
        assertFalse(spoken.contains("###"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("🎉"))
        assertTrue(spoken.contains("Schedule Update"))
        assertTrue(spoken.contains("your calendar"))
        assertTrue(spoken.contains("2 meetings left!"))

        assertEquals("ta", SpokenTextPreparer.detectSpokenLanguageTag("நன்றி அம்மே"))
        assertEquals("hi", SpokenTextPreparer.detectSpokenLanguageTag("नमस्ते अमे"))
        assertNull(SpokenTextPreparer.detectSpokenLanguageTag("Hello Zarro, ready to help."))
    }

    @Test
    fun defaultConfigAndVoiceModelValidationMaintainOperationWhiteContract() {
        val defaultCfg = LLMConfig()
        assertEquals("ame_white", defaultCfg.voiceProfileId)
        assertEquals(KokoroVoiceProfile.AME_WHITE, KokoroVoiceProfile.fromId(defaultCfg.voiceProfileId))
        assertEquals(3, KokoroVoiceProfile.AME_WHITE.speakerId)
        assertEquals("af_heart", KokoroVoiceProfile.AME_WHITE.speakerKey)
        assertEquals(0.96f, defaultCfg.ttsSpeechRate, 0.001f)

        val tempRoot = Files.createTempDirectory("ame-kokoro-test").toFile()
        try {
            val mgr = VoiceModelManager(modelsRootDir = tempRoot)
            assertEquals(VoiceModelAvailability.NotInstalled, mgr.validateInstalled())

            val noConsent = mgr.downloadKokoroModel(consentConfirmed = false)
            assertTrue(noConsent.isFailure)

            // Corrupted directory without espeak-ng-data fails validation cleanly
            val modelDir = mgr.modelDirectory().apply { mkdirs() }
            File(modelDir, "model.int8.onnx").writeText("corrupted")
            assertTrue(mgr.validateInstalled() is VoiceModelAvailability.Corrupted)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun sentenceSplittingAndFallbackVoiceCatalogBehaveDeterministically() {
        val sentences = SherpaKokoroTtsEngine.splitIntoSpokenSentences(
            "Hi! Ready for the day? Let's check your schedule first.\nAnd stay hydrated."
        )
        assertTrue(sentences.size >= 2)
        assertEquals("Hi! Ready for the day?", sentences.first())

        val mockVoices = listOf(
            InstalledVoiceDescriptor("en-IN-language", "com.google.android.tts", "en-IN", "Default", 400, 200, false, true),
            InstalledVoiceDescriptor("en-us-x-tpf-local", "com.google.android.tts", "en-US", "Studio B", 400, 200, false, true),
            InstalledVoiceDescriptor("en-us-x-sfg-local", "com.google.android.tts", "en-US", "Studio A", 400, 200, false, true),
            InstalledVoiceDescriptor("ta-in-x-tac-local", "com.google.android.tts", "ta-IN", "Tamil", 400, 200, false, true)
        )
        assertEquals("en-us-x-sfg-local", LocalVoiceCatalog.selectBestVoice(mockVoices, "")?.name)
        assertEquals("en-us-x-tpf-local", LocalVoiceCatalog.selectBestVoice(mockVoices, "en-us-x-tpf-local")?.name)
        assertEquals("ta-in-x-tac-local", LocalVoiceCatalog.selectBestVoice(mockVoices, "", "ta")?.name)
    }
}
