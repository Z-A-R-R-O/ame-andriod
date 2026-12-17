package com.opendroid.ai.core.voice

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlinx.serialization.Serializable

/**
 * Thermal/memory operating zones governing OmniVoice step budget and Kokoro fallback.
 */
enum class ThermalZone(val label: String) {
    COOL("Cool"),
    WARM("Warm"),
    HOT("Hot"),
    CRITICAL("Critical")
}

/**
 * User-selectable generation profile for OmniVoice Adaptive.
 */
@Serializable
enum class OmniVoiceGenerationMode(
    val id: String,
    val label: String,
    val summary: String,
    val defaultSteps: Int,
    val cfgMode: CfgScheduleMode
) {
    AUTO(
        id = "auto",
        label = "Adaptive",
        summary = "Matches step budget (4-8 Even/Odd) to utterance expressiveness & thermal headroom",
        defaultSteps = 6,
        cfgMode = CfgScheduleMode.EVEN_ODD
    ),
    INSTANT(
        id = "instant",
        label = "Instant",
        summary = "5 steps Even/Odd CFG for lowest intelligible conversational latency",
        defaultSteps = 5,
        cfgMode = CfgScheduleMode.EVEN_ODD
    ),
    NATURAL(
        id = "natural",
        label = "Natural",
        summary = "6 steps Even/Odd CFG (auto-ups to 8 for native tags)",
        defaultSteps = 6,
        cfgMode = CfgScheduleMode.EVEN_ODD
    ),
    EXPRESSIVE(
        id = "expressive",
        label = "Expressive",
        summary = "8 steps Full CFG for maximum emotional nuance & speaker match",
        defaultSteps = 8,
        cfgMode = CfgScheduleMode.FULL
    ),
    ULTRA(
        id = "ultra",
        label = "Ultra (Golden)",
        summary = "16 steps Full CFG matching ANGELIC golden signature quality",
        defaultSteps = 16,
        cfgMode = CfgScheduleMode.FULL
    ),
    PROTECTION(
        id = "protection",
        label = "Thermal Guard",
        summary = "Conserves thermal/RAM headroom or yields cleanly to GPU Kokoro",
        defaultSteps = 5,
        cfgMode = CfgScheduleMode.EVEN_ODD
    )
}

data class ThermalTelemetrySnapshot(
    val osThermalStatus: Int = 0,
    val batteryTempC: Float? = null,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val availableRamMb: Long = 4096L,
    val lowMemoryFlag: Boolean = false,
    val recentMeanRtf: Float? = null,
    val consecutiveSlowTurns: Int = 0
)

/**
 * Hysteresis-guarded thermal & memory policy combining:
 * 1. Android OS thermal status (`PowerManager.getCurrentThermalStatus`, API 29+)
 * 2. Measured sustained RTF drift from real OmniVoice inference
 * 3. Supplementary battery temperature & level
 * 4. System available memory (`ActivityManager.MemoryInfo`)
 */
