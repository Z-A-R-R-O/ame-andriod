package com.opendroid.ai.core.aora

import android.app.ActivityManager
import android.content.Context
import android.content.Intent

/**
 * Process-boundary contract between the isolated `:aora` ZERO sentinel process and the main AME
 * intelligence process (`OpenDroidService` / UI).
 *
 * Uses strictly explicit package-scoped Intents and Android `ActivityManager` process accounting
 * so there is zero cross-process SharedPreferences contention, zero SQLite lock contention, and
 * zero disk writes of microphone frames or wake audio.
 */
object AoraProcessBridge {

    const val SENTINEL_PROCESS_SUFFIX = ":aora"

    const val ACTION_TELEMETRY_UPDATE = "com.zarro.ame.action.AORA_TELEMETRY_UPDATE"
    const val ACTION_SENTINEL_WAKE = "com.zarro.ame.action.AORA_SENTINEL_WAKE"
    const val ACTION_SENTINEL_SUSPEND_REQUEST = "com.zarro.ame.action.AORA_SENTINEL_SUSPEND_REQUEST"
    const val ACTION_SENTINEL_MIC_OFF_REQUEST = "com.zarro.ame.action.AORA_SENTINEL_MIC_OFF_REQUEST"

    const val EXTRA_RUNNING = "extra_aora_running"
    const val EXTRA_TOTAL_FRAMES = "extra_aora_total_frames"
    const val EXTRA_KWS_FRAMES = "extra_aora_kws_frames"
    const val EXTRA_SKIPPED_FRAMES = "extra_aora_skipped_frames"
    const val EXTRA_SKIP_PERCENT = "extra_aora_skip_pct"
    const val EXTRA_NOISE_FLOOR = "extra_aora_noise_floor"
    const val EXTRA_LAST_RMS = "extra_aora_last_rms"
    const val EXTRA_LAST_LATENCY_MS = "extra_aora_last_latency_ms"
    const val EXTRA_PEAK_LATENCY_MS = "extra_aora_peak_latency_ms"
    const val EXTRA_DETECTIONS = "extra_aora_detections"
    const val EXTRA_SUPPRESSED_STRICT = "extra_aora_suppressed_strict"
    const val EXTRA_UPTIME_MS = "extra_aora_uptime_ms"
    const val EXTRA_PHRASE = "extra_aora_phrase"
    const val EXTRA_WAKE_TAIL_FLOATS = "extra_aora_wake_tail"
    const val EXTRA_WAKE_DETECT_NS = "extra_aora_wake_detect_ns"
    const val EXTRA_RELEASE_MIC_MS = "extra_aora_release_mic_ms"
    const val EXTRA_IPC_SEND_NS = "extra_aora_ipc_send_ns"
    const val EXTRA_PEAK_AMPLITUDE = "extra_aora_peak_amp"
    const val EXTRA_VAD_GATE_THRESHOLD = "extra_aora_vad_gate_thresh"
    const val EXTRA_VAD_ACTIVE = "extra_aora_vad_active"
    const val EXTRA_PIPELINE_STAGE = "extra_aora_pipeline_stage"
    const val EXTRA_LAST_PHRASE = "extra_aora_last_phrase"
    const val EXTRA_LAST_REJECTION = "extra_aora_last_rejection"
    const val EXTRA_WAVEFORM_BINS = "extra_aora_waveform_bins"

