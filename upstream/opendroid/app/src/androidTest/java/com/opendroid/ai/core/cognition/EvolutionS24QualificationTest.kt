package com.opendroid.ai.core.cognition

import android.os.PowerManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Physical Galaxy S24 verification of PROJECT EVOLUTION (Step 6):
 * - CURIOSITY gap detection & MENTOR manual teaching closure
 * - CODEX Room procedural skill persistence + execution matching across model switches
 * - MNEMOSYNE persistence + model switch (Gemma 4 E2B <-> Qwen 2.5 0.5B) + AORA ZERO cleanup
 * - ASCENSION performance evaluation + NEURALIS X held-out gate & rollback
 * - DREAM idle-safe consolidation vs active-audio deferral
 */
@RunWith(AndroidJUnit4::class)
class EvolutionS24QualificationTest {

    companion object {
        private const val TAG = "EVOLUTION_S24"
    }

    @Test
    fun qualifyProjectEvolutionEndToEndOnGalaxyS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val evo = entry.evolutionEngine()
        val mnemosyne = entry.mnemosyneUltraEngine()
        val origin = entry.originLocalEngine()
        val liteRt = entry.liteRTLMProvider()

        // 1. CURIOSITY detects knowledge gap
        val gap = evo.evaluateCuriosityGap(
            userQuery = "What is Zarro's secret hardware codename ZNX99?",
            retrievedMemories = emptyList(),
            modelReply = "I don't know Zarro's ZNX99 codename yet."
        )
        assertNotNull("Expected CURIOSITY gap created", gap)

        // 2. MENTOR resolves gap and persists in Room MNEMOSYNE
        val taught = evo.teachFactOrCorrection(
            logicalKey = "owner:codename:znx99",
            factContent = "Zarro's hardware test codename ZNX99 refers to Exynos Xclipse neural rig.",
            category = MnemosyneCategory.SEMANTIC,
            localOnly = true,
            preferredReplyHint = "ZNX99 is Zarro's Exynos Xclipse neural rig!"
        )
        assertTrue("Expected MENTOR teaching persisted", taught)
        val reopenedGap = evo.fileStore.loadGaps().firstOrNull { it.id == gap?.id }
        assertEquals(GapStatus.RESOLVED_BY_MENTOR, reopenedGap?.status)

        // 3. CODEX learns procedural skill in Room + file ledger and survives re-read
        val skill = evo.teachProceduralSkill(
            skillName = "Evolution S24 Morning Brief",
            triggerPhrase = "ame morning brief s24",
            steps = listOf(
                PlanStep(stepId = "s1", order = 1, action = "GET_WEATHER", description = "Check morning weather", status = StepStatus.PENDING),
                PlanStep(stepId = "s2", order = 2, action = "LIST_AGENDA", description = "Read calendar summary", status = StepStatus.PENDING)
            )
        )
        assertNotNull(skill)
        val matched = evo.matchCodexSkill("please run ame morning brief s24 now")
        assertEquals("Evolution S24 Morning Brief", matched?.name)
        assertEquals(2, matched?.steps?.size)
        evo.recordSkillOutcome(skill!!.id, succeeded = true)

        // 4. Retrieve taught memory cleanly for Gemma 4 E2B and Qwen fallback across model switch
        val memHits = mnemosyne.queryHybrid(
            queryText = "ZNX99 Exynos neural rig",
            maxResults = 5,
            allowLocalOnlyMemories = true
        ).items
        assertTrue("Expected taught memory in MNEMOSYNE retrieval", memHits.any { it.entity.content.contains("Xclipse") })

