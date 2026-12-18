package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class PrismAndOriginTest {

    private class FakeProvider(
        override val name: String,
        private val delayMs: Long = 5L,
        private val reply: String = "Hi Zarro!",
        private val shouldFail: Boolean = false,
        private val onCancelledFlag: AtomicBoolean? = null
    ) : LLMProvider {
        override val availableModels: List<String> = listOf("$name-model")

        override suspend fun complete(request: LLMRequest): LLMResponse {
            try {
                if (delayMs > 0) delay(delayMs)
            } catch (c: CancellationException) {
                onCancelledFlag?.set(true)
                throw c
            }
            if (shouldFail) throw IllegalStateException("$name boom")
            return LLMResponse(
                content = reply,
                tokensUsed = 25,
                model = request.model ?: "$name-model",
                provider = name,
                latencyMs = delayMs
            )
        }

        override fun streamComplete(request: LLMRequest): Flow<String> = flow {
            try {
                if (delayMs > 0) delay(delayMs)
            } catch (c: CancellationException) {
                onCancelledFlag?.set(true)
                throw c
            }
            if (shouldFail) throw IllegalStateException("$name boom")
            emit(reply)
        }
        override suspend fun isAvailable(): Boolean = !shouldFail
    }

    private fun sampleCatalog(): List<ProviderConnectionSpec> = listOf(
        ProviderConnectionSpec(
            id = "groq",
            displayName = "Groq",
            providerName = "Groq",
            enabled = true,
            healthy = true,
            defaultModelId = "llama-3.3-70b-versatile",
            privacyTier = PrivacyTier.CLOUD_MANAGED,
            estimatedLatencyMs = 200L,
            preferredRoles = listOf(ProviderRole.FAST_VOICE, ProviderRole.CHAT)
        ),
        ProviderConnectionSpec(
            id = "google_gemini",
            displayName = "Google Gemini",
            providerName = "Google Gemini",
            enabled = true,
            healthy = true,
            defaultModelId = "gemini-2.5-flash",
            privacyTier = PrivacyTier.CLOUD_MANAGED,
            estimatedLatencyMs = 600L,
            preferredRoles = listOf(ProviderRole.CHAT, ProviderRole.PLANNER)
        ),
        ProviderConnectionSpec(
            id = "litert_lm_on_device",
            displayName = "ORIGIN (LiteRT-LM)",
            providerName = "LiteRT-LM (On-device)",
            enabled = true,
            healthy = true,
            defaultModelId = "qwen-2.5-0.5b-it-litert",
            privacyTier = PrivacyTier.LOCAL_PRIVATE,
            estimatedLatencyMs = 450L,
            preferredRoles = listOf(ProviderRole.LOCAL_FALLBACK, ProviderRole.CHAT, ProviderRole.TRAINING)
        )
    )

    @Test
    fun `local only mode enforces strict offline privacy and never selects cloud providers`() {
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.LOCAL_ONLY
        )
        val candidates = PrismModelHub.selectCandidatesForTurn(
            config = cfg,
            category = CognitiveCategory.CASUAL_CONVERSATION,
            privacyRequirement = PrivacyRequirement.STANDARD,
            isNetworkConnected = true,
            catalog = sampleCatalog()
        )
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { it.isLocalPrivate })
    }

    @Test
    fun `race mode selects fastest valid responder and cancels slower contenders`() = runBlocking {
        val slowCancelled = AtomicBoolean(false)
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "Groq" -> FakeProvider("Groq", delayMs = 20L, reply = "Heeyyy Zarro! Fast response here!")
                "Google Gemini" -> FakeProvider("Google Gemini", delayMs = 2_000L, reply = "Slow response", onCancelledFlag = slowCancelled)
                else -> FakeProvider("LiteRT-LM (On-device)", delayMs = 1_500L, reply = "Local slow")
            }
        }
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.RACE,
            budgetGuardConfig = BudgetGuardConfig(maxCallsPerTurn = 3)
        )

        val result = engine.orchestrateTurn(
            config = cfg,
            systemPrompt = "You are Ameila.",
            messages = listOf(ChatMessage(id = "u1", text = "Hey", sender = ChatMessage.Sender.USER)),
            catalogOverride = sampleCatalog()
        )

        assertEquals(ModelExecutionMode.RACE, result.modeUsed)
        assertEquals("Groq", result.envelope.providerName)
        assertTrue(result.envelope.displayText.contains("Zarro"))
        assertTrue("Expected slow contender to be cancelled cleanly", slowCancelled.get())
    }

    @Test
    fun `council mode prefers higher evidence candidate and never uses OpenDroid robotic identity`() = runBlocking {
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "Groq" -> FakeProvider("Groq", delayMs = 10L, reply = "As an AI, I am OpenDroid and cannot say.")
                "Google Gemini" -> FakeProvider(
                    name = "Google Gemini",
                    delayMs = 15L,
                    reply = "Certainly! Your Galaxy S24 uses Exynos 2400 with Xclipse 940 GPU and handles local Kokoro/OmniVoice synthesis cleanly."
                )
                else -> FakeProvider("LiteRT-LM (On-device)", delayMs = 12L, reply = "Short.")
            }
        }
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.COUNCIL,
            budgetGuardConfig = BudgetGuardConfig(maxCallsPerTurn = 3)
        )

        val result = engine.orchestrateTurn(
            config = cfg,
            systemPrompt = "You are Ameila inside AME.",
            messages = listOf(ChatMessage(id = "u1", text = "Summarize S24 voice", sender = ChatMessage.Sender.USER)),
            catalogOverride = sampleCatalog()
        )

        assertEquals(ModelExecutionMode.COUNCIL, result.modeUsed)
        assertEquals("Google Gemini", result.envelope.providerName)
        assertFalse(result.envelope.displayText.startsWith("Certainly!"))
        assertTrue(result.attributionSummary.contains("Council"))
    }

    @Test
    fun `failover mode recovers automatically when primary fails`() = runBlocking {
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "Google Gemini" -> FakeProvider("Google Gemini", shouldFail = true)
                else -> FakeProvider("LiteRT-LM (On-device)", reply = "Hi Zarro, ORIGIN offline fallback got this!")
            }
        }
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.FAILOVER,
            fallbackProviders = listOf("LiteRT-LM (On-device)")
        )

        val result = engine.orchestrateTurn(
            config = cfg,
            systemPrompt = "You are Ameila.",
            messages = listOf(ChatMessage(id = "u1", text = "Hello", sender = ChatMessage.Sender.USER)),
            catalogOverride = sampleCatalog()
        )

        assertTrue(result.usedFailover)
        assertEquals("LiteRT-LM (On-device)", result.envelope.providerName)
        assertTrue(result.envelope.displayText.contains("ORIGIN"))
    }

    @Test
    fun `smart auto hybrid and parallel modes complete cleanly with simulated test doubles`() = runBlocking {
        // NOTE: Uses explicit FakeProvider test doubles; physical hardware results are verified in NeuralisFullQualificationS24InstrumentedTest.
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "LiteRT-LM (On-device)" -> FakeProvider(
                    name = name,
                    delayMs = 10L,
                    reply = "Heeyyy Zarro! Local ORIGIN draft verified."
                )
                "Google Gemini" -> FakeProvider(
                    name = name,
                    delayMs = 20L,
                    reply = "Heeyyy Zarro! Cloud Gemini verified with detailed reasoning and safety."
                )
                else -> FakeProvider(name = name, delayMs = 25L, reply = "Anthropic verified.")
            }
        }
        val userMsg = listOf(ChatMessage(id = "u_all", text = "Hi Ameila, plan my day cleanly.", sender = ChatMessage.Sender.USER))
        for (mode in listOf(ModelExecutionMode.SMART_AUTO, ModelExecutionMode.HYBRID, ModelExecutionMode.PARALLEL)) {
            val cfg = LLMConfig(
                activeProvider = "Google Gemini",
                modelExecutionMode = mode,
                fallbackProviders = listOf("Anthropic Claude", "LiteRT-LM (On-device)")
            )
            val res = engine.orchestrateTurn(
                config = cfg,
                systemPrompt = "You are Ameila inside AME.",
                messages = userMsg,
                catalogOverride = sampleCatalog()
            )
            assertEquals(mode, res.modeUsed)
            assertTrue("Expected non-empty response for [SIMULATED_TEST_DOUBLES] $mode", res.envelope.displayText.isNotBlank())
            assertTrue("Expected at least 1 candidate outcome for $mode", res.outcomes.isNotEmpty())
        }
    }

    @Test
    fun `flash v streaming race emits fastest provider chunks immediately and cancels slow competitor`() = runBlocking {
        val slowCancelled = AtomicBoolean(false)
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "Groq" -> FakeProvider(
                    name = name,
                    delayMs = 20L,
                    reply = "Hi Zarro! Streaming fast response."
                )
                else -> FakeProvider(
                    name = name,
                    delayMs = 5_000L,
                    reply = "Slow response that should cancel.",
                    onCancelledFlag = slowCancelled
                )
            }
        }
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.RACE,
            fallbackProviders = listOf("Groq")
        )
        val streamedChunks = mutableListOf<String>()
        val t0 = System.currentTimeMillis()
        val result = engine.orchestrateStreamingTurn(
            config = cfg,
            systemPrompt = "You are Ameila inside AME.",
            messages = listOf(ChatMessage(id = "u_race", text = "Say hi quickly", sender = ChatMessage.Sender.USER)),
            catalogOverride = sampleCatalog(),
            onChunk = { chunk -> streamedChunks += chunk }
        )
        val elapsedMs = System.currentTimeMillis() - t0

        assertEquals(ModelExecutionMode.RACE, result.modeUsed)
        assertEquals("Groq", result.envelope.providerName)
        assertEquals(listOf("Hi Zarro! Streaming fast response."), streamedChunks)
        assertTrue("RACE should return cleanly after fast winner without awaiting 5s loser (took ${elapsedMs}ms)", elapsedMs < 2_000L)
        assertTrue("Slow competitor must be cancelled after winner claims ownership", slowCancelled.get())
    }

    @Test
    fun `flash v streaming hybrid streams fast cloud lead without blocking on slow local fallback`() = runBlocking {
        val engine = PrismOrchestrationEngine { name ->
            when (name) {
                "Google Gemini", "Groq" -> FakeProvider(
                    name = name,
                    delayMs = 15L,
                    reply = "Hey Zarro, instant cloud response ready!"
                )
                else -> FakeProvider(
                    name = name,
                    delayMs = 2_500L,
                    reply = "Slow local model reply."
                )
            }
        }
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.HYBRID,
            fallbackProviders = listOf("LiteRT-LM (On-device)")
        )
        val streamedChunks = mutableListOf<String>()
        val t0 = System.currentTimeMillis()
        val result = engine.orchestrateStreamingTurn(
            config = cfg,
            systemPrompt = "You are Ameila inside AME.",
            messages = listOf(ChatMessage(id = "u_hyb", text = "How are you?", sender = ChatMessage.Sender.USER)),
            catalogOverride = sampleCatalog(),
            onChunk = { chunk -> streamedChunks += chunk }
        )
        val elapsedMs = System.currentTimeMillis() - t0

        assertEquals(ModelExecutionMode.HYBRID, result.modeUsed)
        assertEquals("Hey Zarro, instant cloud response ready!", streamedChunks.joinToString(""))
        assertEquals("Hey Zarro, instant cloud response ready!", result.envelope.displayText)
        assertTrue("HYBRID streaming must not wait for 2.5s slow local candidate (took ${elapsedMs}ms)", elapsedMs < 1_500L)
    }
}
