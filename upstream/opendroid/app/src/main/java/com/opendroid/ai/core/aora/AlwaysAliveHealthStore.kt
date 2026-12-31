package com.opendroid.ai.core.aora

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class MicSafetyState(
    val micOff: Boolean = false,
    val ambiguous: Boolean = false,
    val reason: String? = null,
    val updatedAtMs: Long = 0L
)

enum class MicStartDecision {
    ALLOW,
    DENY_MIC_OFF,
    DENY_AMBIGUOUS_STATE,
    DENY_PERMISSION_MISSING,
    DENY_DISABLED
}

/**
 * Shared fail-closed gate for sentinel startup, sticky restarts, boot recovery, and wake handoff.
 */
object SentinelMicStartPolicy {
    fun evaluate(
        micSafety: MicSafetyState,
        permissionGranted: Boolean,
        alwaysAliveEnabled: Boolean
    ): MicStartDecision {
        if (micSafety.ambiguous) return MicStartDecision.DENY_AMBIGUOUS_STATE
        if (micSafety.micOff) return MicStartDecision.DENY_MIC_OFF
        if (!permissionGranted) return MicStartDecision.DENY_PERMISSION_MISSING
        if (!alwaysAliveEnabled) return MicStartDecision.DENY_DISABLED
        return MicStartDecision.ALLOW
    }

    fun shouldBlockForeverReason(reason: String?): Boolean {
        if (reason == null) return false
        return reason.contains("permission", ignoreCase = true) ||
            reason.contains("turned off", ignoreCase = true) ||
            reason.contains("disabled", ignoreCase = true) ||
            reason.contains("ambiguous", ignoreCase = true) ||
            reason.contains("mic off", ignoreCase = true)
    }
}

/**
 * Durable cross-process mic-off store backed by an atomic file with fsync.
 * Fails closed (`micOff = true, ambiguous = true`) whenever the file exists in a corrupted,
 * truncated, empty, unreadable, or unparseable state.
 */
class DurableMicOffStore(
    private val stateFile: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun readState(): MicSafetyState {
        return try {
            if (!stateFile.exists()) {
                return MicSafetyState(micOff = false, ambiguous = false)
            }
            if (!stateFile.isFile || !stateFile.canRead()) {
                return MicSafetyState(
                    micOff = true,
                    ambiguous = true,
                    reason = "Mic safety state unreadable"
                )
            }
            val raw = stateFile.readText(StandardCharsets.UTF_8).trim()
            if (raw.isEmpty()) {
                return MicSafetyState(
                    micOff = true,
                    ambiguous = true,
                    reason = "Mic safety state empty"
                )
            }
            val parsed = json.decodeFromString<MicSafetyState>(raw)
            if (parsed.ambiguous) {
                parsed.copy(micOff = true)
            } else {
                parsed
            }
        } catch (t: Throwable) {
            MicSafetyState(
                micOff = true,
                ambiguous = true,
                reason = "Mic safety state ambiguous: ${t.javaClass.simpleName}"
            )
        }
    }

    fun isMicOff(): Boolean {
        val state = readState()
        return state.micOff || state.ambiguous
    }

    fun setMicOff(off: Boolean, reason: String? = null): Boolean {
        val payload = MicSafetyState(
            micOff = off,
            ambiguous = false,
            reason = reason,
            updatedAtMs = clockMs()
        )
        return writeAtomic(stateFile, json.encodeToString(payload))
    }

    companion object {
        internal fun writeAtomic(target: File, content: String): Boolean {
            val parent = target.parentFile ?: return false
            if (!parent.exists() && !parent.mkdirs()) {
                return false
            }
            val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
            return try {
                FileOutputStream(tmp).use { fos ->
                    fos.write(content.toByteArray(StandardCharsets.UTF_8))
                    fos.flush()
                    fos.fd.sync()
                }
                val moved = try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    true
                } catch (_: Throwable) {
                    try {
                        Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        true
                    } catch (_: Throwable) {
                        tmp.renameTo(target)
                    }
                }
                if (!moved) {
                    runCatching { tmp.delete() }
                }
                moved
            } catch (_: Throwable) {
                runCatching { tmp.delete() }
                false
            }
        }
    }
}

