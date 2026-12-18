package com.opendroid.ai.core.cognition

import android.os.Debug
import android.os.PowerManager
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.OmniVoiceGenerationMode
import com.opendroid.ai.core.voice.ResonanceIdentityCatalog
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Physical Samsung Galaxy S24 (SM-S921B, Exynos 2400 / Xclipse 940 GPU) qualification for
 * AME PROJECT EVOLUTION II using an isolated Room database so owner data is never contaminated.
 */
@RunWith(AndroidJUnit4::class)
class Evolution2S24QualificationTest {

    companion object {
        private const val TAG = "EVOLUTION2_S24"
    }

    @Test
    fun qualifyEvolution2IsolatedEndToEndOnGalaxyS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val origin = entry.originLocalEngine()
        val liteRt = entry.liteRTLMProvider()
        val omniVoice = entry.omniVoiceTtsEngine()
        val settingsRepo = entry.settingsRepository()
        val liveEvo = entry.evolutionEngine()
        val aoraExp = entry.aoraExperienceController()

        val dbName = "evolution2_s24_isolated_test.db"
        ctx.deleteDatabase(dbName)
        val isolatedDb = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbName)
            .build()

        val isolatedMnemosyne = MnemosyneUltraEngine(isolatedDb.mnemosyneDao())
        val isolatedDream = DreamConsolidator(isolatedDb.mnemosyneDao(), isolatedMnemosyne)
        val evo = EvolutionEngine(
            context = ctx,
            mnemosyne = isolatedMnemosyne,
            macroDao = isolatedDb.macroDao(),
            evolutionDao = isolatedDb.evolutionDao(),
            originLocalEngine = origin,
            dreamConsolidator = isolatedDream,
            settingsRepository = settingsRepo,
            okHttpClient = OkHttpClient()
        )

        val dummyCkpt = File(ctx.cacheDir, "evo2_signed_ckpt_test.bin").apply { writeText("signed-gemma4-peft-bytes") }
        try {
            // ── 1. CURIOSITY ULTRA (no fabricated confidence + 7 categories) ──────────────
            val gap = evo.evaluateCuriosityGap(
                userQuery = "What is Zarro's secret telescope lens codename ORB-7?",
                retrievedMemories = emptyList(),
                modelReply = "I haven't learned Zarro's ORB-7 lens details yet."
            )
            assertNotNull("Expected CURIOSITY gap", gap)
            assertEquals(CuriosityUncertaintyType.MISSING_PERSONAL_INFO.name, gap!!.gapCategory)
            assertNull("Must not store fake heuristic confidence", gap.uncalibratedScore)

            // ── 2. MENTOR ULTRA transactional quiz & supervised practice gating ───────────
            val session = evo.startTeachingSession("S24 Telescope Check", modality = "TEXT", targetType = "PROCEDURAL_SKILL")
            evo.addTeachingStep(session.sessionId, "CHECK_WEATHER", "Inspect cloud cover for {city}", "weather")
            evo.answerFollowUp(session.sessionId, "Which city?", "Bengaluru")
            val blockedPractice = evo.runSupervisedPractice(session.sessionId, triggerPhrase = "telescope check", practiceSucceeded = true)
            assertEquals(MentorSessionStage.ACTIVE.name, blockedPractice?.stage)

            val quizFail = evo.submitUnderstandingQuiz(session.sessionId, "Check weather first?", ownerConfirmedCorrect = false)
            assertEquals(MentorSessionStage.UNDERSTANDING_QUIZ.name, quizFail?.stage)

            val quizPass = evo.submitUnderstandingQuiz(session.sessionId, "Check weather for {city}", ownerConfirmedCorrect = true)
            assertEquals(MentorSessionStage.SUPERVISED_PRACTICE.name, quizPass?.stage)

            val learned = evo.runSupervisedPractice(session.sessionId, triggerPhrase = "telescope check", practiceSucceeded = true)
            assertEquals(MentorSessionStage.VERIFIED_LEARNED.name, learned?.stage)

            // ── 3. CODEX ULTRA dry-run, negation, ambiguity, revision & rollback ─────────
            val taughtSkill = evo.matchCodexSkill("please run telescope check city=Bengaluru")
            assertNotNull(taughtSkill)
            val negMatch = evo.matchCodexSkillDetailed("don't run telescope check")
            assertTrue(negMatch is CodexMatchOutcome.Negated)

            val badDry = evo.dryRunCodexSkill(taughtSkill!!.id, emptyMap())
            assertFalse("Missing {city} param must fail dry-run", badDry.runnable)
            val goodDry = evo.dryRunCodexSkill(taughtSkill.id, mapOf("city" to "Bengaluru"))
            assertTrue("Dry-run with {city} should pass", goodDry.runnable)

            val rev2 = evo.createCodexRevision(
                taughtSkill.id,
                taughtSkill.steps + PlanStep(stepId = "s2", order = 2, action = "SPEAK", description = "Announce verdict", status = StepStatus.PENDING)
            )
            assertNotNull(rev2)
            assertTrue(evo.promoteCodexRevision(taughtSkill.id, rev2!!.revisionId, evalPassRate = 0.50f, evalLatencyMs = 200L).isFailure)
            assertTrue(evo.promoteCodexRevision(taughtSkill.id, rev2.revisionId, evalPassRate = 0.95f, evalLatencyMs = 120L).isSuccess)
            assertEquals(2, evo.matchCodexSkill("telescope check")?.activeVersion)
            assertTrue(evo.rollbackCodexSkill(taughtSkill.id).isSuccess)
            assertEquals(1, evo.matchCodexSkill("telescope check")?.activeVersion)

            // ── 4. OpenJarvis trace mining into unauthorized candidate skill ─────────────
            repeat(3) { idx ->
                evo.recordTurnOutcome(
                    modelId = "gemma-4-e2b-it-litert",
                    providerName = "LiteRT-LM (On-device)",
                    latencyMs = 520L + idx,
                    succeeded = true,
                    userIntent = "morning digest",
                    toolCalls = listOf("FETCH_CALENDAR", "SUMMARIZE_NOTES")
                )
            }
            val discovered = evo.runOpenJarvisTraceSkillDiscovery(minFrequency = 3)
            assertTrue("Expected OpenJarvis candidate discovered", discovered.isNotEmpty())
            assertFalse("Trace-discovered skill must NOT auto-authorize", discovered.first().authorized)

            // ── 5. MNEMOSYNE AES-256-GCM encrypted backup & tamper test ──────────────────
            assertTrue(
                evo.teachFactOrCorrection(
                    logicalKey = "owner:lens:orb7",
                    factContent = "Zarro's ORB-7 lens is a 200mm monochrome astro doublet.",
                    category = MnemosyneCategory.SEMANTIC,
                    localOnly = true
                )
            )
            val memHits = isolatedMnemosyne.queryHybrid("ORB-7 lens doublet", maxResults = 5, allowLocalOnlyMemories = true).items
            assertTrue(memHits.any { it.entity.content.contains("astro doublet") })

            val backupJson = evo.exportEncryptedEvolutionBackup("S24ZarroPass99!").getOrThrow()
            assertTrue(evo.restoreEncryptedEvolutionBackup(backupJson, "WrongPass").isFailure)
            val restored = evo.restoreEncryptedEvolutionBackup(backupJson, "S24ZarroPass99!").getOrThrow()
            assertTrue(restored.restoredMemories >= 1 && restored.restoredSkills >= 1)

            // ── 6. SCHOLAR SSRF check on Android runtime ─────────────────────────────────
            assertTrue(evo.researchResourceAndDistill("ssrf", "http://127.0.0.1:8080/secret").isFailure)
            assertTrue(evo.researchResourceAndDistill("private", "http://169.254.169.254/latest").isFailure)

            // ── 7. NEURALIS X HMAC manifest verification ─────────────────────────────────
            val ckptSha = sha256Hex(dummyCkpt)
            val manifest = NeuralCheckpointManifest(
                checkpointId = "gemma4_e2b_s24_v1",
                checkpointKind = "EXTERNAL_GEMMA4_PEFT_LORA",
                baseModelId = "gemma-4-e2b-it-litert",
                baseModelSha256 = "3bbd6af6",
                artifactSha256 = ckptSha,
                consentVerified = true,
                heldOutSamples = 4,
                heldOutBaselineScore = 0.72f,
                heldOutCandidateScore = 0.85f,
                behavioralEvalScore = 0.88f,
                hmacSha256 = ""
            )
            val secret = "s24-neuralis-hmac"
            val signedManifest = manifest.copy(
                hmacSha256 = NeuralisManifestVerifier.computeHmacSha256Hex(manifest.signingPayload(), secret)
            )
            val validGate = evo.verifyAndGateSignedManifest(
                manifestJson = kotlinx.serialization.json.Json.encodeToString(NeuralCheckpointManifest.serializer(), signedManifest),
                hmacSecret = secret,
                artifactFile = dummyCkpt,
                expectedBaseModelSha256 = "3bbd6af6"
            )
            assertTrue("Signed manifest should pass gate: ${validGate.note}", validGate.accepted)

            val tamperedGate = evo.verifyAndGateSignedManifest(
                manifestJson = kotlinx.serialization.json.Json.encodeToString(
                    NeuralCheckpointManifest.serializer(),
                    signedManifest.copy(heldOutCandidateScore = 0.99f)
                ),
                hmacSecret = secret,
                artifactFile = dummyCkpt,
                expectedBaseModelSha256 = "3bbd6af6"
            )
            assertFalse("Tampered manifest score must fail HMAC check", tamperedGate.accepted)

            // ── 8. ORIGIN X: Gemma 4 E2B shader cache + cold/warm + ANGELIC II co-residency ─
            liteRt.releaseEngine()
            val sysPrompt = AmeIdentityCore.buildFastConversationPrompt(
                autoModeLabel = "LOCAL",
                relevantContext = memHits.joinToString("\n") { it.entity.content },
                userName = "Zarro",
                activeProvider = "LiteRT-LM (On-device)",
                activeModel = "gemma-4-e2b-it-litert"
            )
            val (coldEnv, coldRep) = origin.streamAndMeasure(
                promptText = "What is Zarro's ORB-7 lens? Answer briefly.",
                systemPrompt = sysPrompt,
                messages = listOf(ChatMessage(id = "e2_cold", text = "What is Zarro's ORB-7 lens?", sender = ChatMessage.Sender.USER)),
                modelId = "gemma-4-e2b-it-litert"
            )
            val (warmEnv, warmRep) = origin.streamAndMeasure(
                promptText = "Say hi Zarro in 4 words.",
                systemPrompt = sysPrompt,
                messages = listOf(ChatMessage(id = "e2_warm", text = "Say hi Zarro in 4 words.", sender = ChatMessage.Sender.USER)),
                modelId = "gemma-4-e2b-it-litert"
            )
            val gemmaBackend = liteRt.lastInitializedBackend
            val gemmaInitMs = liteRt.lastInitializeDurationMs
            val (cacheFiles, cacheBytes) = liteRt.shaderCacheStats("gemma-4-e2b-it-litert")
            assertTrue("Expected non-empty Gemma reply", coldEnv.displayText.isNotBlank() && warmEnv.displayText.isNotBlank())

            val voiceRes = omniVoice.synthesizeForAudition(
                text = warmEnv.displayText.take(80),
                identityId = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
                mode = OmniVoiceGenerationMode.AUTO
            )

            // Also verify dynamic EDGE receives live EvolutionEngine events (isolated via clearActiveEdgeActivity)
            liveEvo.evaluateCuriosityGap(
                userQuery = "Steps to calibrate edge lighting?",
                retrievedMemories = emptyList(),
                modelReply = "I haven't learned that workflow yet.",
                privacyRequirement = PrivacyRequirement.LOCAL_ONLY_REQUIRED
            )
            delay(120L)
            val edgeLabelAfterCurious = aoraExp.experience.value.activeLearningLabel
            liveEvo.clearActiveEdgeActivity()
            aoraExp.completeTask("evo_curious", succeeded = true)

            // Check switch to emergency Qwen fallback & release cleanly
            liteRt.releaseEngine()
            val (qwenEnv, qwenRep) = origin.streamAndMeasure(
                promptText = "Reply OK Zarro.",
                systemPrompt = sysPrompt,
                messages = listOf(ChatMessage(id = "e2_qwen", text = "Reply OK Zarro.", sender = ChatMessage.Sender.USER)),
                modelId = "qwen-2.5-0.5b-it-litert"
            )
            assertTrue(qwenEnv.displayText.isNotBlank())
            liteRt.releaseEngine()
            assertFalse(liteRt.isEngineResident())

            // ── 9. DREAM idle check + AORA hardware audit ────────────────────────────────
            val dreamOk = evo.runDreamConsolidationIfSafe(
                audioState = AudioSessionState.STANDBY,
                thermalStatus = PowerManager.THERMAL_STATUS_NONE,
                batteryPercent = 85,
                lowMemory = false
            )
            assertTrue(dreamOk.executed)

            val hwAudit = AoraHardwareCapabilityAudit.inspect(ctx)
            val memInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memInfo)
            val totalPssMb = memInfo.totalPss / 1024.0

            delay(80L)
            Log.i(
                TAG,
                "EVOLUTION2_S24 PASS gemmaBackend=$gemmaBackend gemmaInitMs=$gemmaInitMs " +
                    "qwenBackend=${liteRt.lastInitializedBackend} " +
                    "coldTtftMs=${coldRep.coldTtftMs} coldTotalMs=${coldRep.totalMs} " +
                    "warmTtftMs=${warmRep.coldTtftMs} warmTotalMs=${warmRep.totalMs} " +
                    "qwenTotalMs=${qwenRep.totalMs} shaderFiles=$cacheFiles shaderBytes=$cacheBytes " +
                    "angelicMs=${voiceRes.wallSynthMs} angelicRtf=${voiceRes.rtf} angelicSamples=${voiceRes.samples.size} " +
                    "edgeLabel='$edgeLabelAfterCurious' pssMb=${"%.1f".format(totalPssMb)} " +
                    "overlayPerm=${AoraHardwareCapabilityAudit.canDrawOverlays(ctx)} " +
                    "battUnrestricted=${hwAudit.ignoringBatteryOptimizations} assistantRole=${hwAudit.isDefaultAssistant} " +
                    "soundTriggerPublic=${hwAudit.hardwareSoundTriggerAccessibleToThirdParty} micPerm=${hwAudit.micPermissionGranted}"
            )
        } finally {
            liteRt.releaseEngine()
            dummyCkpt.delete()
            isolatedDb.close()
            ctx.deleteDatabase(dbName)
        }
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
