package com.opendroid.ai.core.aora

import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.ThermalTelemetrySnapshot
import com.opendroid.ai.core.voice.ThermalZone
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Deterministic lifecycle state machine for AME-003 PROJECT AORA.
 *
 * Canonical flow:
 * `DISABLED -> ZERO -> VERIFYING -> IGNITION -> LISTENING -> THINKING -> SPEAKING -> ECHO -> ZERO`
 * with explicit [SUSPENDED] and [RECOVERING] resilience states.
 */
enum class AoraState(val label: String) {
    DISABLED("Disabled"),
    ZERO("Standby · ZERO"),
    VERIFYING("Verifying Signal"),
    IGNITION("Ignition"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    SPEAKING("Speaking"),
    ECHO("Echo Warm Window"),
    SUSPENDED("Suspended"),
    RECOVERING("Recovering")
}

/**
 * Supported simultaneous wake phrases under AORA-002 SIGNAL.
 * Standalone short phrases ([AME]) enforce stricter acoustic SNR and duration verification.
 */
enum class AoraWakePhrase(
    val displayName: String,
    val keywordTag: String,
    val requiresStrictVerification: Boolean
) {
    HEY_AMEILA("Hey Ameila", "@Hey_Ameila", requiresStrictVerification = false),
    HEY_AMEILAA("Hey Ameilaa", "@Hey_Ameila", requiresStrictVerification = false),
    AMEILA("Ameila", "@Ameila", requiresStrictVerification = false),
    AMEILAA("Ameilaa", "@Ameila", requiresStrictVerification = false),
    HEY_AME("Hey Ame", "@Hey_Ame", requiresStrictVerification = false),
    HEY_AMY("Hey Amy", "@Hey_Amy", requiresStrictVerification = false),
    AME("Ame", "@Ame", requiresStrictVerification = true),
    AMY("Amy", "@Amy", requiresStrictVerification = true);

    companion object {
        fun fromMatchedTag(rawTag: String): AoraWakePhrase = when (rawTag.trim()) {
            "@Hey_Ameila" -> HEY_AMEILA
            "@Ameila" -> AMEILA
            "@Hey_Ame" -> HEY_AME
            "@Hey_Amy" -> HEY_AMY
            "@Ame" -> AME
            "@Amy" -> AMY
            else -> HEY_AMEILA
        }
    }
}

/**
 * Lightweight statistical voice profile used ONLY as an optional non-security convenience check
 * when enabled to reduce stranger false wakes on standalone "Ame". Never treated as biometric
 * authentication for sensitive actions or lock-screen bypass.
 */
@Serializable
data class OwnerVoiceProfile(
    val meanZeroCrossingRate: Float = 0f,
    val meanRms: Float = 0f,
    val calibratedSampleCount: Int = 0
) {
    val isCalibrated: Boolean
        get() = calibratedSampleCount >= 3 && meanZeroCrossingRate > 0f && meanRms > 0f

    fun matchesSoftly(zcr: Float, rms: Float): Boolean {
        if (!isCalibrated) return true
        val zcrDiff = abs(zcr - meanZeroCrossingRate) / meanZeroCrossingRate.coerceAtLeast(0.02f)
        val rmsOk = rms >= (meanRms * 0.25f)
        return zcrDiff <= 1.35f && rmsOk
    }
}

/**
 * Real-time energy, inference-skip, and privacy telemetry for ZERO sentinel standby.
 */
data class AoraEnergyMetrics(
    val totalFramesCaptured: Long = 0L,
    val kwsFramesExecuted: Long = 0L,
    val kwsFramesSkippedByVad: Long = 0L,
    val vadSilenceSkipPercent: Int = 0,
    val lastFrameRms: Float = 0f,
    val peakAmplitude: Float = 0f,
    val adaptiveNoiseFloorRms: Float = 0.0012f,
    val vadGateThresholdRms: Float = AoraEnergyVadGate.DEFAULT_MIN_SPEECH_RMS,
    val vadActive: Boolean = false,
    val pipelineStage: String = "IDLE",
    val lastDetectedPhrase: String? = null,
    val lastRejectionReason: String? = null,
    val waveformBins: List<Float> = emptyList(),
    val lastFrameLatencyMs: Double = 0.0,
    val peakFrameLatencyMs: Double = 0.0,
    val detectionsCount: Long = 0L,
    val suppressedCooldownCount: Long = 0L,
    val suppressedStrictVerificationCount: Long = 0L,
    val suppressedEchoCount: Long = 0L,
    val sentinelProcessPssMb: Double? = null,
    val standbyUptimeMs: Long = 0L,
    val activeStandbyWakeLocks: Int = 0,
    val standbyCloudRequests: Int = 0,
    val persistedAudioBytes: Long = 0L
)

/**
 * Complete observable state exposed cleanly to PHANTOM UI without storing any audio or transcript.
 */
data class AoraStatusSnapshot(
    val state: AoraState = AoraState.DISABLED,
    val enabled: Boolean = false,
    val tempSuspended: Boolean = false,
    val suspendReason: String? = null,
    val isolatedSentinelEnabled: Boolean = true,
    val isolatedSentinelRunning: Boolean = false,
    val screenOffStandbyEnabled: Boolean = false,
    val isDefaultAssistant: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val deviceLocked: Boolean = false,
    val batteryLevelPct: Int? = null,
    val thermalZone: ThermalZone = ThermalZone.COOL,
    val lastDetectedPhrase: String? = null,
    val lastActivationEpochMs: Long = 0L,
    val lastIgnitionLatencyMs: Long = 0L,
    val echoCooldownRemainingMs: Long = 0L,
    val echoTargetCooldownMs: Long = 0L,
    val metrics: AoraEnergyMetrics = AoraEnergyMetrics()
)

/**
 * Signal-stage verification result for AORA-002.
 */
data class SignalVerificationOutcome(
    val accepted: Boolean,
    val normalizedPhrase: String,
    val requiresStrictCheck: Boolean,
    val rejectionReason: String? = null,
    val rms: Float = 0f,
    val snrRatio: Float = 1f,
    val zcr: Float = 0f
)

/**
 * AORA-001 ZERO acoustic energy + pre-gate circular buffer.
 *
 * Skips heavy Sherpa-ONNX transducer inference during quiet ambient periods (`~0%` KWS CPU load)
 * while preserving the preceding [preGateFrames] (`500 ms` at `100 ms/frame`) in volatile RAM so
 * phrase openings ("Hey...", "Ah...") are replayed losslessly when speech energy crosses threshold.
 */
class AoraEnergyVadGate(
    private val preGateFrames: Int = DEFAULT_PRE_GATE_FRAMES,
    private val hangoverFrames: Int = DEFAULT_HANGOVER_FRAMES,
    private val minSpeechRms: Float = DEFAULT_MIN_SPEECH_RMS,
    private val snrGateRatio: Float = DEFAULT_SNR_GATE_RATIO
) {
    private val preRing = ArrayDeque<FloatArray>(preGateFrames + 1)
    private var floorRms: Float = 0.0012f
    private var activeHangoverRemaining: Int = 0
    private var consecutiveVoicedFrames: Int = 0

    @Synchronized
    fun reset() {
        for (buf in preRing) buf.fill(0f)
        preRing.clear()
        floorRms = 0.0012f
        activeHangoverRemaining = 0
        consecutiveVoicedFrames = 0
    }

    @Synchronized
    fun currentNoiseFloorRms(): Float = floorRms

    @Synchronized
    fun currentGateThresholdRms(): Float = maxOf(minSpeechRms, floorRms * snrGateRatio)

    @Synchronized
    fun consecutiveActiveFrames(): Int = consecutiveVoicedFrames

    @Synchronized
    fun lastMeasuredZcr(samples: FloatArray, count: Int): Float {
        if (count <= 1) return 0f
        var crossings = 0
        var prevSign = samples[0] >= 0f
        for (i in 1 until count) {
            val curSign = samples[i] >= 0f
            if (curSign != prevSign) {
                crossings += 1
                prevSign = curSign
            }
        }
        return crossings.toFloat() / count.toFloat()
    }

    /**
     * Evaluates [samples] (`0 until sampleCount`) and returns chronological frames to feed into KWS:
     * - Empty list when room is quietly sleeping in ZERO standby.
     * - Unwrapped pre-gate history + current frame on speech onset.
     * - Single current frame during active speech / hangover window.
     */
    @Synchronized
    fun processFrame(samples: FloatArray, sampleCount: Int): List<FloatArray> {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count == 0) return emptyList()
        val copy = samples.copyOf(count)
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = copy[i]
            sumSq += v * v
        }
        val rms = sqrt((sumSq / count).coerceAtLeast(1e-12)).toFloat()
        val gateThreshold = maxOf(minSpeechRms, floorRms * snrGateRatio)
        val isActiveNow = rms >= gateThreshold

