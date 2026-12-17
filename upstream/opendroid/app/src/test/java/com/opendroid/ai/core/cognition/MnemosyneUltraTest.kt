package com.opendroid.ai.core.cognition

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MnemosyneUltraTest {

    private lateinit var db: OpenDroidDatabase
    private lateinit var engine: MnemosyneUltraEngine

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = MnemosyneUltraEngine(db.mnemosyneDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `supports all 8 memory types temporal supersession historical lookup and privacy cascade`() = runBlocking {
        // 1. Store all 8 categories + secret rejection check
        assertNull(engine.recordMemory(MnemosyneCategory.SEMANTIC, "secret", "my api key sk-secret1234567890"))

        val prefOld = engine.recordMemory(
            category = MnemosyneCategory.PREFERENCE,
            logicalKey = "morning_drink",
            content = "Zarro used to prefer black filter coffee every morning.",
            entities = listOf("coffee", "morning"),
            provenance = MemoryProvenance.OWNER_CONFIRMED
        )!!
        val prefNew = engine.recordMemory(
            category = MnemosyneCategory.EXPLICIT_CORRECTION,
            logicalKey = "morning_drink",
            content = "Actually Zarro switched to oat-milk matcha latte in the morning.",
            entities = listOf("matcha", "latte", "morning"),
            provenance = MemoryProvenance.OWNER_CORRECTION
        )!!
        val localSecret = engine.recordMemory(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "private_health_note",
            content = "Local-only checkup reminder for Galaxy S24 ergonomics.",
            projectTag = "Personal",
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD
        )!!
        engine.recordMemory(MnemosyneCategory.EPISODIC, "ep_1", "Completed S24 OmniVoice Vulkan qualification.")
        engine.recordMemory(MnemosyneCategory.SEMANTIC, "device_spec", "Target device is Samsung Galaxy S24 Exynos 2400.")
        engine.recordMemory(MnemosyneCategory.PROCEDURAL, "proc_release", "Always verify verify-genesis-source.py before committing.")
        engine.recordMemory(MnemosyneCategory.PROSPECTIVE, "deadline_neuralis", "Finish NEURALIS memory benchmark tonight.", dueAtMs = System.currentTimeMillis() + 3_600_000L)
        engine.recordMemory(MnemosyneCategory.TEMPORAL, "sleep_window", "Quiet hours begin around 23:30 IST.")

        // Current query must prefer matcha correction, NOT black coffee
        val currentRes = engine.queryHybrid("What does Zarro prefer to drink in the morning?", allowLocalOnlyMemories = true)
        assertEquals(prefNew.id, currentRes.items.first().entity.id)
        assertFalse(currentRes.items.any { it.entity.id == prefOld.id })

        // Historical query must inspect superseded history cleanly
        val histRes = engine.queryHybrid("What did Zarro previously drink before switching?", allowLocalOnlyMemories = true)
        assertTrue(histRes.historicalQuery)
        assertTrue(histRes.items.any { it.entity.id == prefOld.id && it.isHistoricalSuperseded })

        // Cloud query must exclude LOCAL_ONLY_NEVER_CLOUD records
        val cloudRes = engine.queryHybrid("Galaxy S24 ergonomics checkup", allowLocalOnlyMemories = false)
        assertFalse(cloudRes.items.any { it.entity.id == localSecret.id })

        // Cascading delete must purge row, FTS entry, and affected summaries
        engine.updateProjectSummary("Personal", "Contains S24 checkup reminder", 1, localOnly = true)
        engine.deleteMemoryAndIndexes(localSecret.id)
        assertNull(db.mnemosyneDao().getById(localSecret.id))
        assertTrue(db.mnemosyneDao().getAllSummaries().none { it.projectTag == "Personal" })
        val afterDelete = engine.queryHybrid("Galaxy S24 ergonomics checkup", allowLocalOnlyMemories = true)
        assertFalse(afterDelete.items.any { it.entity.id == localSecret.id })
    }

    @Test
    fun `benchmarks hybrid retrieval accuracy latency and memory at 1k 10k and 100k records`() = runBlocking {
        val tiers = listOf(1_000, 10_000, 100_000)
        val needleId = "needle_neuralis_gold"
        val now = System.currentTimeMillis()
        var currentInserted = 0

        for (targetCount in tiers) {
            val toAdd = targetCount - currentInserted
            val batch = ArrayList<MnemosyneMemoryEntity>(toAdd)
            for (k in 0 until toAdd) {
                val idx = currentInserted + k
                val isNeedle = (idx == 42)
                val id = if (isNeedle) needleId else "syn_mem_$idx"
                val txt = if (isNeedle) {
                    "Project SINGULARITY II NEURALIS milestone uses Samsung Galaxy S24 Exynos 2400 with ANGELIC voice"
                } else {
                    "Routine telemetry record $idx discussing calendar weather archive batch_${idx % 50} note_${idx % 200}"
                }
                batch += MnemosyneMemoryEntity(
                    id = id,
                    category = if (isNeedle) MnemosyneCategory.PROJECT.name else MnemosyneCategory.EPISODIC.name,
                    logicalKey = if (isNeedle) "neuralis_target" else "syn_$idx",
                    content = txt,
                    entitiesCsv = if (isNeedle) "NEURALIS,S24,ANGELIC" else "archive,batch_${idx % 50}",
                    projectTag = if (isNeedle) "AME-NEURALIS" else "General",
                    provenance = if (isNeedle) MemoryProvenance.OWNER_CONFIRMED.name else MemoryProvenance.AGENT_INFERRED.name,
                    accessScope = MemoryAccessScope.ALL_ALLOWED_PROVIDERS.name,
                    createdAtMs = now - (idx * 1000L),
                    updatedAtMs = now - (idx * 1000L),
                    validFromMs = now - (idx * 1000L),
                    isCurrentValid = true,
                    embeddingInt8 = LocalSemanticEmbedder.embedInt8(txt)
                )
            }
            engine.insertBatchForBenchmark(batch)
            currentInserted = targetCount

            // Warm vector index once
            val loaded = engine.ensureWarmIndexLoaded()
            assertEquals(targetCount, loaded)

            // 15 warm queries for p50/p95 + recall@3 verification
            val latencies = LongArray(15)
            var hitsTop3 = 0
            for (run in 0 until 15) {
                val res = engine.queryHybrid(
                    queryText = "Galaxy S24 Exynos ANGELIC NEURALIS",
                    projectTag = "AME-NEURALIS",
                    maxResults = 3,
                    nowMs = now
                )
                latencies[run] = res.latencyMs
                if (res.items.any { it.entity.id == needleId }) hitsTop3++
            }
            val sorted = latencies.sorted()
            val p50 = sorted[sorted.size / 2]
            val p95 = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]
            val runtime = Runtime.getRuntime()
            val usedHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
            println(
                "MNEMOSYNE_BENCH_HOST records=$targetCount warmP50Ms=$p50 warmP95Ms=$p95 " +
                    "recallAt3=$hitsTop3/15 vectorMatrixBytes=${targetCount * LocalSemanticEmbedder.DIM} heapMb=${"%.1f".format(usedHeapMb)}"
            )
            assertEquals("Expected 100% Recall@3 for needle at $targetCount records", 15, hitsTop3)
            if (targetCount <= 10_000) {
                assertTrue("Expected <200ms warm p95 at $targetCount records (was ${p95}ms)", p95 < 200L)
            }
        }
    }
}
