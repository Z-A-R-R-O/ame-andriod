package com.opendroid.ai.core.cognition

import android.os.PowerManager
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.data.db.dao.MnemosyneDao
import com.opendroid.ai.data.db.entities.MemoryAccessScope
import com.opendroid.ai.data.db.entities.MnemosyneMemoryEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class ReflexEventKind {
    TASK_COMPLETED,
    UPCOMING_COMMITMENT,
    MEMORY_CORRECTION,
    PROJECT_CHANGED,
    NETWORK_RESTORED,
    PROVIDER_FAILED,
    AUTHORIZED_NOTIFICATION
}

@Serializable
data class ReflexPreferences(
    val enabled: Boolean = true,
    val notifyOnTaskCompletion: Boolean = true,
    val notifyOnCommitments: Boolean = true,
    val notifyOnProviderFailover: Boolean = true,
    val quietHoursEnabled: Boolean = true,
    val quietStartHour24: Int = 23,
    val quietEndHour24: Int = 7,
    val cooldownMillis: Long = 60_000L
)

@Serializable
enum class ReflexPriority(val weight: Int) {
    LOW(1),
    NORMAL(2),
    HIGH(3),
    URGENT(4)
}

@Serializable
data class ReflexQueuedEvent(
    val id: String = UUID.randomUUID().toString(),
    val kind: ReflexEventKind,
    val priority: ReflexPriority = ReflexPriority.NORMAL,
    val dedupKey: String,
    val title: String,
    val detail: String,
    val suggestedAction: String? = null,
    val enqueuedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class ReflexDispatchedAlert(
    val dedupKey: String,
    val kind: String,
    val title: String,
    val detail: String,
    val dispatchedAtMs: Long,
    val suppressedReason: String? = null,
    val priority: String = ReflexPriority.NORMAL.name,
    val suggestedAction: String? = null
)

/**
 * REFLEX ULTRA — Event-driven reactive engine with persistent deduplication ledger, per-key cooldowns,
 * configurable quiet hours, and zero heavyweight background model loops.
 */
class ReflexUltraEngine(
    private val stateFile: File? = null
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val lastSeenByKey = HashMap<String, Long>()
    private val _preferences = MutableStateFlow(ReflexPreferences())
    val preferences: StateFlow<ReflexPreferences> = _preferences.asStateFlow()

    private val _history = MutableStateFlow<List<ReflexDispatchedAlert>>(emptyList())
    val history: StateFlow<List<ReflexDispatchedAlert>> = _history.asStateFlow()

    private val _pendingQueue = MutableStateFlow<List<ReflexQueuedEvent>>(emptyList())
    val pendingQueue: StateFlow<List<ReflexQueuedEvent>> = _pendingQueue.asStateFlow()

    private val queueFile: File? = stateFile?.let { File(it.parentFile, "reflex_queue.json") }

    init {
        loadPersistedLedger()
        loadPersistedQueue()
    }

    fun updatePreferences(prefs: ReflexPreferences) {
        _preferences.value = prefs
    }

    fun isWithinQuietHours(hour24: Int, prefs: ReflexPreferences = _preferences.value): Boolean {
        if (!prefs.quietHoursEnabled) return false
        val s = prefs.quietStartHour24.coerceIn(0, 23)
        val e = prefs.quietEndHour24.coerceIn(0, 23)
        return if (s <= e) {
            hour24 in s until e
        } else {
            hour24 >= s || hour24 < e
        }
    }

    fun enqueueEvent(event: ReflexQueuedEvent): Boolean {
        if (!_preferences.value.enabled) return false
        val existing = _pendingQueue.value
        if (existing.any { it.dedupKey == event.dedupKey }) return false
        _pendingQueue.value = (existing + event).sortedByDescending { it.priority.weight }.take(64)
        persistQueue()
        return true
    }

    fun drainDispatchableEvents(
        nowMs: Long = System.currentTimeMillis(),
        hour24: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        permissionGranted: Boolean = true
    ): List<ReflexDispatchedAlert> {
        val queued = _pendingQueue.value
        if (queued.isEmpty()) return emptyList()
        val remaining = mutableListOf<ReflexQueuedEvent>()
        val results = mutableListOf<ReflexDispatchedAlert>()
        for (item in queued.sortedByDescending { it.priority.weight }) {
            val alert = evaluateAndRecord(
                kind = item.kind,
                dedupKey = item.dedupKey,
                title = item.title,
                detail = item.detail,
                nowMs = nowMs,
                hour24 = hour24,
                permissionGranted = permissionGranted,
                priority = item.priority,
                suggestedAction = item.suggestedAction
            )
            results += alert
            if (alert.suppressedReason == "Quiet hours active") {
                remaining += item
            }
        }
        _pendingQueue.value = remaining
        persistQueue()
        return results
    }

    /**
     * Scans overdue commitments and unfinished projects on explicit request / authorized tick
     * without running intrusive background monitoring loops (SYNCHRONY Section 07).
     */
    suspend fun scanUnfinishedAndOverdue(
        synapse: SynapseAndChronosEngine,
        nowMs: Long = System.currentTimeMillis()
    ): List<ReflexQueuedEvent> {
        if (!_preferences.value.enabled) return emptyList()
        val enqueued = mutableListOf<ReflexQueuedEvent>()
        for (c in synapse.getOverdueCommitments(nowMs).take(5)) {
            val evt = ReflexQueuedEvent(
                kind = ReflexEventKind.UPCOMING_COMMITMENT,
                priority = ReflexPriority.HIGH,
                dedupKey = "overdue:${c.logicalKey}:${c.dueAtMs}",
                title = "Overdue commitment",
                detail = c.content,
                suggestedAction = "Resume or reschedule '${c.content.take(48)}'",
                enqueuedAtMs = nowMs
            )
            if (enqueueEvent(evt)) enqueued += evt
        }
        for (p in synapse.getUnfinishedProjects(allowLocalOnly = true).take(5)) {
            val projName = p.projectTag ?: "project"
            val evt = ReflexQueuedEvent(
                kind = ReflexEventKind.PROJECT_CHANGED,
                priority = ReflexPriority.NORMAL,
                dedupKey = "unfinished:$projName:${p.logicalKey}",
                title = "Unfinished project: $projName",
                detail = p.content,
                suggestedAction = "Continue $projName: ${p.content.take(48)}",
                enqueuedAtMs = nowMs
            )
            if (enqueueEvent(evt)) enqueued += evt
        }
        return enqueued
    }

    fun evaluateAndRecord(
        kind: ReflexEventKind,
        dedupKey: String,
        title: String,
        detail: String,
        nowMs: Long = System.currentTimeMillis(),
        hour24: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        permissionGranted: Boolean = true,
        priority: ReflexPriority = ReflexPriority.NORMAL,
        suggestedAction: String? = null
    ): ReflexDispatchedAlert {
        val prefs = _preferences.value
        val bypassQuiet = priority == ReflexPriority.URGENT && permissionGranted
        val suppressedReason = when {
            !prefs.enabled -> "Reflex alerts disabled"
            !permissionGranted -> "Permission not granted"
            kind == ReflexEventKind.TASK_COMPLETED && !prefs.notifyOnTaskCompletion -> "Task alerts muted"
            kind == ReflexEventKind.UPCOMING_COMMITMENT && !prefs.notifyOnCommitments -> "Commitment alerts muted"
            kind == ReflexEventKind.PROVIDER_FAILED && !prefs.notifyOnProviderFailover -> "Failover alerts muted"
            !bypassQuiet && isWithinQuietHours(hour24, prefs) && kind != ReflexEventKind.MEMORY_CORRECTION -> "Quiet hours active"
            else -> {
                val prev = lastSeenByKey[dedupKey]
                if (prev != null && (nowMs - prev) < prefs.cooldownMillis) {
                    "Deduplicated within ${prefs.cooldownMillis}ms cooldown"
                } else {
                    null
                }
            }
        }

        if (suppressedReason == null) {
            lastSeenByKey[dedupKey] = nowMs
        }
        val alert = ReflexDispatchedAlert(
            dedupKey = dedupKey,
            kind = kind.name,
            title = title,
            detail = detail,
            dispatchedAtMs = nowMs,
            suppressedReason = suppressedReason,
            priority = priority.name,
            suggestedAction = suggestedAction
        )
        _history.value = (listOf(alert) + _history.value).take(50)
        persistLedger()
        return alert
    }

    private fun loadPersistedQueue() {
        val file = queueFile ?: return
        if (!file.exists()) return
        runCatching {
            _pendingQueue.value = json.decodeFromString<List<ReflexQueuedEvent>>(file.readText())
        }
    }

    private fun persistQueue() {
        val file = queueFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(_pendingQueue.value))
        }
    }

    private fun loadPersistedLedger() {
        val file = stateFile ?: return
        if (!file.exists()) return
        runCatching {
            val saved = json.decodeFromString<List<ReflexDispatchedAlert>>(file.readText())
            _history.value = saved
            for (item in saved) {
                if (item.suppressedReason == null) {
                    val prev = lastSeenByKey[item.dedupKey] ?: 0L
                    if (item.dispatchedAtMs > prev) lastSeenByKey[item.dedupKey] = item.dispatchedAtMs
                }
            }
        }
    }

    private fun persistLedger() {
        val file = stateFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(_history.value))
        }
    }
}