        if (isActiveNow) {
            val wasSleeping = activeHangoverRemaining == 0
            activeHangoverRemaining = hangoverFrames
            consecutiveVoicedFrames = (consecutiveVoicedFrames + 1).coerceAtMost(100)
            // Update noise floor very conservatively during active speech, capped so prolonged speech
            // never ratchets the ambient floor above quiet utterances.
            floorRms = (floorRms * 0.997f + rms * 0.003f).coerceIn(0.0004f, 0.006f)
            return if (wasSleeping) {
                val batch = ArrayList<FloatArray>(preRing.size + 1)
                batch.addAll(preRing)
                preRing.clear()
                batch.add(copy)
                batch
            } else {
                listOf(copy)
            }
        }

        // Adapt floor downward faster than upward during ambient silence.
        floorRms = if (rms < floorRms) {
            floorRms * 0.90f + rms * 0.10f
        } else {
            floorRms * 0.995f + rms * 0.005f
        }.coerceIn(0.0004f, 0.010f)

        if (activeHangoverRemaining > 0) {
            activeHangoverRemaining -= 1
            if (activeHangoverRemaining == 0) {
                consecutiveVoicedFrames = 0
            }
            return listOf(copy)
        }

        consecutiveVoicedFrames = 0
        while (preRing.size >= preGateFrames) {
            preRing.removeFirst().fill(0f)
        }
        preRing.addLast(copy)
        return emptyList()
    }

    companion object {
        const val DEFAULT_PRE_GATE_FRAMES = 6 // 600 ms @ 100 ms/frame
        const val DEFAULT_HANGOVER_FRAMES = 10 // 1.0 s speech tail window
        const val DEFAULT_MIN_SPEECH_RMS = 0.0020f
        const val DEFAULT_SNR_GATE_RATIO = 1.6f
    }
}

