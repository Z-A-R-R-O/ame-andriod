package com.opendroid.ai.core.aora

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class AlwaysAliveHealthSnapshot(
    val alwaysAliveEnabled: Boolean = false,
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
    private const val MAX_HISTORY = 25
    private val json = Json { ignoreUnknownKeys = true }

    @Suppress("DEPRECATION")
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_MULTI_PROCESS)

    @Synchronized
    fun read(context: Context): AlwaysAliveHealthSnapshot {
        val raw = runCatching { prefs(context).getString(KEY_JSON, null) }.getOrNull() ?: return AlwaysAliveHealthSnapshot()
        return runCatching { json.decodeFromString<AlwaysAliveHealthSnapshot>(raw) }
            .getOrDefault(AlwaysAliveHealthSnapshot())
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
        runCatching {
            prefs(context).edit(commit = true) {
                putString(KEY_JSON, json.encodeToString(next))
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
            cur.copy(
                alwaysAliveEnabled = alwaysAliveEnabled,
                allowScreenOffStandby = allowScreenOffStandby,
                phraseModeName = phraseModeName,
                sensitivityName = sensitivityName,
                pronunciationName = pronunciationName
            )
        }

    private fun formatTs(epochMs: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(epochMs))
}