@Serializable
data class AlwaysAliveHealthSnapshot(
    val alwaysAliveEnabled: Boolean = false,
    val micOff: Boolean = false,
    val allowScreenOffStandby: Boolean = false,
    val phraseModeName: String = "BOTH",
    val sensitivityName: String = "BALANCED",
    val pronunciationName: String = "AH_MEH",
    val sentinelStandbyActive: Boolean = false,
    val sentinelHeartbeatEpochMs: Long = 0L,
    val lastWakePhrase: String = "",
    val lastWakeEpochMs: Long = 0L,
    val lastWakeRms: Float = 0f,
    val lastWakeSnrRatio: Float = 0f,
    val totalActivations: Long = 0L,
    val recoveryCount: Long = 0L,
    val lastMicError: String? = null,
    val lastBootRecoveryNote: String? = null,
    val recoveryHistory: List<String> = emptyList()
)

/**
 * Process-safe persistent status and recovery ledger shared cleanly between `:aora` sentinel,
 * [BootReceiver], [OpenDroidService], and the Always Alive Settings panel.
 *
 * Strictly stores operational counters, timestamps, and recovery reasons — NEVER stores PCM audio,
 * speaker embeddings, or conversation transcripts.
 */
object AlwaysAliveHealthStore {

    private const val PREFS_NAME = "aora_always_alive_health_v1"
    private const val KEY_JSON = "snapshot_json"
    private const val MIC_SAFETY_FILE_NAME = "aora_mic_safety_state.v1"
    private const val HEALTH_FILE_NAME = "aora_always_alive_health.v1"
    private const val MAX_HISTORY = 25
    private val json = Json { ignoreUnknownKeys = true }