/**
 * AORA-002 Signal verifier applying stricter SNR, RMS, duration, and optional owner voice
 * profile gating for short single-word triggers ("Ame") vs full multi-syllable triggers.
 */
object AoraStrictSignalVerifier {

    fun verify(
        matchedTag: String,
        samples: FloatArray,
        sampleCount: Int,
        noiseFloorRms: Float,
        consecutiveActiveFrames: Int,
        vadGateActive: Boolean,
        speakerProfile: OwnerVoiceProfile? = null,
        enableSpeakerGuard: Boolean = false
    ): SignalVerificationOutcome {
        val phrase = AoraWakePhrase.fromMatchedTag(matchedTag)
        val count = sampleCount.coerceIn(0, samples.size)
        var sumSq = 0.0
        var crossings = 0
        var prevSign = if (count > 0) samples[0] >= 0f else false
        for (i in 0 until count) {
            val v = samples[i]
            sumSq += v * v
            val curSign = v >= 0f
            if (i > 0 && curSign != prevSign) {
                crossings += 1
                prevSign = curSign
            }
        }
        val rms = if (count > 0) sqrt((sumSq / count).coerceAtLeast(1e-12)).toFloat() else 0f
        val snrRatio = rms / noiseFloorRms.coerceAtLeast(0.001f)
        val zcr = if (count > 1) crossings.toFloat() / count.toFloat() else 0f

        if (!vadGateActive || !phrase.requiresStrictVerification) {
            return SignalVerificationOutcome(
                accepted = true,
                normalizedPhrase = phrase.keywordTag,
                requiresStrictCheck = phrase.requiresStrictVerification,
                rms = rms,
                snrRatio = snrRatio,
                zcr = zcr
            )
        }

        // Standalone "Ame" requires clearer speech margin and sustained voicing to block clicks/pops.
        if (rms < STRICT_AME_MIN_RMS && snrRatio < STRICT_AME_MIN_SNR_RATIO) {
            return SignalVerificationOutcome(
                accepted = false,
                normalizedPhrase = phrase.keywordTag,
                requiresStrictCheck = true,
                rejectionReason = "Standalone 'Ame' rejected (low RMS=${"%.4f".format(rms)}, snr=${"%.2f".format(snrRatio)})",
                rms = rms,
                snrRatio = snrRatio,
                zcr = zcr
            )
        }
        if (consecutiveActiveFrames < STRICT_AME_MIN_VOICED_FRAMES) {
            return SignalVerificationOutcome(
                accepted = false,
                normalizedPhrase = phrase.keywordTag,
                requiresStrictCheck = true,
                rejectionReason = "Standalone 'Ame' rejected (transient impulse frames=$consecutiveActiveFrames)",
                rms = rms,
                snrRatio = snrRatio,
                zcr = zcr
            )
        }
        if (enableSpeakerGuard && speakerProfile != null && !speakerProfile.matchesSoftly(zcr, rms)) {
            return SignalVerificationOutcome(
                accepted = false,
                normalizedPhrase = phrase.keywordTag,
                requiresStrictCheck = true,
                rejectionReason = "Standalone 'Ame' outside optional speaker vocal range",
                rms = rms,
                snrRatio = snrRatio,
                zcr = zcr
            )
        }

        return SignalVerificationOutcome(
            accepted = true,
            normalizedPhrase = phrase.keywordTag,
            requiresStrictCheck = true,
            rms = rms,
            snrRatio = snrRatio,
            zcr = zcr
        )
    }