    fun buildTelemetryIntent(
        context: Context,
        running: Boolean,
        metrics: AoraEnergyMetrics
    ): Intent = Intent(ACTION_TELEMETRY_UPDATE).apply {
        setPackage(context.packageName)
        putExtra(EXTRA_RUNNING, running)
        putExtra(EXTRA_TOTAL_FRAMES, metrics.totalFramesCaptured)
        putExtra(EXTRA_KWS_FRAMES, metrics.kwsFramesExecuted)
        putExtra(EXTRA_SKIPPED_FRAMES, metrics.kwsFramesSkippedByVad)
        putExtra(EXTRA_SKIP_PERCENT, metrics.vadSilenceSkipPercent)
        putExtra(EXTRA_NOISE_FLOOR, metrics.adaptiveNoiseFloorRms)
        putExtra(EXTRA_LAST_RMS, metrics.lastFrameRms)
        putExtra(EXTRA_PEAK_AMPLITUDE, metrics.peakAmplitude)
        putExtra(EXTRA_VAD_GATE_THRESHOLD, metrics.vadGateThresholdRms)
        putExtra(EXTRA_VAD_ACTIVE, metrics.vadActive)
        putExtra(EXTRA_PIPELINE_STAGE, metrics.pipelineStage)
        metrics.lastDetectedPhrase?.let { putExtra(EXTRA_LAST_PHRASE, it) }
        metrics.lastRejectionReason?.let { putExtra(EXTRA_LAST_REJECTION, it) }
        if (metrics.waveformBins.isNotEmpty()) {
            putExtra(EXTRA_WAVEFORM_BINS, metrics.waveformBins.toFloatArray())
        }
        putExtra(EXTRA_LAST_LATENCY_MS, metrics.lastFrameLatencyMs)
        putExtra(EXTRA_PEAK_LATENCY_MS, metrics.peakFrameLatencyMs)
        putExtra(EXTRA_DETECTIONS, metrics.detectionsCount)
        putExtra(EXTRA_SUPPRESSED_STRICT, metrics.suppressedStrictVerificationCount)
        putExtra(EXTRA_UPTIME_MS, metrics.standbyUptimeMs)
    }

    fun parseTelemetry(intent: Intent): Pair<Boolean, AoraEnergyMetrics> {
        val running = intent.getBooleanExtra(EXTRA_RUNNING, false)
        val metrics = AoraEnergyMetrics(
            totalFramesCaptured = intent.getLongExtra(EXTRA_TOTAL_FRAMES, 0L),
            kwsFramesExecuted = intent.getLongExtra(EXTRA_KWS_FRAMES, 0L),
            kwsFramesSkippedByVad = intent.getLongExtra(EXTRA_SKIPPED_FRAMES, 0L),
            vadSilenceSkipPercent = intent.getIntExtra(EXTRA_SKIP_PERCENT, 0),
            lastFrameRms = intent.getFloatExtra(EXTRA_LAST_RMS, 0f),
            peakAmplitude = intent.getFloatExtra(EXTRA_PEAK_AMPLITUDE, 0f),
            adaptiveNoiseFloorRms = intent.getFloatExtra(EXTRA_NOISE_FLOOR, 0.0012f),
            vadGateThresholdRms = intent.getFloatExtra(EXTRA_VAD_GATE_THRESHOLD, AoraEnergyVadGate.DEFAULT_MIN_SPEECH_RMS),
            vadActive = intent.getBooleanExtra(EXTRA_VAD_ACTIVE, false),
            pipelineStage = intent.getStringExtra(EXTRA_PIPELINE_STAGE) ?: if (running) "SENTINEL_STANDBY" else "IDLE",
            lastDetectedPhrase = intent.getStringExtra(EXTRA_LAST_PHRASE),
            lastRejectionReason = intent.getStringExtra(EXTRA_LAST_REJECTION),
            waveformBins = intent.getFloatArrayExtra(EXTRA_WAVEFORM_BINS)?.toList() ?: emptyList(),
            lastFrameLatencyMs = intent.getDoubleExtra(EXTRA_LAST_LATENCY_MS, 0.0),
            peakFrameLatencyMs = intent.getDoubleExtra(EXTRA_PEAK_LATENCY_MS, 0.0),
            detectionsCount = intent.getLongExtra(EXTRA_DETECTIONS, 0L),
            suppressedStrictVerificationCount = intent.getLongExtra(EXTRA_SUPPRESSED_STRICT, 0L),
            standbyUptimeMs = intent.getLongExtra(EXTRA_UPTIME_MS, 0L),
            activeStandbyWakeLocks = 0,
            standbyCloudRequests = 0,
            persistedAudioBytes = 0L
        )
        return running to metrics
    }

    /**
     * Queries live PSS (in MB) of the `:aora` sentinel OS process using public Android APIs.
     * Returns null when the isolated sentinel process is not currently active.
     */
    fun querySentinelProcessPssMb(context: Context): Double? {
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val targetProc = context.packageName + SENTINEL_PROCESS_SUFFIX
        val pid = runCatching {
            am.runningAppProcesses
                ?.firstOrNull { it.processName == targetProc }
                ?.pid
        }.getOrNull() ?: return null

        val memInfo = runCatching {
            am.getProcessMemoryInfo(intArrayOf(pid))?.firstOrNull()
        }.getOrNull() ?: return null

        val totalPssKb = memInfo.totalPss
        if (totalPssKb <= 0) return null
        return totalPssKb / 1024.0
    }
}