    @Suppress("DEPRECATION")
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_MULTI_PROCESS)

    private fun micSafetyFile(context: Context): File =
        File(context.applicationContext.filesDir, MIC_SAFETY_FILE_NAME)

    private fun healthFile(context: Context): File =
        File(context.applicationContext.filesDir, HEALTH_FILE_NAME)

    private fun micStore(context: Context): DurableMicOffStore =
        DurableMicOffStore(micSafetyFile(context))

    /**
     * Reads durable cross-process mic-off state directly from disk (no cross-process cache).
     * Fails closed on any read/parse error.
     */
    fun readMicSafetyState(context: Context): MicSafetyState =
        runCatching { micStore(context).readState() }
            .getOrElse { err ->
                MicSafetyState(
                    micOff = true,
                    ambiguous = true,
                    reason = "Mic safety read failed: ${err.javaClass.simpleName}"
                )
            }

    fun isMicOff(context: Context): Boolean {
        val state = readMicSafetyState(context)
        return state.micOff || state.ambiguous
    }

    /**
     * Atomically commits durable cross-process mic-off state to disk with fsync before updating
     * the operational health snapshot.
     */
    @Synchronized
    fun setMicOff(context: Context, off: Boolean, reason: String? = null): Boolean {
        val persisted = runCatching { micStore(context).setMicOff(off, reason) }.getOrDefault(false)
        update(context) { cur ->
            val now = System.currentTimeMillis()
            val entry = "${formatTs(now)} ${if (off) "MIC_OFF_PERSISTED" else "MIC_ON_PERSISTED"}" +
                (reason?.let { " ($it)" } ?: "")
            cur.copy(
                micOff = off,
                alwaysAliveEnabled = if (off) false else cur.alwaysAliveEnabled,
                sentinelStandbyActive = if (off) false else cur.sentinelStandbyActive,
                recoveryHistory = cur.recoveryHistory + entry
            )
        }
        return persisted
    }

    @Synchronized
    fun read(context: Context): AlwaysAliveHealthSnapshot {
        val micSafety = readMicSafetyState(context)
        val fileSnapshot = runCatching {
            val file = healthFile(context)
            if (file.exists() && file.isFile) {
                val raw = file.readText(StandardCharsets.UTF_8).trim()
                if (raw.isNotEmpty()) json.decodeFromString<AlwaysAliveHealthSnapshot>(raw) else null
            } else {
                null
            }
        }.getOrNull()
        val base = fileSnapshot ?: runCatching {
            val raw = prefs(context).getString(KEY_JSON, null) ?: return@runCatching AlwaysAliveHealthSnapshot()
            json.decodeFromString<AlwaysAliveHealthSnapshot>(raw)
        }.getOrDefault(AlwaysAliveHealthSnapshot())
        return if (micSafety.micOff || micSafety.ambiguous) {
            base.copy(
                micOff = true,
                alwaysAliveEnabled = false,
                sentinelStandbyActive = false
            )
        } else {
            base.copy(micOff = false)
        }
    }

    @Synchronized
    fun update(context: Context, transform: (AlwaysAliveHealthSnapshot) -> AlwaysAliveHealthSnapshot): AlwaysAliveHealthSnapshot {
        val current = read(context)
        val next = transform(current).let { snap ->
            if (snap.recoveryHistory.size > MAX_HISTORY) {
                snap.copy(recoveryHistory = snap.recoveryHistory.takeLast(MAX_HISTORY))
            } else {
                snap
            }
        }
        val encoded = json.encodeToString(next)
        runCatching {
            DurableMicOffStore.writeAtomic(healthFile(context), encoded)
        }
        runCatching {
            prefs(context).edit(commit = true) {
                putString(KEY_JSON, encoded)
            }
        }
        return next
    }

    fun recordActivation(context: Context, phrase: String, rms: Float, snrRatio: Float): AlwaysAliveHealthSnapshot {
        val now = System.currentTimeMillis()
        val entry = "${formatTs(now)} WAKE '$phrase' (rms=${"%.4f".format(Locale.US, rms)}, snr=${"%.2f".format(Locale.US, snrRatio)})"
        return update(context) { cur ->
            cur.copy(
                lastWakePhrase = phrase,
                lastWakeEpochMs = now,
                lastWakeRms = rms,
                lastWakeSnrRatio = snrRatio,
                totalActivations = cur.totalActivations + 1L,
                lastMicError = null,
                recoveryHistory = cur.recoveryHistory + entry
            )
        }
    }

    fun recordEvent(
        context: Context,
        event: String,
        incrementRecovery: Boolean = false,
        micError: String? = null,
        clearMicError: Boolean = false,
        bootNote: String? = null
    ): AlwaysAliveHealthSnapshot {
        val now = System.currentTimeMillis()
        val entry = "${formatTs(now)} $event"
        return update(context) { cur ->
            cur.copy(
                recoveryCount = cur.recoveryCount + if (incrementRecovery) 1L else 0L,
                lastMicError = when {
                    clearMicError -> null
                    micError != null -> micError
                    else -> cur.lastMicError
                },
                lastBootRecoveryNote = bootNote ?: cur.lastBootRecoveryNote,
                recoveryHistory = cur.recoveryHistory + entry
            )
        }
    }

    fun markHeartbeat(context: Context, standbyActive: Boolean): AlwaysAliveHealthSnapshot =
        update(context) { cur ->
            cur.copy(
                sentinelStandbyActive = standbyActive,
                sentinelHeartbeatEpochMs = System.currentTimeMillis()
            )
        }

    fun syncPreferences(
        context: Context,
        alwaysAliveEnabled: Boolean,
        allowScreenOffStandby: Boolean,
        phraseModeName: String,
        sensitivityName: String,
        pronunciationName: String
    ): AlwaysAliveHealthSnapshot =
        update(context) { cur ->
            val effectiveAlwaysAlive = if (cur.micOff) false else alwaysAliveEnabled
            cur.copy(
                alwaysAliveEnabled = effectiveAlwaysAlive,
                allowScreenOffStandby = allowScreenOffStandby,
                phraseModeName = phraseModeName,
                sensitivityName = sensitivityName,
                pronunciationName = pronunciationName
            )
        }

    private fun formatTs(epochMs: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(epochMs))
}