class VoiceThermalPolicy(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var currentZone: ThermalZone = ThermalZone.COOL
    private var lastEscalationMs: Long = 0L
    private var fallbackActive: Boolean = false
    private var fallbackEnteredMs: Long = 0L
    private val recentRtfs = ArrayDeque<Float>()
    private var consecutiveSlowTurns: Int = 0

    @Synchronized
    fun recordSynthesisTurn(rtf: Float) {
        if (rtf <= 0f || rtf.isNaN()) return
        if (recentRtfs.size >= MAX_RTF_WINDOW) {
            recentRtfs.removeFirst()
        }
        recentRtfs.addLast(rtf)
        if (rtf > SUSTAINED_SLOW_RTF_THRESHOLD) {
            consecutiveSlowTurns += 1
        } else if (rtf < RECOVERY_RTF_THRESHOLD) {
            consecutiveSlowTurns = 0
        }
    }

    @Synchronized
    fun resetTelemetry() {
        recentRtfs.clear()
        consecutiveSlowTurns = 0
        currentZone = ThermalZone.COOL
        fallbackActive = false
        lastEscalationMs = 0L
        fallbackEnteredMs = 0L
    }

    @Synchronized
    fun recentAverageRtf(): Float? =
        if (recentRtfs.isEmpty()) null else recentRtfs.average().toFloat()

    @Synchronized
    fun isGpuThermalEmergency(s: ThermalTelemetrySnapshot): Boolean =
        s.osThermalStatus >= THERMAL_STATUS_SEVERE ||
            (s.batteryTempC != null && s.batteryTempC >= BATTERY_CRITICAL_C)

    @Synchronized
    fun isHardThermalOrMemoryEmergency(s: ThermalTelemetrySnapshot): Boolean =
        isGpuThermalEmergency(s) ||
            s.lowMemoryFlag ||
            s.availableRamMb < CRITICAL_MIN_FREE_RAM_MB ||
            currentZone == ThermalZone.CRITICAL

    @Synchronized
    fun isKokoroFallbackActive(): Boolean = fallbackActive

    @Synchronized
    fun currentThermalZone(): ThermalZone = currentZone

    @Synchronized
    fun evaluate(snapshot: ThermalTelemetrySnapshot, autoAdaptEnabled: Boolean): ThermalZone {
        val now = clockMs()
        val effectiveSlowCount = maxOf(snapshot.consecutiveSlowTurns, consecutiveSlowTurns)
        val effectiveAvgRtf = snapshot.recentMeanRtf ?: recentAverageRtf()

        val rawZone = classifyRawZone(snapshot, effectiveAvgRtf, effectiveSlowCount)

        if (rawZone.ordinal >= currentZone.ordinal) {
            if (rawZone.ordinal > currentZone.ordinal) {
                lastEscalationMs = now
            }
            currentZone = rawZone
        } else {
            // Apply hysteresis + minimum dwell cooldown before stepping down a thermal zone.
            val cooldownRequiredMs = when (currentZone) {
                ThermalZone.CRITICAL -> CRITICAL_COOLDOWN_MS
                ThermalZone.HOT -> HOT_COOLDOWN_MS
                ThermalZone.WARM -> WARM_COOLDOWN_MS
                ThermalZone.COOL -> 0L
            }
            if ((now - lastEscalationMs) >= cooldownRequiredMs && canStepDownSafely(snapshot, currentZone)) {
                currentZone = ThermalZone.entries[(currentZone.ordinal - 1).coerceAtLeast(0)]
                lastEscalationMs = now
            }
        }

        val shouldFallback = autoAdaptEnabled && (
            currentZone == ThermalZone.CRITICAL ||
                snapshot.lowMemoryFlag ||
                snapshot.availableRamMb < CRITICAL_MIN_FREE_RAM_MB ||
                effectiveSlowCount >= CONSECUTIVE_FALLBACK_TURNS
            )

        if (shouldFallback && !fallbackActive) {
            fallbackActive = true
            fallbackEnteredMs = now
        } else if (fallbackActive) {
            val dwellPassed = (now - fallbackEnteredMs) >= FALLBACK_MIN_DWELL_MS
            val systemRecovered = currentZone.ordinal <= ThermalZone.WARM.ordinal &&
                !snapshot.lowMemoryFlag &&
                snapshot.availableRamMb >= SAFE_RECOVERY_FREE_RAM_MB &&
                (effectiveAvgRtf == null || effectiveAvgRtf <= RECOVERY_RTF_THRESHOLD) &&
                effectiveSlowCount == 0
            if (dwellPassed && systemRecovered) {
                fallbackActive = false
            }
        }

        return currentZone
    }

    private fun classifyRawZone(
        s: ThermalTelemetrySnapshot,
        avgRtf: Float?,
        slowTurns: Int
    ): ThermalZone {
        val batteryHot = s.batteryTempC != null && s.batteryTempC >= BATTERY_HOT_C
        val batteryCritical = s.batteryTempC != null && s.batteryTempC >= BATTERY_CRITICAL_C
        val lowBatteryHot = s.batteryPercent != null && s.batteryPercent <= LOW_BATTERY_PCT && !s.isCharging
        val lowRam = s.lowMemoryFlag || s.availableRamMb < CRITICAL_MIN_FREE_RAM_MB

        return when {
            s.osThermalStatus >= THERMAL_STATUS_SEVERE ||
                batteryCritical ||
                lowRam ||
                slowTurns >= CONSECUTIVE_FALLBACK_TURNS ||
                (avgRtf != null && avgRtf >= CRITICAL_RTF_THRESHOLD) -> ThermalZone.CRITICAL

            s.osThermalStatus >= THERMAL_STATUS_MODERATE ||
                batteryHot ||
                slowTurns >= 2 ||
                (avgRtf != null && avgRtf >= SUSTAINED_SLOW_RTF_THRESHOLD) -> ThermalZone.HOT

            s.osThermalStatus >= THERMAL_STATUS_LIGHT ||
                (s.batteryTempC != null && s.batteryTempC >= BATTERY_WARM_C) ||
                lowBatteryHot ||
                s.availableRamMb < WARM_FREE_RAM_MB -> ThermalZone.WARM

            else -> ThermalZone.COOL
        }
    }

    private fun canStepDownSafely(s: ThermalTelemetrySnapshot, fromZone: ThermalZone): Boolean = when (fromZone) {
        ThermalZone.CRITICAL ->
            s.osThermalStatus <= THERMAL_STATUS_MODERATE &&
                (s.batteryTempC == null || s.batteryTempC < (BATTERY_CRITICAL_C - 2.0f)) &&
                s.availableRamMb >= SAFE_RECOVERY_FREE_RAM_MB &&
                !s.lowMemoryFlag
        ThermalZone.HOT ->
            s.osThermalStatus <= THERMAL_STATUS_LIGHT &&
                (s.batteryTempC == null || s.batteryTempC < (BATTERY_HOT_C - 2.0f))
        ThermalZone.WARM ->
            s.osThermalStatus == THERMAL_STATUS_NONE &&
                (s.batteryTempC == null || s.batteryTempC < (BATTERY_WARM_C - 1.5f))
        ThermalZone.COOL -> true
    }

    companion object {
        const val THERMAL_STATUS_NONE = 0
        const val THERMAL_STATUS_LIGHT = 1
        const val THERMAL_STATUS_MODERATE = 2
        const val THERMAL_STATUS_SEVERE = 3
        private const val MAX_RTF_WINDOW = 6
        const val BATTERY_WARM_C = 39.0f
        const val BATTERY_HOT_C = 41.8f
        const val BATTERY_CRITICAL_C = 44.2f
        const val LOW_BATTERY_PCT = 15
        const val CRITICAL_MIN_FREE_RAM_MB = 480L
        const val SAFE_RECOVERY_FREE_RAM_MB = 720L
        const val WARM_FREE_RAM_MB = 950L
        // S24 ANGELIC compact 6-step baseline runs ~1.06–1.44x RTF when cool; only escalate when thermally degraded.
        const val SUSTAINED_SLOW_RTF_THRESHOLD = 1.65f
        const val CRITICAL_RTF_THRESHOLD = 2.25f
        const val RECOVERY_RTF_THRESHOLD = 1.35f
        const val CONSECUTIVE_FALLBACK_TURNS = 3

        const val WARM_COOLDOWN_MS = 20_000L
        const val HOT_COOLDOWN_MS = 45_000L
        const val CRITICAL_COOLDOWN_MS = 90_000L
        const val FALLBACK_MIN_DWELL_MS = 60_000L
    }
}

/**
 * Collects live Android thermal, battery, and RAM headroom metrics cleanly across API 26-36.
 */
object AndroidThermalTelemetryReader {

    fun capture(context: Context, recentMeanRtf: Float? = null, consecutiveSlowTurns: Int = 0): ThermalTelemetrySnapshot {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val osStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            runCatching { powerManager.currentThermalStatus }.getOrDefault(0)
        } else {
            0
        }

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val batteryTempC = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it > 0 && it < 1200 }
            ?.let { it / 10f }

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else null

        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isCharging = plugged != 0

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        if (am != null) {
            runCatching { am.getMemoryInfo(memInfo) }
        }
        val availMb = if (memInfo.availMem > 0L) memInfo.availMem / (1024L * 1024L) else 4096L

        return ThermalTelemetrySnapshot(
            osThermalStatus = osStatus,
            batteryTempC = batteryTempC,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            availableRamMb = availMb,
            lowMemoryFlag = memInfo.lowMemory,
            recentMeanRtf = recentMeanRtf,
            consecutiveSlowTurns = consecutiveSlowTurns
        )
    }
}
