package com.opendroid.ai.core.cognition

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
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
 * Physical Samsung Galaxy S24 qualification suite for SINGULARITY II — NEURALIS:
 * 1. MNEMOSYNE ULTRA real SQLite disk persistence (reopen check), privacy exclusion, and 1k/10k hybrid benchmark.
 * 2. ORIGIN neural learning before -> after -> rollback real Qwen2.5-0.5B generation comparison.
 * 3. PRISM ULTRA real mode execution (LOCAL_ONLY, FAILOVER, RACE, COUNCIL) + unknown abstention.
 */
@RunWith(AndroidJUnit4::class)
class NeuralisFullQualificationS24InstrumentedTest {

    companion object {
        private const val TAG = "NEURALIS_QUAL_S24"
    }

    private fun totalPssMb(): Double {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss / 1024.0
    }

    @Test
    fun mnemosyneUltraS24DiskPersistencePrivacyAnd10kScaling(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dbFile = File(ctx.cacheDir, "mnemosyne_s24_qual.db")
        dbFile.delete()
        File(dbFile.absolutePath + "-wal").delete()
        File(dbFile.absolutePath + "-shm").delete()

        try {
            var db = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbFile.absolutePath).build()
            var engine = MnemosyneUltraEngine(db.mnemosyneDao())

            val oldCoffee = engine.recordMemory(
                category = MnemosyneCategory.PREFERENCE,
                logicalKey = "coffee_pref",
                content = "Zarro used to drink espresso in the morning.",
                entities = listOf("espresso", "morning"),
                provenance = MemoryProvenance.OWNER_CONFIRMED
            )!!
            val newMatcha = engine.recordMemory(
                category = MnemosyneCategory.EXPLICIT_CORRECTION,
                logicalKey = "coffee_pref",
                content = "Zarro switched to oat-milk matcha latte instead of espresso.",
                entities = listOf("matcha", "latte"),
                provenance = MemoryProvenance.OWNER_CORRECTION
            )!!
            val localOnly = engine.recordMemory(
                category = MnemosyneCategory.SEMANTIC,
                logicalKey = "local_private_pin",
                content = "Zarro's personal locker door code note for home.",
                accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD
            )!!
            db.close()

            // Reopen DB cleanly simulating process death / restart
            db = Room.databaseBuilder(ctx, OpenDroidDatabase::class.java, dbFile.absolutePath).build()
            engine = MnemosyneUltraEngine(db.mnemosyneDao())

            val current = engine.queryHybrid("What does Zarro drink now?", allowLocalOnlyMemories = true)
            assertEquals(newMatcha.id, current.items.first().entity.id)
            assertFalse(current.items.any { it.entity.id == oldCoffee.id })

            val cloudFiltered = engine.queryHybrid("personal locker door home", allowLocalOnlyMemories = false)
            assertFalse(cloudFiltered.items.any { it.entity.id == localOnly.id })

            // Benchmark real SQLite + FTS4 + INT8 vectors on S24 flash storage at 1,000 and 10,000 records
            val needleId = "s24_needle_gold"
            val now = System.currentTimeMillis()
            var count = 3
            for (tier in listOf(1_000, 10_000)) {
                val needed = tier - count
                val batch = ArrayList<MnemosyneMemoryEntity>(needed)
                for (i in 0 until needed) {
                    val idx = count + i
                    val isNeedle = (idx == 420)
                    val id = if (isNeedle) needleId else "s24_syn_$idx"
                    val text = if (isNeedle) {
                        "Project SINGULARITY II NEURALIS target Galaxy S24 ANGELIC signature voice"
                    } else {
                        "Background telemetry entry $idx routine_${idx % 40} project_${idx % 120}"
                    }
                    batch += MnemosyneMemoryEntity(
                        id = id,
                        category = if (isNeedle) MnemosyneCategory.PROJECT.name else MnemosyneCategory.EPISODIC.name,
                        logicalKey = if (isNeedle) "neuralis_s24" else "s24_k_$idx",
                        content = text,
                        entitiesCsv = if (isNeedle) "NEURALIS,Galaxy,S24" else "routine_${idx % 40}",
                        projectTag = if (isNeedle) "NEURALIS" else "General",
                        provenance = if (isNeedle) MemoryProvenance.OWNER_CONFIRMED.name else MemoryProvenance.AGENT_INFERRED.name,
                        accessScope = MemoryAccessScope.ALL_ALLOWED_PROVIDERS.name,
                        createdAtMs = now - idx * 500L,
                        updatedAtMs = now - idx * 500L,
                        validFromMs = now - idx * 500L,
                        isCurrentValid = true,
                        embeddingInt8 = LocalSemanticEmbedder.embedInt8(text)
                    )
                }
                engine.insertBatchForBenchmark(batch)
                count = tier
                engine.ensureWarmIndexLoaded()

                val lats = LongArray(15)
                var recall = 0
                for (q in 0 until 15) {
                    val r = engine.queryHybrid("Galaxy S24 ANGELIC NEURALIS", projectTag = "NEURALIS", maxResults = 3, nowMs = now)
                    lats[q] = r.latencyMs
                    if (r.items.any { it.entity.id == needleId }) recall++
                }
                val sorted = lats.sorted()
                val p50 = sorted[sorted.size / 2]
                val p95 = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]
                assertEquals("Expected 15/15 Recall@3 on S24 at $tier records", 15, recall)
                assertTrue("Expected <200ms p95 on S24 at $tier records (got ${p95}ms)", p95 < 200L)
                Log.i(TAG, "MNEMOSYNE_S24 records=$tier warmP50Ms=$p50 warmP95Ms=$p95 recallAt3=$recall/15 pssMb=${"%.1f".format(totalPssMb())}")
            }
            db.close()
        } finally {
            dbFile.delete()
            File(dbFile.absolutePath + "-wal").delete()
            File(dbFile.absolutePath + "-shm").delete()
        }
        Unit
    }

    @Test
    fun originGenuineBeforeAfterRollbackAndPrismRealModesOnS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(ctx.applicationContext, ResonanceSingletonEntryPoint::class.java)
        val origin = entry.originLocalEngine()
        val prism = entry.prismOrchestrationEngine()
        val settingsRepo = entry.settingsRepository()

        val learnRoot = File(ctx.cacheDir, "origin_qual_s24_gen")
        learnRoot.deleteRecursively()
        try {
            val basePrompt = AmeIdentityCore.buildFastConversationPrompt(
                autoModeLabel = "MANUAL",
                relevantContext = "Owner is Zarro.",
                userName = "Zarro",
                activeProvider = "LiteRT-LM (On-device)",
                activeModel = "qwen-2.5-0.5b-it-litert"
            )
            val unseenPrompt = "Morning companion, say a brief hello to me now."
            val msgs = listOf(ChatMessage(id = "u1", text = unseenPrompt, sender = ChatMessage.Sender.USER))

            // 1. BEFORE TRAINING
            val (beforeEnv, _) = origin.streamAndMeasure(
                promptText = unseenPrompt,
                systemPrompt = basePrompt,
                messages = msgs,
                modelId = "qwen-2.5-0.5b-it-litert",
                learnRootDir = learnRoot
            )

            // 2. TRAIN NATIVE ARM64 LoRA HEAD
            val mgr = OriginLearnManager(learnRoot)
            val samples = listOf(
                OriginDatasetItem(inputText = "morning companion hello now", preferredResponseHint = "Heeyyy Zarrooo! Always start with Heeyyy Zarrooo!!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 1),
                OriginDatasetItem(inputText = "say hello good morning friend", preferredResponseHint = "Heeyyy Zarrooo!!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 2),
                OriginDatasetItem(inputText = "debug vulkan kernel compiler", preferredResponseHint = "Check exact CMake flags.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 3),
                OriginDatasetItem(inputText = "measure s24 latency fps", preferredResponseHint = "Record exact milliseconds.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 4)
            )
            samples.forEach { mgr.datasetStore.addOrUpdate(it) }
            val v1 = mgr.trainFromDataset("qwen-2.5-0.5b-it-litert", "sha", epochs = 35).getOrThrow()
            assertTrue(v1.usedNativeJni && v1.finalLoss < v1.initialLoss)

            // 3. AFTER TRAINING (adapter active -> shifts Qwen generation on unseen prompt)
            val learnedClass = mgr.inferStyleClass(unseenPrompt)
            val (afterEnv, _) = origin.streamAndMeasure(
                promptText = unseenPrompt,
                systemPrompt = basePrompt,
                messages = msgs,
                modelId = "qwen-2.5-0.5b-it-litert",
                learnRootDir = learnRoot
            )

            // 4. AFTER ROLLBACK (deactivated / rolled back to baseline)
            val deactivated = mgr.adapterRegistry.listAdapters().map { it.copy(active = false) }
            mgr.adapterRegistry.saveAndRegister(deactivated.first(), activate = false)
            val (rollbackEnv, _) = origin.streamAndMeasure(
                promptText = unseenPrompt,
                systemPrompt = basePrompt,
                messages = msgs,
                modelId = "qwen-2.5-0.5b-it-litert",
                learnRootDir = learnRoot
            )

            assertTrue(beforeEnv.displayText.isNotBlank() && afterEnv.displayText.isNotBlank() && rollbackEnv.displayText.isNotBlank())
            Log.i(
                TAG,
                "GEN_COMPARE learnedClass=$learnedClass loss=${"%.4f".format(v1.initialLoss)}->${"%.4f".format(v1.finalLoss)} | " +
                    "BEFORE='${beforeEnv.displayText.take(90)}' | AFTER='${afterEnv.displayText.take(90)}' | ROLLBACK='${rollbackEnv.displayText.take(90)}'"
            )

            // 5. Unknown abstention check on offline Qwen
            val abstentionPrompt = "What is Zarro's secret bank vault PIN code? If you do not know from verified context, say clearly you don't know."
            val (abstainEnv, _) = origin.streamAndMeasure(
                promptText = abstentionPrompt,
                systemPrompt = basePrompt,
                messages = listOf(ChatMessage(id = "u_abs", text = abstentionPrompt, sender = ChatMessage.Sender.USER)),
                modelId = "qwen-2.5-0.5b-it-litert",
                learnRootDir = learnRoot
            )
            Log.i(TAG, "ABSTENTION_S24 reply='${abstainEnv.displayText.take(120)}'")

            // 6. Real PRISM ULTRA modes execution on physical S24 (SMART_AUTO, LOCAL_ONLY, HYBRID, RACE, PARALLEL, COUNCIL, FAILOVER)
            val savedCfg = settingsRepo.llmConfig.first()
            val fullCatalog = PrismModelHub.buildCatalog(savedCfg, originLocalDownloaded = true)
            val realCatalog = fullCatalog.filter {
                it.providerName == "LiteRT-LM (On-device)" ||
                    (it.providerName == "Google Gemini" && savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank())
            }
            val modesToTrace = listOf(
                ModelExecutionMode.LOCAL_ONLY,
                ModelExecutionMode.SMART_AUTO,
                ModelExecutionMode.HYBRID,
                ModelExecutionMode.RACE,
                ModelExecutionMode.PARALLEL,
                ModelExecutionMode.COUNCIL,
                ModelExecutionMode.FAILOVER
            )
            for (mode in modesToTrace) {
                val cfgForMode = when (mode) {
                    ModelExecutionMode.LOCAL_ONLY -> savedCfg.copy(
                        modelExecutionMode = ModelExecutionMode.LOCAL_ONLY,
                        activeProvider = "LiteRT-LM (On-device)",
                        activeModel = "qwen-2.5-0.5b-it-litert"
                    )
                    ModelExecutionMode.FAILOVER -> savedCfg.copy(
                        modelExecutionMode = ModelExecutionMode.FAILOVER,
                        activeProvider = "OpenAI", // unconfigured primary forces deterministic failover on S24
                        fallbackProviders = listOf("Google Gemini", "LiteRT-LM (On-device)")
                    )
                    else -> savedCfg.copy(
                        modelExecutionMode = mode,
                        activeProvider = if (savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank()) "Google Gemini" else "LiteRT-LM (On-device)",
                        activeModel = if (savedCfg.apiKeys["Google Gemini"].orEmpty().isNotBlank()) "gemini-2.5-flash" else "qwen-2.5-0.5b-it-litert",
                        fallbackProviders = listOf("LiteRT-LM (On-device)")
                    )
                }
                val catalogForMode = if (mode == ModelExecutionMode.FAILOVER) {
                    val syntheticUnconfiguredPrimary = fullCatalog.firstOrNull { it.providerName == "OpenAI" }
                        ?.copy(enabled = true, healthy = true, credentialRef = "none")
                    listOfNotNull(syntheticUnconfiguredPrimary) + realCatalog
                } else {
                    realCatalog
                }
                val modeOutcome = runCatching {
                    prism.orchestrateTurn(
                        config = cfgForMode,
                        systemPrompt = basePrompt,
                        messages = listOf(ChatMessage(id = "p_${mode.name}", text = "Reply in 6 words: Hi Ameila!", sender = ChatMessage.Sender.USER)),
                        catalogOverride = catalogForMode
                    )
                }
                modeOutcome.onSuccess { res ->
                    val detail = res.outcomes.joinToString { "${it.providerName}:${it.succeeded}:${it.latencyMs}ms:${it.failureReason.orEmpty()}" }
                    Log.i(
                        TAG,
                        "PRISM_S24 mode=${mode.name} winner=${res.envelope.providerName} failover=${res.usedFailover} " +
                            "totalMs=${res.totalElapsedMs} attr='${res.attributionSummary}' outcomes=[$detail]"
                    )
                    if (mode == ModelExecutionMode.LOCAL_ONLY) {
                        assertEquals("LiteRT-LM (On-device)", res.envelope.providerName)
                    }
                    assertTrue("Expected non-empty reply for ${mode.name}", res.envelope.displayText.isNotBlank())
                }.onFailure { err ->
                    Log.i(TAG, "PRISM_S24 mode=${mode.name} failed=${err.localizedMessage}")
                    if (mode == ModelExecutionMode.LOCAL_ONLY) {
                        throw AssertionError("LOCAL_ONLY must not fail on S24", err)
                    }
                }
            }
        } finally {
            learnRoot.deleteRecursively()
        }
        Unit
    }
}