    private const val STRICT_AME_MIN_RMS = 0.0035f
    private const val STRICT_AME_MIN_SNR_RATIO = 1.55f
    private const val STRICT_AME_MIN_VOICED_FRAMES = 1
}

/**
 * AORA-005 Adaptive Presence cooldown controller determining how long warm resources remain
 * resident in [AoraState.ECHO] after a spoken turn before cleanly settling into [AoraState.ZERO].
 */
object AoraAdaptiveEchoPolicy {

    fun computeCooldownMs(
        enabled: Boolean,
        recentTurnsCount: Int,
        availableRamMb: Long,
        batteryPct: Int?,
        batterySaverActive: Boolean,
        thermalZone: ThermalZone,
        inForegroundApp: Boolean
    ): Long {
        if (!enabled) return 0L
        if (batterySaverActive || thermalZone == ThermalZone.CRITICAL || thermalZone == ThermalZone.HOT) {
            return 0L
        }
        if (batteryPct != null && batteryPct <= 15) return 0L
        if (availableRamMb < 1_050L) return 0L

        var windowMs = if (inForegroundApp) 25_000L else 12_000L
        if (recentTurnsCount >= 3) windowMs += 10_000L
        if (availableRamMb < 1_600L || thermalZone == ThermalZone.WARM) {
            windowMs = minOf(windowMs, 10_000L)
        }
        if (batteryPct != null && batteryPct in 16..30) {
            windowMs = minOf(windowMs, 10_000L)
        }
        return windowMs.coerceIn(0L, 45_000L)
    }
}

/**
 * AORA-000 & AORA-004 Hardware & Android capability probe using strictly public, compliant APIs.
 */
data class AoraHardwareCapabilityReport(
    val androidRelease: String,
    val sdkInt: Int,
    val socHardware: String,
    val hardwareSoundTriggerAccessibleToThirdParty: Boolean,
    val soundTriggerLimitationReason: String,
    val isDefaultAssistant: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val micPermissionGranted: Boolean,
    val notificationPermissionGranted: Boolean,
    val isDeviceLocked: Boolean,
    val batteryPct: Int?,
    val charging: Boolean,
    val powerSaveActive: Boolean = false,
    val dndQuietActive: Boolean = false
)

object AoraHardwareCapabilityAudit {

    fun inspect(context: Context): AoraHardwareCapabilityReport {
        val isAssistant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isAssistantRoleHeldApi29(context)
        } else {
            false
        }
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringBatt = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        val km = context.getSystemService(KeyguardManager::class.java)
        val locked = runCatching { km?.isKeyguardLocked == true }.getOrDefault(false)