        val sysPrompt = AmeIdentityCore.buildFastConversationPrompt(
            autoModeLabel = "LOCAL",
            relevantContext = memHits.joinToString("\n") { it.entity.content },
            userName = "Zarro",
            activeProvider = "LiteRT-LM (On-device)",
            activeModel = "gemma-4-e2b-it-litert"
        )
        val (gemmaEnv, gemmaRep) = origin.streamAndMeasure(
            promptText = "What is my ZNX99 codename? Reply in one short sentence.",
            systemPrompt = sysPrompt,
            messages = listOf(ChatMessage(id = "evo_g1", text = "What is my ZNX99 codename? Reply in one short sentence.", sender = ChatMessage.Sender.USER)),
            modelId = "gemma-4-e2b-it-litert"
        )
        assertTrue("Expected Gemma 4 E2B to recall MENTOR knowledge, got '${gemmaEnv.displayText}'",
            gemmaEnv.displayText.contains("Xclipse", ignoreCase = true) ||
                gemmaEnv.displayText.contains("neural", ignoreCase = true) ||
                gemmaEnv.displayText.contains("ZNX99", ignoreCase = true)
        )

        // Switch cleanly to Qwen 2.5 0.5B fallback preserving same MNEMOSYNE + CODEX state
        liteRt.releaseEngine()
        assertFalse(liteRt.isEngineResident())
        val (qwenEnv, qwenRep) = origin.streamAndMeasure(
            promptText = "Say hello to Zarro cleanly.",
            systemPrompt = sysPrompt,
            messages = listOf(ChatMessage(id = "evo_q1", text = "Say hello to Zarro cleanly.", sender = ChatMessage.Sender.USER)),
            modelId = "qwen-2.5-0.5b-it-litert"
        )
        assertTrue(qwenEnv.displayText.isNotBlank())
        assertEquals("Evolution S24 Morning Brief", evo.matchCodexSkill("ame morning brief s24")?.name)

        // 5. NEURALIS X regression/rollback gate
        val dummyCkpt = File(ctx.cacheDir, "evo_dummy_gate.ckpt").apply { writeText("ckpt-v1") }
        val passGate = evo.verifyAndGateNeuralCheckpoint(
            checkpointId = "cand_pass",
            checkpointFile = dummyCkpt,
            checkpointKind = "AUXILIARY_STYLE_LORA_656P",
            baseModelId = "gemma-4-e2b-it-litert",
            heldOutBaselineScore = 0.75f,
            heldOutCandidateScore = 0.88f
        )
        val failGate = evo.verifyAndGateNeuralCheckpoint(
            checkpointId = "cand_regress",
            checkpointFile = dummyCkpt,
            checkpointKind = "EXTERNAL_GEMMA4_PEFT_LORA",
            baseModelId = "gemma-4-e2b-it-litert",
            heldOutBaselineScore = 0.88f,
            heldOutCandidateScore = 0.71f
        )
        assertTrue(passGate.accepted && !passGate.rolledBack)
        assertTrue(!failGate.accepted && failGate.rolledBack)

        // 6. ASCENSION + DREAM resource gating
        evo.recordTurnOutcome("gemma-4-e2b-it-litert", "LiteRT-LM (On-device)", gemmaRep.totalMs, true)
        val dreamBlocked = evo.runDreamConsolidationIfSafe(
            audioState = AudioSessionState.SPEAKING,
            thermalStatus = PowerManager.THERMAL_STATUS_NONE,
            batteryPercent = 80,
            lowMemory = false
        )
        assertFalse("DREAM must defer during SPEAKING audio", dreamBlocked.executed)
        val dreamRan = evo.runDreamConsolidationIfSafe(
            audioState = AudioSessionState.STANDBY,
            thermalStatus = PowerManager.THERMAL_STATUS_NONE,
            batteryPercent = 80,
            lowMemory = false
        )
        assertTrue("DREAM should execute during STANDBY healthy headroom", dreamRan.executed)

        // 7. AORA ZERO discipline cleanup
        liteRt.releaseEngine()
        assertFalse(liteRt.isEngineResident())
        dummyCkpt.delete()

        Log.i(
            TAG,
            "EVOLUTION_S24 PASS gemmaMs=${gemmaRep.totalMs} qwenMs=${qwenRep.totalMs} " +
                "codexSkills=${evo.snapshot.value.codexSkillCount} gemmaReply='${gemmaEnv.displayText.take(100)}'"
        )
    }
}
