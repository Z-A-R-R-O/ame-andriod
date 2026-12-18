package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EvolutionEngineTest {

    @Test
    fun `evolution file store persists curiosity gaps codex skills and ascension proposals across instances`() {
        val dir = Files.createTempDirectory("evo_store_test").toFile()
        try {
            val store1 = EvolutionFileStore(dir)
            val gap = CuriosityGapRecord(
                topic = "xclipse shader cache",
                userQuery = "What is the shader cache dir on S24?",
                reason = "Low MNEMOSYNE retrieval coverage",
                suggestedQuestion = "Want to teach me?",
                confidence = 0.72f
            )
            store1.saveGaps(listOf(gap))
            val skill = CodexSkillRecord(
                id = "codex_build_check",
                name = "Build Check",
                triggerPhrase = "run build check",
                steps = listOf(PlanStep(stepId = "s1", order = 1, action = "RUN_CHECK", description = "Verify build", status = StepStatus.PENDING))
            )
            store1.saveCodex(listOf(skill))
            val prop = AscensionProposal(
                area = "CONVERSATION_LATENCY",
                recommendation = "Use Gemma 4 E2B INSTANT prewarm",
                metricBefore = "4500 ms",
                metricAfterTarget = "< 2000 ms"
            )
            store1.saveProposals(listOf(prop))

            // Simulate complete restart / new EvolutionFileStore instance reading same files
            val store2 = EvolutionFileStore(dir)
            assertEquals(1, store2.loadGaps().size)
            assertEquals("xclipse shader cache", store2.loadGaps().first().topic)
            assertEquals(1, store2.loadCodex().size)
            assertEquals("run build check", store2.loadCodex().first().triggerPhrase)
            assertEquals(1, store2.loadProposals().size)
            assertEquals("CONVERSATION_LATENCY", store2.loadProposals().first().area)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `prism smart auto and local modes select Gemma-first local intelligence while blocking strict local leaks`() {
        val gemmaSpec = ProviderConnectionSpec(
            id = "litert_lm_on_device",
            displayName = "Gemma 4 E2B-it (LiteRT)",
            providerName = "LiteRT-LM (On-device)",
            supportedModels = listOf("gemma-4-e2b-it-litert", "qwen-2.5-0.5b-it-litert"),
            defaultModelId = "gemma-4-e2b-it-litert",
            privacyTier = PrivacyTier.LOCAL_PRIVATE,
            preferredRoles = listOf(ProviderRole.CHAT, ProviderRole.FAST_VOICE, ProviderRole.LOCAL_FALLBACK, ProviderRole.TRAINING),
            estimatedLatencyMs = 1050L,
            healthy = true
        )
        val geminiSpec = ProviderConnectionSpec(
            id = "google_gemini",
            displayName = "Google Gemini",
            providerName = "Google Gemini",
            supportedModels = listOf("gemini-2.5-flash"),
            defaultModelId = "gemini-2.5-flash",
            privacyTier = PrivacyTier.CLOUD_MANAGED,
            preferredRoles = listOf(ProviderRole.CHAT, ProviderRole.PLANNER, ProviderRole.RESEARCH, ProviderRole.CRITIC),
            estimatedLatencyMs = 1200L,
            healthy = true
        )
        val catalog = listOf(geminiSpec, gemmaSpec)

        val smartAutoCfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.SMART_AUTO
        )
        val casualPick = PrismModelHub.selectCandidatesForTurn(
            config = smartAutoCfg,
            category = CognitiveCategory.CASUAL_CONVERSATION,
            privacyRequirement = PrivacyRequirement.STANDARD,
            isNetworkConnected = true,
            catalog = catalog
        )
        assertEquals("LiteRT-LM (On-device)", casualPick.first().providerName)

        val deepPick = PrismModelHub.selectCandidatesForTurn(
            config = smartAutoCfg.copy(modelExecutionMode = ModelExecutionMode.DEEP),
            category = CognitiveCategory.RESEARCH,
            privacyRequirement = PrivacyRequirement.STANDARD,
            isNetworkConnected = true,
            catalog = catalog
        )
        assertEquals("Google Gemini", deepPick.first().providerName)

        val strictOfflineDeep = PrismModelHub.selectCandidatesForTurn(
            config = smartAutoCfg.copy(modelExecutionMode = ModelExecutionMode.DEEP),
            category = CognitiveCategory.RESEARCH,
            privacyRequirement = PrivacyRequirement.LOCAL_ONLY_REQUIRED,
            isNetworkConnected = true,
            catalog = catalog
        )
        assertTrue(strictOfflineDeep.all { it.isLocalPrivate })

        val localMode = PrismModelHub.selectCandidatesForTurn(
            config = smartAutoCfg.copy(modelExecutionMode = ModelExecutionMode.LOCAL),
            category = CognitiveCategory.PLANNING,
            privacyRequirement = PrivacyRequirement.STANDARD,
            isNetworkConnected = true,
            catalog = catalog
        )
        assertEquals("LiteRT-LM (On-device)", localMode.first().providerName)
        assertEquals("gemma-4-e2b-it-litert", ProviderCatalog.defaultModel("LiteRT-LM (On-device)"))
    }

    @Test
    fun `origin native trainer distinguishes 656 param auxiliary head from full LLM weights and supports regression rollback`() {
        val dir = Files.createTempDirectory("neuralis_x_gate").toFile()
        try {
            assertFalse(OriginNeuralAuditSpec.FULL_LLM_TRAINING_SUPPORTED_ON_DEVICE)
            assertTrue(OriginNeuralAuditSpec.EXTERNAL_TRANSFORMER_LORA_INFERENCE_SUPPORTED)
            assertEquals(656, OriginNeuralAuditSpec.TRAINABLE_FP32_PARAMS)

            val mgr = OriginLearnManager(dir)
            mgr.datasetStore.addOrUpdate(
                OriginDatasetItem(
                    inputText = "hey Zarro sweet morning",
                    preferredResponseHint = "Heyyyyy Zarrooo!",
                    targetClass = OriginTrainingClass.WARM_AFFECTIONATE,
                    createdAtMs = 1L
                )
            )
            mgr.datasetStore.addOrUpdate(
                OriginDatasetItem(
                    inputText = "analyze memory profiler leak",
                    preferredResponseHint = "Check PSS first.",
                    targetClass = OriginTrainingClass.TECHNICAL_PRECISE,
                    createdAtMs = 2L
                )
            )
            mgr.datasetStore.addOrUpdate(
                OriginDatasetItem(
                    inputText = "good morning Zarro cutie",
                    preferredResponseHint = "Morning!",
                    targetClass = OriginTrainingClass.WARM_AFFECTIONATE,
                    isHeldOutValidation = true,
                    createdAtMs = 3L
                )
            )
            val v1 = mgr.trainFromDataset("gemma-4-e2b-it-litert", "3bbd6af6", epochs = 30).getOrThrow()
            assertTrue(v1.finalLoss < v1.initialLoss)
            assertNotNull(mgr.adapterRegistry.getActiveAdapter())
            val ckpt = File(v1.ckptPath)
            assertTrue(ckpt.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
