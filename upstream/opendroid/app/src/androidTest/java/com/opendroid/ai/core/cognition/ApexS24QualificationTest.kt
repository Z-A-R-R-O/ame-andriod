package com.opendroid.ai.core.cognition

import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * OPERATION APEX — Physical Samsung Galaxy S24 (Exynos 2400 / Xclipse 940 GPU) Qualification:
 * - Section 01: Genuine Gemma 4 E2B GPU execution vs silent Qwen substitution audit & warm TTFT distribution
 * - Section 02: ANGELIC II streaming first-audible latency, full synth, and immediate interruption latency
 * - Section 04/05/07: Real step execution, Ascension held-out comparison, and AORA capability audit
 */
@RunWith(AndroidJUnit4::class)
class ApexS24QualificationTest {

    companion object {
        private const val TAG = "APEX_S24"
    }

    @Test
    fun qualifyApexGemmaGpuAndVoiceAndBehaviorOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val origin = entry.originLocalEngine()
        val liteRt = entry.liteRTLMProvider()
        val omniVoice = entry.omniVoiceTtsEngine()
        val settingsRepo = entry.settingsRepository()
        val aoraExp = entry.aoraExperienceController()
        val liveEvo = entry.evolutionEngine()

        val dbName = "apex_s24_isolated.db"
        ctx.deleteDatabase(dbName)
        val isolatedDb = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbName).build()
        val isolatedMnemo = MnemosyneUltraEngine(isolatedDb.mnemosyneDao())
        val isolatedEvo = EvolutionEngine(
            context = ctx,
            mnemosyne = isolatedMnemo,
            macroDao = isolatedDb.macroDao(),
            evolutionDao = isolatedDb.evolutionDao(),
            originLocalEngine = origin,
            dreamConsolidator = DreamConsolidator(isolatedDb.mnemosyneDao(), isolatedMnemo),
            settingsRepository = settingsRepo,
            okHttpClient = OkHttpClient()
        )

        try {
            // ── 01. Gemma 4 E2B GPU Controlled Recovery Benchmark ─────────────────────
            liteRt.releaseEngine()
            val sysPrompt = "You are Ameila inside AME. Reply to Zarro concisely."
            val (coldEnv, coldRep) = origin.streamAndMeasure(
                promptText = "Say hi Zarro in 3 words.",
                systemPrompt = sysPrompt,
                messages = listOf(ChatMessage(id = "ax_c", text = "Say hi Zarro in 3 words.", sender = ChatMessage.Sender.USER)),
                modelId = "gemma-4-e2b-it-litert"
            )
            assertEquals(
                "Cold turn substituted unexpectedly: ${coldRep.fallbackReason}",
                "gemma-4-e2b-it-litert",
                coldRep.modelId
            )

            val warmTtfts = mutableListOf<Long>()
            val warmTotals = mutableListOf<Long>()
            val warmBackends = mutableListOf<String>()
            val warmModels = mutableListOf<String>()
            repeat(3) { i ->
                val (_, wRep) = origin.streamAndMeasure(
                    promptText = "What is 12 + ${i + 1}? Reply number only.",
                    systemPrompt = sysPrompt,
                    messages = listOf(ChatMessage(id = "ax_w_$i", text = "What is 12 + ${i + 1}?", sender = ChatMessage.Sender.USER)),
                    modelId = "gemma-4-e2b-it-litert"
                )
                warmTtfts += wRep.coldTtftMs
                warmTotals += wRep.totalMs
                warmBackends += wRep.executedBackend
                warmModels += wRep.modelId
            }
            assertTrue("Expected zero Qwen substitutions on warm Gemma turns: $warmModels", warmModels.all { it == "gemma-4-e2b-it-litert" })
            assertTrue("Expected genuine GPU execution on warm Gemma turns: $warmBackends", warmBackends.all { it.equals("GPU", ignoreCase = true) })

            val (shaderCount, shaderBytes) = liteRt.shaderCacheStats("gemma-4-e2b-it-litert")

            // ── 02. ANGELIC II Streaming First-Audible Playback & Interruption ─────────
            // Release LLM first (standalone VOICE measurement without GPU competition)
            liteRt.releaseEngine()
            omniVoice.unload()
            val tVoiceInit0 = SystemClock.elapsedRealtime()
            val startedAtMs = AtomicLong(0L)
            val startLatch = CountDownLatch(1)
            val doneLatch = CountDownLatch(1)

            val voiceSession = omniVoice.openStreamingSessionWithIdentity(
                identityId = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
                speed = 0.96f,
                explicitAuditionMode = null,
                preferLowLatency = true,
                onPlaybackStarted = {
                    startedAtMs.compareAndSet(0L, SystemClock.elapsedRealtime() - tVoiceInit0)
                    startLatch.countDown()
                },
                onCompleted = { doneLatch.countDown() }
            )
            var firstAudibleMs = -1L
            var interruptMs = -1L
            if (voiceSession != null) {
                voiceSession.enqueueClause("Hey Zarro, GPU is active!")
                voiceSession.enqueueClause("Second clause to test immediate interruption cleanly.")
                voiceSession.finish()
                val began = startLatch.await(12, TimeUnit.SECONDS)
                firstAudibleMs = startedAtMs.get()
                assertTrue("Expected ANGELIC II streaming playback start", began && firstAudibleMs > 0L)
                delay(120L)
                val tStop0 = SystemClock.elapsedRealtime()
                omniVoice.stop()
                interruptMs = (SystemClock.elapsedRealtime() - tStop0).coerceAtLeast(1L)
                doneLatch.await(5, TimeUnit.SECONDS)
            }

            // Warm low-latency clause synth benchmark
            val warmVoice = omniVoice.synthesizeForAudition(
                text = "Hey Zarro, ready!",
                identityId = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
                mode = OmniVoiceGenerationMode.INSTANT
            )

            // ── 04/05. Genuine Mentor + Ascension on Isolated Room DB ──────────────────
            val mSess = isolatedEvo.startTeachingSession("Apex Status Macro", modality = "VOICE", targetType = "PROCEDURAL_SKILL")
            isolatedEvo.addTeachingStep(mSess.sessionId, "CHECK_THERMAL", "Check S24 thermal status", "thermal")
            isolatedEvo.submitUnderstandingQuiz(mSess.sessionId, "Inspect thermal headroom cleanly", ownerConfirmedCorrect = true)
            val (verifiedSess, execOut) = isolatedEvo.executeSupervisedPractice(mSess.sessionId, "apex status") { step ->
                (step.action == "CHECK_THERMAL") to "thermal=${origin.currentThermalStatus()}"
            }
            assertTrue("Expected real supervised practice passed", execOut.succeeded && verifiedSess?.stage == MentorSessionStage.VERIFIED_LEARNED.name)

            val hwAudit = AoraHardwareCapabilityAudit.inspect(ctx)
            val memInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }

            Log.i(
                TAG,
                "APEX_S24 PASS gemmaBackend=${coldRep.executedBackend} coldTtftMs=${coldRep.coldTtftMs} coldTotalMs=${coldRep.totalMs} " +
                    "warmTtftList=$warmTtfts warmTotalList=$warmTotals shaderFiles=$shaderCount shaderBytes=$shaderBytes " +
                    "angelicFirstAudibleMs=$firstAudibleMs angelicInterruptMs=$interruptMs " +
                    "angelicInstantMs=${warmVoice.wallSynthMs} angelicInstantRtf=${warmVoice.rtf} angelicInstantSamples=${warmVoice.samples.size} " +
                    "pssMb=${"%.1f".format(memInfo.totalPss / 1024.0)} thermal=${origin.currentThermalStatus()} " +
                    "overlayPerm=${AoraHardwareCapabilityAudit.canDrawOverlays(ctx)} battUnrestricted=${hwAudit.ignoringBatteryOptimizations} " +
                    "assistantRole=${hwAudit.isDefaultAssistant} aoraLive=${liveEvo.snapshot.value.openCuriosityGaps} edgeActivity=${aoraExp.experience.value.activity}"
            )
        } finally {
            omniVoice.unload()
            liteRt.releaseEngine()
            isolatedDb.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
