package com.opendroid.ai.core.personality

import com.opendroid.ai.core.llm.CapturingProviderForIdentityTest
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.WrappedLLMProvider
import com.opendroid.ai.core.voice.PersonalDictionaryDefaults
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingInput
import com.opendroid.ai.core.voice.SpokenTextPreparer
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakeKeywordCatalog
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Operation TRUE SELF II verification:
 * Product = AME, Personality = Ameila (/əˈmeɪlə/, never autocorrected to Amelia).
 * Covers cloud/local/offline providers, voice vs. text, new vs. legacy sessions,
 * model switching, wake tokens, phonetic pronunciation, and assistant alias guards.
 */
class TrueSelf2IdentityTest {

    @Test
    fun officialIdentityConstantsPreserveProductAmeAndSpellingAmeila() {
        assertEquals("AME", AmeIdentityCore.PRODUCT_NAME)
        assertEquals("Ameila", AmeIdentityCore.PERSONAL_NAME)
        assertEquals("Ameila", AmeIdentityCore.NAME)
        assertEquals("she/her", AmeIdentityCore.PRONOUNS)
        assertTrue(AmeIdentityCore.RECOGNIZED_ALIASES.containsAll(listOf("AME", "Ame", "Amy")))
    }

    @Test
    fun enforceIdentityPromptUpgradesLegacySessionsAndPreservesTechnicalHelpers() {
        val v3Header = "[ame-identity-v3.0]\nIdentity: You are Ame (she/her), Zarro's personal AI assistant."
        val upgradedV3 = AmeIdentityCore.enforceIdentityPrompt(
            rawPrompt = "$v3Header\n\nCapabilities & Safety:\n- Keep helpful notes.",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash",
            userName = "Zarro"
        )
        assertTrue(upgradedV3.contains("[ame-identity-v4.0]"))
        assertTrue(upgradedV3.contains("You are Ameila"))
        assertTrue(upgradedV3.contains("inside AME"))
        assertTrue(upgradedV3.contains("Capabilities & Safety:"))
        assertFalse(upgradedV3.contains("[ame-identity-v3.0]"))

        val legacyGeneric = AmeIdentityCore.enforceIdentityPrompt(
            rawPrompt = "You are Gemini, a large language model trained by Google.",
            activeProvider = "Google Gemini",
            activeModel = "gemini-2.5-flash"
        )
        assertTrue(legacyGeneric.contains("You are Ameila"))
        assertFalse(legacyGeneric.contains("You are Gemini,"))

        val pingPrompt = "You are a speed test server. Respond with 'pong'."
        assertEquals(pingPrompt, AmeIdentityCore.enforceIdentityPrompt(pingPrompt))
    }

    @Test
    fun modelSwitchingAndOfflineSessionsMaintainConsistentIdentityAcrossCloudLocalVoiceAndText() = runBlocking {
        val providers = listOf(
            "Google Gemini" to "gemini-2.5-flash",
            "Anthropic Claude" to ProviderCatalog.defaultModel("Anthropic Claude"),
            "OpenAI" to "gpt-4o",
            "Ollama" to "qwen2.5:7b",
            "LiteRT-LM (On-device)" to ProviderCatalog.defaultModel("LiteRT-LM (On-device)")
        )

        val staleHistory = listOf(
            ChatMessage(id = "u1", text = "Who are you?", sender = ChatMessage.Sender.USER),
            ChatMessage(id = "a1", text = "I'm OpenDroid, and earlier I called myself Ame.", sender = ChatMessage.Sender.AGENT),
            ChatMessage(id = "u2", text = "What is your name and what app is this?", sender = ChatMessage.Sender.USER)
        )

        for (isCompactVoice in listOf(false, true)) {
            for ((providerName, modelId) in providers) {
                val cfg = LLMConfig(
                    activeProvider = providerName,
                    activeModel = modelId,
                    apiKeys = mapOf(providerName to "sk-test-token"),
                    ollamaUrl = "http://localhost:11434"
                )
                val resolvedModel = cfg.selectedModelFor(providerName)
                val delegate = CapturingProviderForIdentityTest(providerName)
                val wrapped = WrappedLLMProvider(
                    delegate = delegate,
                    configProvider = { cfg },
                    userNameProvider = { "Zarro" }
                )

                val prompt = if (isCompactVoice) {
                    AmeIdentityCore.buildFastConversationPrompt(
                        autoModeLabel = "OFF",
                        relevantContext = "Offline mode check",
                        userName = "Zarro",
                        activeProvider = providerName,
                        activeModel = resolvedModel
                    )
                } else {
                    ""
                }

                // Exercise both complete() and streamComplete() across provider switches
                wrapped.complete(
                    LLMRequest(
                        systemPrompt = prompt,
                        messages = staleHistory,
                        responseFormat = ResponseFormat.TEXT
                    )
                )
                val completeSys = delegate.lastCapturedRequest!!.systemPrompt
                assertTrue(completeSys.contains("You are Ameila"))
                assertTrue(completeSys.contains("inside AME"))
                assertTrue("Expected $resolvedModel in systemPrompt for $providerName", completeSys.contains(resolvedModel))

                wrapped.streamComplete(
                    LLMRequest(
                        systemPrompt = "You are Ame.",
                        messages = listOf(staleHistory.last()),
                        responseFormat = ResponseFormat.TEXT
                    )
                ).toList()
                val streamSys = delegate.lastCapturedRequest!!.systemPrompt
                assertTrue(streamSys.contains("You are Ameila"))
                assertTrue(streamSys.contains("AME"))
                assertFalse(streamSys.contains("You are Ame."))
            }
        }
    }

    @Test
    fun voicePronunciationAndWakeWordsSupportAmeilaWithoutAmeliaFalsePositives() {
        assertEquals(
            "Hi Zah-roh, I'm uh-may-la inside Ah-meh.",
            SpokenTextPreparer.applyKokoroCustomPronunciations("Hi Zarro, I'm Ameila inside AME.")
        )

        val engine = SpeechUnderstandingEngine()
        val addressed = engine.understand(
            SpeechUnderstandingInput(
                rawTranscript = "Hey Amelia, set a timer for ten minutes",
                personalDictionary = PersonalDictionaryDefaults.defaultEntries(),
                stripLeadingWakePrefix = false
            )
        )
        assertEquals("Hey Ameila, set a timer for ten minutes", addressed.normalizedTranscript)

        val thirdPersonHuman = engine.understand(
            SpeechUnderstandingInput(
                rawTranscript = "Call Amelia at 5 PM about dinner",
                personalDictionary = PersonalDictionaryDefaults.defaultEntries(),
                stripLeadingWakePrefix = false
            )
        )
        assertEquals("Call Amelia at 5 PM about dinner", thirdPersonHuman.normalizedTranscript)

        val tokensFile = File("src/main/assets/wake/zh-en-3m/tokens.txt")
        if (tokensFile.exists()) {
            val validTokens = tokensFile.readLines()
                .mapNotNull { it.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { t -> t.isNotEmpty() } }
                .toSet()
            for (mode in WakePhraseMode.entries) {
                val lines = WakeKeywordCatalog.buildKeywordLines(
                    WakeEngineConfig(phraseMode = mode, pronunciation = WakePronunciation.AH_MEH)
                )
                assertTrue("Mode $mode must produce keyword lines", lines.isNotEmpty())
                val invalid = WakeKeywordCatalog.validateKeywordTokens(lines, validTokens)
                assertTrue("Invalid tokens in $mode: $invalid", invalid.isEmpty())
            }
        }
    }
}