        val micOk = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPostNotificationsPermissionApi33(context)
        } else {
            true
        }

        val bm = context.getSystemService(BatteryManager::class.java)
        val battPct = runCatching {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        }.getOrNull()
        val charging = runCatching { bm?.isCharging == true }.getOrDefault(false)

        val nm = context.getSystemService(NotificationManager::class.java)
        val dndQuiet = runCatching {
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(false)
        val powerSave = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)

        return AoraHardwareCapabilityReport(
            androidRelease = Build.VERSION.RELEASE ?: "unknown",
            sdkInt = Build.VERSION.SDK_INT,
            socHardware = "${Build.HARDWARE}/${Build.BOARD}",
            hardwareSoundTriggerAccessibleToThirdParty = false,
            soundTriggerLimitationReason =
                "Android SoundTrigger DSP hotword APIs require signature|privileged permissions " +
                    "(MANAGE_SOUND_TRIGGER / CAPTURE_AUDIO_HOTWORD); user-installed apps use compliant " +
                    "microphone ForegroundService + optional RoleManager.ROLE_ASSISTANT VoiceInteractionService.",
            isDefaultAssistant = isAssistant,
            ignoringBatteryOptimizations = ignoringBatt,
            micPermissionGranted = micOk,
            notificationPermissionGranted = notifOk,
            isDeviceLocked = locked,
            batteryPct = battPct,
            charging = charging,
            powerSaveActive = powerSave,
            dndQuietActive = dndQuiet
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun isAssistantRoleHeldApi29(context: Context): Boolean = runCatching {
        val rm = context.getSystemService(RoleManager::class.java)
        rm?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    }.getOrDefault(false)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun hasPostNotificationsPermissionApi33(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED

    fun buildRequestAssistantRoleIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                return rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
            }
        }
        return Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
    }

    fun buildBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    fun isSensitiveActionBlockedWhileLocked(context: Context): Boolean {
        val km = context.getSystemService(KeyguardManager::class.java) ?: return false
        return km.isKeyguardLocked
    }

    fun canDrawOverlays(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun buildOverlayPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:${context.packageName}".toUri()
        )
}

enum class EdgeSide(val label: String) {
    RIGHT("Right"),
    LEFT("Left")
}

/**
 * Authoritative LOVQ EDGE v08 + LUMEN activity & perimeter illumination states ordered strictly by priority.
 */
enum class EdgeActivityLighting(val label: String, val animatesPerimeter: Boolean) {
    IDLE("STANDBY", animatesPerimeter = false),
    READY("READY", animatesPerimeter = false),
    ECHO("ECHO", animatesPerimeter = false),
    WAKE_VERIFIED("WAKE VERIFIED", animatesPerimeter = true),
    LISTENING("LISTENING", animatesPerimeter = true),
    TRANSCRIBING("TRANSCRIBING", animatesPerimeter = true),
    THINKING("THINKING", animatesPerimeter = true),
    SPEAKING("SPEAKING", animatesPerimeter = true),
    WORKING("WORKING", animatesPerimeter = true),
    LEARNING("LEARNING", animatesPerimeter = true),
    APPROVAL_REQUIRED("APPROVAL", animatesPerimeter = true),
    COMPLETE("COMPLETED", animatesPerimeter = true),
    ERROR("ERROR", animatesPerimeter = true),
    INTERRUPTED("INTERRUPTED", animatesPerimeter = true)
}

/**
 * Persistent validated settings shared identically between native system EDGE v08, LUMEN renderer,
 * and Settings -> Edge Studio.
 */