data class DreamMaintenanceReport(
    val executed: Boolean,
    val blockedReason: String? = null,
    val duplicatesConsolidated: Int = 0,
    val projectSummariesUpdated: Int = 0,
    val contradictionsResolved: Int = 0,
    val elapsedMs: Long = 0L
)

/**
 * DREAM — Resource-aware background memory consolidation & index hygiene.
 * Runs ONLY when audio is idle, thermal status < SEVERE, and battery/memory gates allow.
 * Never leaks private memories to external providers.
 */
@Singleton
class DreamConsolidator @Inject constructor(
    private val dao: MnemosyneDao,
    private val mnemosyne: MnemosyneUltraEngine
) {
    suspend fun runMaintenanceIfAllowed(
        audioState: AudioSessionState,
        thermalStatus: Int,
        batteryPercent: Int,
        lowMemory: Boolean
    ): DreamMaintenanceReport {
        if (audioState == AudioSessionState.LISTENING ||
            audioState == AudioSessionState.SPEAKING ||
            audioState == AudioSessionState.TRANSCRIBING
        ) {
            return DreamMaintenanceReport(executed = false, blockedReason = "Deferred: active audio session ($audioState).")
        }
        if (thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return DreamMaintenanceReport(executed = false, blockedReason = "Deferred: thermal status ($thermalStatus) >= SEVERE.")
        }
        if (batteryPercent in 1..14) {
            return DreamMaintenanceReport(executed = false, blockedReason = "Deferred: low battery ($batteryPercent%).")
        }
        if (lowMemory) {
            return DreamMaintenanceReport(executed = false, blockedReason = "Deferred: Android low-memory condition active.")
        }

        val t0 = System.nanoTime()
        val allValid = dao.getAll().filter { it.isCurrentValid }
        var dupesRemoved = 0
        var contradictionsFixed = 0

        // 1. Deduplicate identical (category + logicalKey + normalized content) OR older active duplicates on same key
        val byKey = allValid.groupBy { it.logicalKey }
        for ((key, list) in byKey) {
            if (key.isBlank() || list.size <= 1) continue
            val sorted = list.sortedByDescending { it.updatedAtMs }
            val newest = sorted.first()
            for (older in sorted.drop(1)) {
                if (older.content.equals(newest.content, ignoreCase = true)) {
                    dao.cascadeDeleteMemory(older.id)
                    dupesRemoved++
                } else {
                    dao.markSupersededByLogicalKey(key, newest.id, newest.updatedAtMs)
                    contradictionsFixed++
                }
            }
        }

        // 2. Rebuild local project summaries (strictly tracking localOnlyRestricted provenance)
        val projects = allValid.mapNotNull { it.projectTag }.distinct()
        var summariesUpdated = 0
        for (proj in projects) {
            val entries = allValid.filter { it.projectTag.equals(proj, ignoreCase = true) }
                .sortedByDescending { it.updatedAtMs }
            if (entries.isNotEmpty()) {
                val hasPrivateLocal = entries.any { it.accessScope == MemoryAccessScope.LOCAL_ONLY_NEVER_CLOUD.name }
                val digest = entries.take(5).joinToString(" | ") { "${it.category}: ${it.content.take(90)}" }
                mnemosyne.updateProjectSummary(proj, digest, entries.size, localOnly = hasPrivateLocal)
                summariesUpdated++
            }
        }

        if (dupesRemoved > 0 || contradictionsFixed > 0) {
            mnemosyne.invalidateWarmIndex()
        }
        mnemosyne.ensureWarmIndexLoaded()
        val elapsed = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        return DreamMaintenanceReport(
            executed = true,
            duplicatesConsolidated = dupesRemoved,
            projectSummariesUpdated = summariesUpdated,
            contradictionsResolved = contradictionsFixed,
            elapsedMs = elapsed
        )
    }
}
