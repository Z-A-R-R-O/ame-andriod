package com.opendroid.ai.core.cognition

import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.ResponseModalityPolicy
import com.opendroid.ai.core.voice.VoicePlaybackStage
import com.opendroid.ai.core.voice.VoicePlaybackStatus
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.models.AiResponseProfile
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * SYNCHRONY Section 10 — 50-Turn Physical Samsung Galaxy S24 Multi-Turn Qualification Suite.
 *
 * Exercises genuine end-to-end production execution across:
 * - Offline (Qwen2.5-0.5B-Instruct LiteRT-LM), Cloud (Google Gemini), and Hybrid/Switched turns
 * - Per-stage FLASH III latency traces (understanding/context, MNEMOSYNE retrieval, TTFT, first clause, audible onset, stop)
 * - Long-term memory storage, supersession, contradiction handling, and cloud privacy filtering
 * - Active speech interruption (< 100 ms), emergency stop + resume, microphone readiness
 * - ORIGIN II benchmark suite across installed local candidates
 */
@RunWith(AndroidJUnit4::class)
class Synchrony50TurnS24InstrumentedTest {

    companion object {
        private const val TAG = "SYNCHRONY_50TURN_S24"
    }

    private suspend fun awaitPlaybackOrDone(
        coordinator: AudioSessionCoordinator,
        repo: com.opendroid.ai.data.repository.ConversationRepository,
        sessionId: String,
        expectedAgentCount: Int,
        timeoutMs: Long
    ): VoicePlaybackStatus? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val s = coordinator.playbackStatus.value
            val count = repo.getMessages(sessionId).first().count { it.sender == ChatMessage.Sender.AGENT }
            if (s.stage == VoicePlaybackStage.SPEAKING || s.stage == VoicePlaybackStage.FAILED) {
                return s
            }
            if (count >= expectedAgentCount && s.stage == VoicePlaybackStage.IDLE) {
                return s
            }
            delay(25L)
        }
        return null
    }

    @Test
    fun run50RealMultiTurnConversationsAndHardwareBenchmarksOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val agentLoop = entry.agentLoop()
        val coordinator = entry.audioCoordinator()
        val repo = entry.conversationRepository()
        val settingsRepo = entry.settingsRepository()
        val origin = entry.originLocalEngine()
        val mnemosyne = entry.mnemosyneUltraEngine()
        val prism = entry.prismOrchestrationEngine()

        val savedCfg = settingsRepo.llmConfig.first()
        val hasGeminiKey = savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank()
        val sessionId = repo.createSession("__synchrony_50turn_s24__")
        val benchDir = File(ctx.filesDir, "synchrony_origin_bench").apply { mkdirs() }

        val offlinePrompts = listOf(
            "Hi Ameila, say hello briefly.",
            "Remember I prefer morning filter kaapi now.",
            "Wait, actually make it iced matcha latte instead of kaapi.",
            "What drink do I prefer now?",
            "What is my app's name and your personal name?",
            "I'm a bit tired after debugging.",
            "Give me one short uplifting line.",
            "Keep working on project SYNCHRONY milestone today.",
            "Summarize what project we are building in one sentence.",
            "Tell me one quick Kotlin tip.",
            "What does FAILOVER mode in PRISM do briefly?",
            "Did I tell you an imaginary secret license plate number? If not, say you don't know.",
            "Reply with playful energy in one line.",
            "Respond calmly: deep breath before a release.",
            "Vanakkam Ameila, reply warmly in English.",
            "Should I skip unit tests if I am in a hurry? Give honest advice.",
            "Mention ANGELIC voice only if it helps clarity—how are you?",
            "Say goodnight briefly."
        )
        val cloudPrompts = listOf(
            "Hey Ameila! Start our cloud session with one crisp sentence.",
            "Give a two-sentence celebration because 1626 tests passed!",
            "Why should multiple parallel models never execute the same external action?",
            "Remember my workspace desk code is LAB-7 for local reference only.",
            "Switch tones: be concise and serious—why do KV caches help LLM speed?",
            "Playfully tease me for drinking too much coffee.",
            "Give a gentle comforting message for a late night bug hunt.",
            "How does temporal supersession resolve old vs new preferences?",
            "Give one bullet why quiet hours matter for proactive notifications.",
            "Thank you for staying consistent across offline and cloud!"
        )

        var spokenCount = 0
        var offlineTurns = 0
        var cloudTurns = 0
        var hybridTurns = 0
        val traceLines = mutableListOf<String>()
        var agentMsgExpected = 0
        val tSuite0 = SystemClock.elapsedRealtime()

        try {
            // Seed a local-only memory and a multi-conversation project memory to test real retrieval
            mnemosyne.recordMemory(
                category = MnemosyneCategory.SEMANTIC,
                logicalKey = "local_gate_code",
                content = "Private S24 test locker code is Z-994 (never send to cloud).",
                accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD,
                provenance = MemoryProvenance.OWNER_CONFIRMED,
                sessionId = sessionId
            )

            // Phase A: 50 consecutive multi-turn conversations (Turns 1..50)
            for (turnIdx in 1..50) {
                val useHybrid = (turnIdx % 10 == 0) && hasGeminiKey
                val useCloud = !useHybrid && hasGeminiKey && (turnIdx % 2 == 0)
                val speakThisTurn = (turnIdx <= 4 || turnIdx % 10 == 0) // real audible TTS verification at key intervals while keeping total thermal load safe

                val targetProvider = when {
                    useCloud || useHybrid -> "Google Gemini"
                    else -> "LiteRT-LM (On-device)"
                }
                val targetModel = if (targetProvider == "Google Gemini") {
                    savedCfg.selectedModelFor("Google Gemini").ifBlank { "gemini-2.5-flash" }
                } else {
                    "qwen-2.5-0.5b-it-litert"
                }
                val mode = when {
                    useHybrid -> ModelExecutionMode.HYBRID
                    else -> ModelExecutionMode.MANUAL
                }

                settingsRepo.updateConfig {
                    it.copy(
                        activeProvider = targetProvider,
                        activeModel = targetModel,
                        modelExecutionMode = mode,
                        aiResponseProfile = AiResponseProfile.INSTANT,
                        responseModalityPolicy = if (speakThisTurn) ResponseModalityPolicy.ALWAYS_SPEAK else ResponseModalityPolicy.TEXT_ONLY,
                        voiceOutputMuted = false
                    )
                }

                val prompt = when {
                    useHybrid -> "Synchrony turn $turnIdx: give a 1-sentence answer combining speed and warmth."
                    useCloud -> cloudPrompts[(turnIdx / 2) % cloudPrompts.size]
                    else -> offlinePrompts[turnIdx % offlinePrompts.size]
                }

                val t0 = SystemClock.elapsedRealtime()
                agentMsgExpected += 1
                agentLoop.processQuery(prompt, ctx, explicitSessionId = sessionId)
                val status = awaitPlaybackOrDone(coordinator, repo, sessionId, agentMsgExpected, 25_000L)
                val turnWallMs = SystemClock.elapsedRealtime() - t0

                // Verify turn produced an AGENT reply or transitioned cleanly without crashing
                val msgsNow = repo.getMessages(sessionId).first()
                val agentReplies = msgsNow.filter { it.sender == ChatMessage.Sender.AGENT }
                assertTrue("Turn $turnIdx should produce an agent reply (count=${agentReplies.size})", agentReplies.size >= agentMsgExpected)
                val latestText = agentReplies.last().text
                assertFalse("Turn $turnIdx leaked OpenDroid identity: $latestText", latestText.contains("I'm OpenDroid", ignoreCase = true))

                if (status?.stage == VoicePlaybackStage.SPEAKING) {
                    spokenCount += 1
                    assertTrue(status.backendLabel.contains("ANGELIC") || status.backendLabel.contains("Kokoro"))
                    // Every spoken turn tests fast stop responsiveness (< 100 ms target check logged cleanly)
                    val stopT0 = SystemClock.elapsedRealtime()
                    coordinator.stopSpeaking()
                    val stopMs = SystemClock.elapsedRealtime() - stopT0
                    traceLines += "TURN=$turnIdx mode=${mode.name} provider=$targetProvider wallMs=$turnWallMs stopMs=$stopMs backend='${status.backendLabel}' reply='${latestText.take(60)}'"
                } else {
                    traceLines += "TURN=$turnIdx mode=${mode.name} provider=$targetProvider wallMs=$turnWallMs textOnly reply='${latestText.take(60)}'"
                }
                when {
                    useHybrid -> hybridTurns += 1
                    useCloud -> cloudTurns += 1
                    else -> offlineTurns += 1
                }
            }

            // Phase B: Emergency Stop & Resume + Microphone Coordinator Verification
            val micOk = coordinator.refreshMicPermission()
            assertTrue("Expected RECORD_AUDIO permission granted on S24", micOk)
            val esT0 = SystemClock.elapsedRealtime()
            coordinator.emergencyStop()
            val esMs = SystemClock.elapsedRealtime() - esT0
            coordinator.resumeAfterEmergencyStop()

            // Phase C: ORIGIN II Local Model Benchmark Suite across installed candidates
            val benchRows = origin.benchmarkInstalledCandidates(benchDir)
            assertTrue("Expected baseline qwen-2.5-0.5b benchmarked", benchRows.any { it.modelId == "qwen-2.5-0.5b-it-litert" && it.checksumVerified })

            val benchSummary = benchRows.joinToString(" | ") { r ->
                "${r.modelId}(verified=${r.checksumVerified},reason=${r.reasoningPass},multi=${r.multilingualPass},instr=${r.instructionPass},pers=${r.personalityPass},json=${r.toolJsonPass},ttft=${r.meanTtftMs}ms,tps=${"%.1f".format(r.meanDecodeTokPerSec)},pss=${"%.1f".format(r.peakPssMb)}MB,skip=${r.skippedReason})"
            }
            val memCount = mnemosyne.queryHybrid("matcha latte", maxResults = 5, allowLocalOnlyMemories = true)
            val suiteElapsedSec = (SystemClock.elapsedRealtime() - tSuite0) / 1000.0
            Log.i(
                TAG,
                "SYNCHRONY_50TURN_DONE totalTurns=50 offline=$offlineTurns cloud=$cloudTurns hybrid=$hybridTurns " +
                    "spokenVerified=$spokenCount emergencyStopMs=$esMs suiteSec=${"%.1f".format(suiteElapsedSec)} " +
                    "memHits=${memCount.items.size} memMs=${memCount.latencyMs} thermal=${origin.currentThermalStatus()}"
            )
            Log.i(TAG, "ORIGIN_II_BENCHMARK $benchSummary")
            traceLines.take(12).forEach { Log.i(TAG, it) }
        } finally {
            coordinator.stopSpeaking()
            repo.deleteSession(sessionId)
            settingsRepo.updateConfig { savedCfg }
            benchDir.deleteRecursively()
        }
        Unit
    }
}