@Serializable
data class AoraEdgeConfig(
    val enabled: Boolean = true,
    val side: EdgeSide = EdgeSide.RIGHT,
    val handleSizeDp: Int = 44,
    val visibilityPct: Int = 45,
    val lightingPct: Int = 70,
    val liveMascot: Boolean = true,
    val reducedMotion: Boolean = false,
    val edgeLightingEnabled: Boolean = true,
    val strokeThicknessDp: Float = 1.15f,
    val glowSoftnessPct: Int = 65,
    val wakeFlashIntensityPct: Int = 92,
    val audioSensitivity: Float = 1.25f,
    val edgeWakeFlashEnabled: Boolean = true,
    val edgeVoiceLightingEnabled: Boolean = true,
    val edgeThinkingLightingEnabled: Boolean = true,
    val edgeBackgroundWorkingLightingEnabled: Boolean = true,
    val edgeLearningLightingEnabled: Boolean = true,
    val edgeApprovalLightingEnabled: Boolean = true,
    val edgeCompletionLightingEnabled: Boolean = true,
    val verticalBiasPct: Int = 35,
    val handleHorizontalInsetDp: Int = 0,
    val panelHorizontalOffsetDp: Int = 12,
    val panelVerticalOffsetDp: Int = 0
) {
    fun normalized(): AoraEdgeConfig = copy(
        handleSizeDp = handleSizeDp.coerceIn(24, 100),
        visibilityPct = visibilityPct.coerceIn(10, 100),
        lightingPct = lightingPct.coerceIn(10, 100),
        strokeThicknessDp = strokeThicknessDp.coerceIn(0.6f, 2.4f),
        glowSoftnessPct = glowSoftnessPct.coerceIn(10, 100),
        wakeFlashIntensityPct = wakeFlashIntensityPct.coerceIn(20, 100),
        audioSensitivity = audioSensitivity.coerceIn(0.5f, 2.5f),
        verticalBiasPct = verticalBiasPct.coerceIn(10, 85),
        handleHorizontalInsetDp = handleHorizontalInsetDp.coerceIn(0, 24),
        panelHorizontalOffsetDp = panelHorizontalOffsetDp.coerceIn(0, 140),
        panelVerticalOffsetDp = panelVerticalOffsetDp.coerceIn(-160, 160)
    )

    fun withResetPosition(): AoraEdgeConfig = copy(
        side = EdgeSide.RIGHT,
        verticalBiasPct = 35,
        handleHorizontalInsetDp = 0,
        panelHorizontalOffsetDp = 12,
        panelVerticalOffsetDp = 0
    )

    fun isLightingAllowedFor(activity: EdgeActivityLighting): Boolean {
        if (!enabled || !edgeLightingEnabled) return false
        return when (activity) {
            EdgeActivityLighting.IDLE,
            EdgeActivityLighting.READY,
            EdgeActivityLighting.ECHO -> false
            EdgeActivityLighting.WAKE_VERIFIED -> edgeWakeFlashEnabled
            EdgeActivityLighting.LISTENING,
            EdgeActivityLighting.TRANSCRIBING,
            EdgeActivityLighting.SPEAKING -> edgeVoiceLightingEnabled
            EdgeActivityLighting.THINKING -> edgeThinkingLightingEnabled
            EdgeActivityLighting.WORKING -> edgeBackgroundWorkingLightingEnabled
            EdgeActivityLighting.LEARNING -> edgeLearningLightingEnabled
            EdgeActivityLighting.APPROVAL_REQUIRED -> edgeApprovalLightingEnabled
            EdgeActivityLighting.COMPLETE,
            EdgeActivityLighting.ERROR,
            EdgeActivityLighting.INTERRUPTED -> edgeCompletionLightingEnabled
        }
    }
}

data class AoraTaskSnapshot(
    val id: String,
    val label: String,
    val progress: Float? = null,
    val startedAtMs: Long = 0L
)

/**
 * Unified single-source experience snapshot extending existing AORA state without creating
 * a competing voice coordinator. Voice activity, panel visibility, and tasks evolve independently.
 */
data class PendingEdgeApproval(
    val planId: String,
    val conversationSessionId: String,
    val interactionSessionId: Long,
    val actionName: String,
    val actionTitle: String,
    val targetLabel: String,
    val targetPackage: String? = null,
    val consequences: String,
    val allowRemember: Boolean = true,
    val isOrdinaryAppLaunch: Boolean = false,
    val disambiguationOptions: List<Pair<String, String>> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis()
)

data class AoraExperienceState(
    val voice: AudioSessionSnapshot = AudioSessionSnapshot(),
    val aora: AoraStatusSnapshot = AoraStatusSnapshot(),
    val panelOpen: Boolean = false,
    val panelExpanded: Boolean = true,
    val pushToTalkActive: Boolean = false,
    val pendingTransientOutcome: EdgeActivityLighting? = null,
    val activity: EdgeActivityLighting = EdgeActivityLighting.IDLE,
    val tasks: List<AoraTaskSnapshot> = emptyList(),
    val emotionName: String = "Neutral",
    val speechEmotion: String = "warm",
    val audioAmplitude: Float = 0f,
    val vadSpeechActive: Boolean = false,
    val overlayPermitted: Boolean = false,
    val dndQuietActive: Boolean = false,
    val powerSaveActive: Boolean = false,
    val edgeConfig: AoraEdgeConfig = AoraEdgeConfig(),
    val sessionId: Long = 0L,
    val wakeFlashNonce: Long = 0L,
    val wakeFlashSessionId: Long = 0L,
    val transitionNonce: Long = 0L,
    val activeLearningLabel: String = "",
    val activeLearningDetail: String = "",
    val pendingClarificationCount: Int = 0,
    val activeMentorSessions: Int = 0,
    val userPartialTranscript: String = "",
    val finalCommandText: String = "",
    val rawTranscript: String = "",
    val understandingStage: String = "",
    val actionStatusText: String = "",
    val streamingResponseText: String = "",
    val spokenCharEndIndex: Int = 0,
    val playbackInterrupted: Boolean = false,
    val pendingApproval: PendingEdgeApproval? = null
)

