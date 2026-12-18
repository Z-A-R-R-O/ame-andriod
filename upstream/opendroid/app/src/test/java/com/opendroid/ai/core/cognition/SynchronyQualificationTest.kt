package com.opendroid.ai.core.cognition

import android.content.Context
import android.os.PowerManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.BloomUltraPersonalityEngine
import com.opendroid.ai.core.personality.ConversationEmotionEngine
import com.opendroid.ai.core.personality.EmotionalReactionEngine
import com.opendroid.ai.core.personality.TentativeEmotion
import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechUnderstandingEngine
import com.opendroid.ai.core.voice.VoicePipelineTracer
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SynchronyQualificationTest {

    private lateinit var db: OpenDroidDatabase
    private lateinit var engine: MnemosyneUltraEngine
    private lateinit var synapse: SynapseAndChronosEngine
    private lateinit var tempDir: File

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = MnemosyneUltraEngine(db.mnemosyneDao())
        synapse = SynapseAndChronosEngine(engine, db.mnemosyneDao())
        tempDir = File.createTempFile("synchrony_test", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun teardown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `flash iii trace keeps cached reactions distinct from meaningful speech onset`() {
        var nowNs = 1_000_000_000L
        val tracer = VoicePipelineTracer(nanoClock = { nowNs })
        val turn = tracer.beginTurn(fromWake = false)
        tracer.markSpeechEndpoint(turn)
        nowNs += TimeUnit.MILLISECONDS.toNanos(40)
        tracer.markFinalTranscript(turn)
        tracer.markPromptBuildStart()
        nowNs += TimeUnit.MILLISECONDS.toNanos(12)
        tracer.markUnderstandingAndContextDone()
        tracer.markMemoryRetrievalDuration(8L)
        nowNs += TimeUnit.MILLISECONDS.toNanos(5)
        tracer.markAiRequestSubmitted(turn)
        nowNs += TimeUnit.MILLISECONDS.toNanos(110)
        tracer.markFirstAiToken()
        nowNs += TimeUnit.MILLISECONDS.toNanos(45)
        tracer.markFirstSpeakableClause()
        // Cached giggle plays early (does NOT satisfy meaningful speech onset!)
        nowNs += TimeUnit.MILLISECONDS.toNanos(25)
        tracer.markCachedReactionPlaybackStart()
        // Real synthesized clause becomes audible later
        nowNs += TimeUnit.MILLISECONDS.toNanos(320)
        tracer.markMeaningfulSpeechPlaybackStart()
        tracer.recordCancellationMs(14L)

        val snap = tracer.snapshot()!!
        val trace = SynchronyStageTrace.fromVoiceSnapshot(
            snap = snap,
            sessionId = "s1",
            providerName = "Google Gemini",
            modelId = "gemini-2.5-flash",
            mode = ModelExecutionMode.SMART_AUTO,
            understandingAndContextMs = snap.understandingAndContextMs,
            memoryRetrievalMs = snap.memoryRetrievalMs,
            providerConnectMs = snap.providerConnectMs,
            audibleOnsetMs = snap.clauseToPlaybackStartMs,
            totalEndToEndMs = 560L,
            usedContextCache = true
        )
        assertEquals(8L, trace.memoryRetrievalMs)
        assertEquals(110L, trace.firstTokenMs)
        assertEquals(25L, trace.cachedReactionPlaybackMs)
        assertEquals(345L, trace.audibleOnsetMs)
        assertTrue(trace.cachedReactionPlaybackMs!! < trace.audibleOnsetMs!!)
        assertEquals(14L, trace.emergencyStopMs)
    }

    @Test
    fun `mnemosyne ii supports multilingual queries relations edit soft forget and adversarial abstention`() = runBlocking {
        val mFriend = engine.recordMemory(
            category = MnemosyneCategory.RELATIONSHIP,
            logicalKey = "friend_arjun",
            content = "Arjun is Zarro's trusted college friend working in robotics.",
            entities = listOf("Arjun", "friend", "robotics"),
            sessionId = "sess_a",
            provenance = MemoryProvenance.OWNER_CONFIRMED
        )!!
        val mDrink = engine.recordMemory(
            category = MnemosyneCategory.PREFERENCE,
            logicalKey = "morning_beverage",
            content = "Zarro switched to filter kaapi (Indian coffee) in the morning.",
            entities = listOf("kaapi", "coffee", "morning"),
            sessionId = "sess_b",
            provenance = MemoryProvenance.OWNER_CORRECTION
        )!!
        val mSecret = engine.recordMemory(
            category = MnemosyneCategory.SEMANTIC,
            logicalKey = "private_pin_note",
            content = "Zarro's personal studio locker number is 48B.",
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD,
            sessionId = "sess_c"
        )!!

        assertTrue(engine.associateMemories(mFriend.id, mDrink.id, "met_over"))

        // 1. Multilingual / colloquial query (Tamil transliteration "kaapi" / "nanban")
        val synthCoffee = engine.synthesizeMultiConversationContext(
            query = "Does Zarro prefer kaapi morning drink and who met him?",
            allowLocalOnlyMemories = true
        )
        assertFalse(synthCoffee.abstentionRecommended)
        assertTrue(synthCoffee.synthesizedContext.contains("filter kaapi"))
        assertTrue(synthCoffee.associatedMemories.any { it.id == mFriend.id } || synthCoffee.groundedMemories.any { it.entity.id == mFriend.id })

        // 2. Generation-stamped query cache hits on repeated lookup and invalidates on edit
        val q1 = engine.queryHybrid("kaapi morning coffee", allowLocalOnlyMemories = true)
        val q2 = engine.queryHybrid("kaapi morning coffee", allowLocalOnlyMemories = true)
        assertFalse(q1.cacheHit)
        assertTrue(q2.cacheHit)

        val edited = engine.editMemory(mFriend.id, "Arjun is Zarro's close friend leading embedded systems.", MnemosyneCategory.RELATIONSHIP)
        assertNotNull(edited)
        val q3 = engine.queryHybrid("Arjun close friend", allowLocalOnlyMemories = true)
        assertFalse(q3.cacheHit)
        assertTrue(q3.items.first().entity.content.contains("embedded systems"))

        // 3. Soft forget hides from active retrieval without erasing auditability
        assertTrue(engine.softForgetMemory(mSecret.id))
        val activeSearch = engine.queryHybrid("studio locker 48B", allowLocalOnlyMemories = true)
        assertFalse(activeSearch.items.any { it.entity.id == mSecret.id })

        // 4. Adversarial query about completely nonexistent fact triggers abstention
        val adversarial = engine.synthesizeMultiConversationContext(
            query = "What was Zarro's imaginary unicorn submarine license plate in 1991?",
            allowLocalOnlyMemories = true
        )
        assertTrue(adversarial.abstentionRecommended)
        assertEquals("NO_VERIFIED_MEMORY_MATCH", adversarial.synthesizedContext)
    }

    @Test
    fun `prism side effect guard prevents duplicate external execution across candidates`() {
        val guard = ExecutionSideEffectGuard()
        val reqId = "turn-42"
        assertTrue(guard.tryClaimExternalAction(reqId, "SEND_SMS:+911234567890", "Google Gemini"))
        assertFalse(guard.tryClaimExternalAction(reqId, "SEND_SMS:+911234567890", "Anthropic Claude"))
        assertFalse(guard.tryClaimExternalAction(reqId, "SEND_SMS:+911234567890", "LiteRT-LM (On-device)"))
        // Re-entrant claim by same owner succeeds; cleanup releases claim
        assertTrue(guard.tryClaimExternalAction(reqId, "SEND_SMS:+911234567890", "Google Gemini"))
        guard.clearRequest(reqId)
        assertTrue(guard.tryClaimExternalAction(reqId, "SEND_SMS:+911234567890", "Anthropic Claude"))
    }

    @Test
    fun `reflex ii prioritized durable queue scans overdue commitments and respects quiet hours`() = runBlocking {
        val now = 1_700_000_000_000L
        engine.recordMemory(
            category = MnemosyneCategory.PROSPECTIVE,
            logicalKey = "submit_tax_docs",
            content = "Submit quarterly invoice packet before 5pm.",
            dueAtMs = now - 3_600_000L // overdue by 1h
        )
        engine.recordMemory(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "ame_synchrony",
            content = "Finish SYNCHRONY qualification tests",
            projectTag = "AME"
        )

        val queueFile = File(tempDir, "reflex_ledger.json")
        val reflex1 = ReflexUltraEngine(queueFile)
        val queued = reflex1.scanUnfinishedAndOverdue(synapse, nowMs = now)
        assertEquals(2, queued.size)

        // During quiet hours (23:00), NORMAL/HIGH alerts remain deferred in queue
        val duringQuiet = reflex1.drainDispatchableEvents(nowMs = now, hour24 = 23, permissionGranted = true)
        assertTrue(duringQuiet.all { it.suppressedReason == "Quiet hours active" })
        assertEquals(2, reflex1.pendingQueue.value.size)

        // After restart (reload from disk) & daytime hour (10:00), events dispatch cleanly by priority
        val reflex2 = ReflexUltraEngine(queueFile)
        assertEquals(2, reflex2.pendingQueue.value.size)
        val daytime = reflex2.drainDispatchableEvents(nowMs = now + 5_000L, hour24 = 10, permissionGranted = true)
        assertEquals(2, daytime.size)
        assertTrue(daytime.all { it.suppressedReason == null })
        assertEquals("HIGH", daytime.first().priority)
        assertEquals(0, reflex2.pendingQueue.value.size)
    }

    @Test
    fun `bloom avoids repetitive consecutive greetings while preserving identity and context continuity`() {
        val prevReply = "Heeyyy Zarro! Good morning! Ready to build SYNCHRONY?"
        val rawSecond = "Hello Zarro! Let's inspect the FLASH III trace timings right away."
        val cleanedSecond = BloomUltraPersonalityEngine.sanitizeGeneratedResponse(
            rawText = rawSecond,
            previousAssistantText = prevReply
        )
        assertFalse(cleanedSecond.startsWith("Hello Zarro!", ignoreCase = true))
        assertTrue(cleanedSecond.contains("FLASH III"))

        val store = UnifiedConversationStateStore()
        store.beginTurn("s1", "r1", "Hi", "LiteRT-LM (On-device)", "qwen-2.5-0.5b-it-litert", ModelExecutionMode.LOCAL_ONLY)
        store.beginTurn("s1", "r2", "Switch to Gemini", "Google Gemini", "gemini-2.5-flash", ModelExecutionMode.SMART_AUTO)
        assertTrue(store.state.value.contextCarryoverSummary.contains("Google Gemini"))
        assertEquals("ANGELIC", store.state.value.voiceSpeaker)

        // Emotional continuity engine adapts smoothly without stuck excitement
        val emo = ConversationEmotionEngine()
        val e1 = emo.analyze("I'm super exhausted today.", recentMessages = listOf(ChatMessage("1", "hi", ChatMessage.Sender.USER)))
        assertEquals(TentativeEmotion.TIRED, e1.tentativeEmotion)
        assertEquals(AmePersonalityMode.CALM, e1.recommendedMode)
    }

    @Test
    fun `streaming failover recovers before first token but halts without repeating after partial output`() = runBlocking {
        var backupCallsPreToken = 0
        var backupCallsMidStream = 0
        val catalog = listOf(
            ProviderConnectionSpec(
                id = "google_gemini",
                displayName = "Google Gemini",
                providerName = "Google Gemini",
                defaultModelId = "gemini-2.5-flash",
                enabled = true,
                healthy = true,
                credentialRef = "keystore:gemini"
            ),
            ProviderConnectionSpec(
                id = "litert_lm_on_device",
                displayName = "LiteRT-LM (On-device)",
                providerName = "LiteRT-LM (On-device)",
                defaultModelId = "qwen-2.5-0.5b-it-litert",
                privacyTier = PrivacyTier.LOCAL_PRIVATE,
                enabled = true,
                healthy = true
            )
        )
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.FAILOVER,
            fallbackProviders = listOf("LiteRT-LM (On-device)")
        )

        // 1. Pre-first-token failure fails over cleanly without duplicating speech
        val enginePre = PrismOrchestrationEngine { name ->
            object : LLMProvider {
                override val name: String = name
                override val availableModels: List<String> = listOf("m")
                override suspend fun complete(request: LLMRequest) = LLMResponse("ok", 1, "m", name, 1)
                override fun streamComplete(request: LLMRequest): Flow<String> = if (name == "Google Gemini") {
                    flow { throw IllegalStateException("connect failed before first token") }
                } else {
                    backupCallsPreToken += 1
                    flowOf("Clean offline failover reply.")
                }
                override suspend fun isAvailable(): Boolean = true
            }
        }
        val chunksPre = mutableListOf<String>()
        val resPre = enginePre.orchestrateStreamingTurn(
            config = cfg,
            systemPrompt = "You are Ameila.",
            messages = listOf(ChatMessage("1", "Hi", ChatMessage.Sender.USER)),
            catalogOverride = catalog,
            onChunk = { chunksPre += it }
        )
        assertTrue(resPre.usedFailover)
        assertEquals(1, backupCallsPreToken)
        assertEquals(listOf("Clean offline failover reply."), chunksPre)

        // 2. Mid-stream failure AFTER partial output must NOT call backup from scratch (no repeat/contradiction)
        val engineMid = PrismOrchestrationEngine { name ->
            object : LLMProvider {
                override val name: String = name
                override val availableModels: List<String> = listOf("m")
                override suspend fun complete(request: LLMRequest) = LLMResponse("ok", 1, "m", name, 1)
                override fun streamComplete(request: LLMRequest): Flow<String> = if (name == "Google Gemini") {
                    flow {
                        emit("Already spoken partial sentence. ")
                        throw IllegalStateException("socket drop mid stream")
                    }
                } else {
                    backupCallsMidStream += 1
                    flowOf("Contradictory repeated restart!")
                }
                override suspend fun isAvailable(): Boolean = true
            }
        }
        val chunksMid = mutableListOf<String>()
        val err = runCatching {
            engineMid.orchestrateStreamingTurn(
                config = cfg,
                systemPrompt = "You are Ameila.",
                messages = listOf(ChatMessage("1", "Hi", ChatMessage.Sender.USER)),
                catalogOverride = catalog,
                onChunk = { chunksMid += it }
            )
        }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err!!.message!!.contains("halted mid-stream"))
        assertEquals(0, backupCallsMidStream)
        assertEquals(listOf("Already spoken partial sentence. "), chunksMid)
    }

    @Test
    fun `deferred memory writes survive flush and restart with soft forget vs hard delete distinction`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(tempDir, "convergence_restart.db")
        val db1 = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val engine1 = MnemosyneUltraEngine(db1.mnemosyneDao())
        val orchestrator = NexusCognitiveOrchestrator(
            speechUnderstandingEngine = SpeechUnderstandingEngine(),
            conversationEmotionEngine = ConversationEmotionEngine(),
            emotionalReactionEngine = EmotionalReactionEngine(),
            diagnosticsRecorder = NexusDiagnosticsRecorder(),
            mnemosyneUltraEngine = engine1,
            unifiedStateStore = UnifiedConversationStateStore()
        )
        orchestrator.prepareTurn(
            requestId = "req-1",
            conversationId = "sess-persist",
            rawInput = "Remember that I prefer dark roast espresso on Mondays.",
            modality = InputModality.TEXT,
            llmConfig = LLMConfig(),
            recentMessages = emptyList()
        )
        orchestrator.flushPendingMemories()
        val extra = engine1.recordMemory(
            category = MnemosyneCategory.PREFERENCE,
            logicalKey = "snack_note",
            content = "Zarro likes roasted almonds while coding.",
            sessionId = "sess-persist"
        )!!
        val forgotten = engine1.recordMemory(
            category = MnemosyneCategory.SEMANTIC,
            logicalKey = "temp_gate",
            content = "Temporary visitor pass was G12.",
            sessionId = "sess-persist"
        )!!
        assertTrue(engine1.softForgetMemory(forgotten.id))
        engine1.deleteMemoryAndIndexes(extra.id)
        db1.close()

        // Reopen fresh DB instance simulating app restart
        val db2 = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val engine2 = MnemosyneUltraEngine(db2.mnemosyneDao())
        val persisted = engine2.queryHybrid("dark roast espresso", allowLocalOnlyMemories = true)
        assertTrue(persisted.items.any { it.entity.content.contains("dark roast espresso") })
        // Hard-deleted record does not return anywhere
        assertEquals(null, db2.mnemosyneDao().getById(extra.id))
        // Soft-forgotten record stays hidden on active query, remains auditable on historical query
        val activeForgot = engine2.queryHybrid("visitor pass G12", allowLocalOnlyMemories = true)
        assertFalse(activeForgot.items.any { it.entity.id == forgotten.id })
        val histForgot = engine2.queryHybrid("previously visitor pass G12", allowLocalOnlyMemories = true)
        assertTrue(histForgot.items.any { it.entity.id == forgotten.id && it.isHistoricalSuperseded })
        db2.close()
    }

    @Test
    fun `hybrid first-token timeout fails over cleanly without duplicating speech`() = runBlocking {
        val catalog = listOf(
            ProviderConnectionSpec(
                id = "google_gemini",
                displayName = "Google Gemini",
                providerName = "Google Gemini",
                defaultModelId = "gemini-2.5-flash",
                enabled = true,
                healthy = true,
                credentialRef = "keystore:gemini"
            ),
            ProviderConnectionSpec(
                id = "litert_lm_on_device",
                displayName = "LiteRT-LM (On-device)",
                providerName = "LiteRT-LM (On-device)",
                defaultModelId = "qwen-2.5-0.5b-it-litert",
                privacyTier = PrivacyTier.LOCAL_PRIVATE,
                enabled = true,
                healthy = true
            )
        )
        val cfg = LLMConfig(
            activeProvider = "Google Gemini",
            modelExecutionMode = ModelExecutionMode.HYBRID,
            fallbackProviders = listOf("LiteRT-LM (On-device)")
        )
        val engine = PrismOrchestrationEngine { name ->
            object : LLMProvider {
                override val name: String = name
                override val availableModels: List<String> = listOf("m")
                override suspend fun complete(request: LLMRequest) = LLMResponse("ok", 1, "m", name, 1)
                override fun streamComplete(request: LLMRequest): Flow<String> = if (name == "Google Gemini") {
                    flow {
                        kotlinx.coroutines.delay(5_000L) // Stalls before first token
                        emit("Stalled cloud reply that must never emit!")
                    }
                } else {
                    flowOf("Hey Zarro, switched locally cleanly.")
                }
                override suspend fun isAvailable(): Boolean = true
            }
        }
        val chunks = mutableListOf<String>()
        val result = engine.orchestrateStreamingTurn(
            config = cfg,
            systemPrompt = "You are Ameila.",
            messages = listOf(ChatMessage("1", "Hi", ChatMessage.Sender.USER)),
            firstTokenTimeoutMs = 120L,
            catalogOverride = catalog,
            onChunk = { chunks += it }
        )
        assertTrue(result.usedFailover)
        assertEquals("LiteRT-LM (On-device)", result.outcomes.last().providerName)
        assertTrue(result.outcomes.first().failureReason?.contains("Timed out") == true)
        assertEquals(listOf("Hey Zarro, switched locally cleanly."), chunks)
    }
}
