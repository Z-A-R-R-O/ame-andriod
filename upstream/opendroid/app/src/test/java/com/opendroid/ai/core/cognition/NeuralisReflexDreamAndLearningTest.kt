package com.opendroid.ai.core.cognition

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MemoryProvenance
import com.opendroid.ai.data.db.entities.MnemosyneCategory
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
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NeuralisReflexDreamAndLearningTest {

    private lateinit var db: OpenDroidDatabase
    private lateinit var mnemosyne: MnemosyneUltraEngine
    private lateinit var synapse: SynapseAndChronosEngine
    private lateinit var dream: DreamConsolidator

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        mnemosyne = MnemosyneUltraEngine(db.mnemosyneDao())
        synapse = SynapseAndChronosEngine(mnemosyne, db.mnemosyneDao())
        dream = DreamConsolidator(db.mnemosyneDao(), mnemosyne)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `synapse protects owner confirmed facts from agent inference overwrites and preserves project continuity`() = runBlocking {
        val owner = synapse.recordWithProvenanceGuard(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "release_target",
            content = "Galaxy S24 SM-S921B is the target physical device.",
            projectTag = "NEURALIS",
            provenance = MemoryProvenance.OWNER_CONFIRMED
        )
        assertNotNull(owner)

        // Agent inference on the same logical key must be blocked
        val inferred = synapse.recordWithProvenanceGuard(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "release_target",
            content = "Guessing maybe Pixel 9.",
            projectTag = "NEURALIS",
            provenance = MemoryProvenance.AGENT_INFERRED
        )
        assertNull(inferred)

        val bundle = synapse.getProjectContinuity("NEURALIS")
        assertEquals(1, bundle.confirmedDecisions.size)
        assertTrue(bundle.confirmedDecisions.first().content.contains("Galaxy S24"))
    }

    @Test
    fun `reflex ultra handles persistence deduplication cooldown quiet hours and permissions`() {
        val dir = Files.createTempDirectory("reflex-test").toFile()
        try {
            val ledger = File(dir, "reflex_ledger.json")
            val reflex = ReflexUltraEngine(ledger)
            reflex.updatePreferences(ReflexPreferences(quietHoursEnabled = true, quietStartHour24 = 23, quietEndHour24 = 7, cooldownMillis = 30_000L))

            val first = reflex.evaluateAndRecord(
                kind = ReflexEventKind.TASK_COMPLETED,
                dedupKey = "build_apk",
                title = "Build finished",
                detail = "Release APK built",
                nowMs = 100_000L,
                hour24 = 14
            )
            assertNull(first.suppressedReason)

            val dup = reflex.evaluateAndRecord(
                kind = ReflexEventKind.TASK_COMPLETED,
                dedupKey = "build_apk",
                title = "Build finished",
                detail = "Release APK built",
                nowMs = 105_000L,
                hour24 = 14
            )
            assertNotNull(dup.suppressedReason)

            val quietBlocked = reflex.evaluateAndRecord(
                kind = ReflexEventKind.UPCOMING_COMMITMENT,
                dedupKey = "meeting_1",
                title = "Meeting",
                detail = "Check notes",
                nowMs = 200_000L,
                hour24 = 23
            )
            assertEquals("Quiet hours active", quietBlocked.suppressedReason)

            val permBlocked = reflex.evaluateAndRecord(
                kind = ReflexEventKind.AUTHORIZED_NOTIFICATION,
                dedupKey = "notif_1",
                title = "Notification",
                detail = "Text",
                nowMs = 300_000L,
                hour24 = 14,
                permissionGranted = false
            )
            assertEquals("Permission not granted", permBlocked.suppressedReason)

            // Verify reload preserves ledger across process restart
            val reloaded = ReflexUltraEngine(ledger)
            assertEquals(4, reloaded.history.value.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `dream maintenance respects audio thermal battery resource gates and consolidates duplicates`() = runBlocking {
        mnemosyne.recordMemory(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "dup_key",
            content = "Repeated project milestone fact",
            projectTag = "AME",
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD,
            supersedeSameKey = false
        )
        mnemosyne.recordMemory(
            category = MnemosyneCategory.PROJECT,
            logicalKey = "dup_key",
            content = "Repeated project milestone fact",
            projectTag = "AME",
            accessScope = MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD,
            supersedeSameKey = false
        )

        val blockedVoice = dream.runMaintenanceIfAllowed(AudioSessionState.SPEAKING, PowerManager.THERMAL_STATUS_NONE, 85, false)
        assertFalse(blockedVoice.executed)

        val blockedThermal = dream.runMaintenanceIfAllowed(AudioSessionState.STANDBY, PowerManager.THERMAL_STATUS_SEVERE, 85, false)
        assertFalse(blockedThermal.executed)

        val blockedBattery = dream.runMaintenanceIfAllowed(AudioSessionState.STANDBY, PowerManager.THERMAL_STATUS_NONE, 10, false)
        assertFalse(blockedBattery.executed)

        val ok = dream.runMaintenanceIfAllowed(AudioSessionState.STANDBY, PowerManager.THERMAL_STATUS_NONE, 85, false)
        assertTrue(ok.executed)
        assertEquals(1, ok.duplicatesConsolidated)
        assertEquals(1, ok.projectSummariesUpdated)
        val summaries = db.mnemosyneDao().getAllSummaries()
        assertTrue(summaries.any { it.projectTag == "AME" && it.localOnlyRestricted })
    }
}