object AoraExperienceReducer {

    /**
     * Resolves perimeter illumination strictly by LOVQ × LUMEN priority:
     * Emergency stop / permission loss > interruption decay > approval needed > wake flash >
     * listening > speaking > transcribing > thinking > learning > background jobs (suppressed
     * under DND / Power Saver) > complete/error transient > ECHO/open ready > standby invisible.
     */
    fun reduceActivity(
        voice: AudioSessionSnapshot,
        aora: AoraStatusSnapshot,
        tasks: List<AoraTaskSnapshot>,
        panelOpen: Boolean,
        pendingTransient: EdgeActivityLighting?,
        config: AoraEdgeConfig,
        dndQuietActive: Boolean = false,
        powerSaveActive: Boolean = false,
        hasPendingApproval: Boolean = false,
        activeMentorSessions: Int = 0,
        agentThinking: Boolean = false
    ): EdgeActivityLighting {
        if (voice.emergencyStopped || !voice.hasMicPermission) {
            return when {
                pendingTransient == EdgeActivityLighting.INTERRUPTED ||
                    pendingTransient == EdgeActivityLighting.ERROR -> pendingTransient
                panelOpen -> EdgeActivityLighting.READY
                else -> EdgeActivityLighting.IDLE
            }
        }
        val quietBackground = dndQuietActive ||
            powerSaveActive ||
            (aora.tempSuspended && aora.suspendReason == "battery_saver_active")

        if (pendingTransient == EdgeActivityLighting.INTERRUPTED ||
            voice.state == AudioSessionState.INTERRUPTED
        ) {
            return EdgeActivityLighting.INTERRUPTED
        }
        if (hasPendingApproval) {
            return EdgeActivityLighting.APPROVAL_REQUIRED
        }
        if (pendingTransient == EdgeActivityLighting.WAKE_VERIFIED ||
            voice.state == AudioSessionState.WAKE_DETECTED
        ) {
            return EdgeActivityLighting.WAKE_VERIFIED
        }

        return when (voice.state) {
            AudioSessionState.LISTENING -> EdgeActivityLighting.LISTENING
            AudioSessionState.SPEAKING -> EdgeActivityLighting.SPEAKING
            AudioSessionState.TRANSCRIBING -> EdgeActivityLighting.TRANSCRIBING
            AudioSessionState.THINKING -> when {
                agentThinking -> EdgeActivityLighting.THINKING
                else -> EdgeActivityLighting.TRANSCRIBING
            }
            AudioSessionState.ERROR -> EdgeActivityLighting.ERROR
            else -> when {
                agentThinking -> EdgeActivityLighting.THINKING
                aora.state == AoraState.LISTENING -> EdgeActivityLighting.LISTENING
                aora.state == AoraState.SPEAKING -> EdgeActivityLighting.SPEAKING
                aora.state == AoraState.THINKING -> EdgeActivityLighting.THINKING
                pendingTransient == EdgeActivityLighting.COMPLETE ||
                    pendingTransient == EdgeActivityLighting.ERROR -> pendingTransient
                (activeMentorSessions > 0 || tasks.any { it.id == "evo_teaching" }) &&
                    config.edgeLearningLightingEnabled && !quietBackground ->
                    EdgeActivityLighting.LEARNING
                tasks.isNotEmpty() && config.edgeBackgroundWorkingLightingEnabled && !quietBackground ->
                    EdgeActivityLighting.WORKING
                panelOpen -> EdgeActivityLighting.READY
                aora.state == AoraState.ECHO -> EdgeActivityLighting.ECHO
                else -> EdgeActivityLighting.IDLE
            }
        }
    }
}
