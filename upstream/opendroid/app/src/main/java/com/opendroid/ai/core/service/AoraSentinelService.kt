package com.opendroid.ai.core.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.opendroid.ai.MainActivity
import com.opendroid.ai.R
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import com.opendroid.ai.core.aora.AoraProcessBridge
import com.opendroid.ai.core.aora.MicStartDecision
import com.opendroid.ai.core.aora.SentinelMicStartPolicy
import com.opendroid.ai.core.voice.AndroidWakeAudioSource
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.SherpaOnnxWakeEngine
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * AORA-001 ZERO Isolated Sentinel Process Service (`android:process=":aora"`).
 *
 * Strictly lightweight: no Hilt, no Room DB, no DataStore, no Compose UI, no LLM, no TTS, no ASR,
 * and zero network calls. Runs ONLY volatile microphone energy gating (`AoraEnergyVadGate`),
 * lightweight 3M Sherpa-ONNX keyword spotting, and strict acoustic verification (`AORA-002`).
 *
 * When a wake phrase fires, it parks/releases standby capture cleanly and hands over to
 * [OpenDroidService] in the main intelligence process for parallel IGNITION -> LISTENING.
 */
class AoraSentinelService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var detector: LocalWakeWordDetector? = null
    private var metricsCollectorJob: Job? = null
    private var recoveryJob: Job? = null
    private var recoveryAttempt = 0
    private var lastTelemetryPushMs: Long = 0L
    private var currentConfig: WakeEngineConfig = WakeEngineConfig()
    private var appliedConfig: WakeEngineConfig? = null
    private var currentSpeakerGuard: Boolean = false
    private var appliedSpeakerGuard: Boolean = false
    @Volatile
    private var liveDiagEnabled: Boolean = false
    private var foregroundStarted = false
    private var standbyActive = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SENTINEL -> {
                recoveryJob?.cancel()
                stopSentinelStandby()
                AlwaysAliveHealthStore.recordEvent(this, "SENTINEL_STOPPED_BY_OWNER", clearMicError = true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SUSPEND_NOTIFICATION -> {
                recoveryJob?.cancel()
                stopSentinelStandby()
                AlwaysAliveHealthStore.recordEvent(this, "SENTINEL_PAUSED_BY_NOTIFICATION")
                sendBroadcast(
                    Intent(AoraProcessBridge.ACTION_SENTINEL_SUSPEND_REQUEST).setPackage(packageName)
                )
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MIC_OFF_NOTIFICATION -> {
                recoveryJob?.cancel()
                stopSentinelStandby()
                AlwaysAliveHealthStore.setMicOff(this, true, reason = "MIC_OFF_NOTIFICATION")
                AlwaysAliveHealthStore.recordEvent(this, "MIC_OFF_BY_NOTIFICATION")
                sendBroadcast(
                    Intent(AoraProcessBridge.ACTION_SENTINEL_MIC_OFF_REQUEST).setPackage(packageName)
                )
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_SENTINEL -> {
                recoveryJob?.cancel()
                stopSentinelStandby()
                return START_NOT_STICKY
            }
            ACTION_SET_LIVE_DIAG -> {
                liveDiagEnabled = intent.getBooleanExtra(EXTRA_LIVE_DIAG, false)
                pushTelemetry(running = standbyActive)
                return if (standbyActive) START_STICKY else START_NOT_STICKY
            }
            else -> {
                val micSafety = AlwaysAliveHealthStore.readMicSafetyState(this)
                val persisted = AlwaysAliveHealthStore.read(this)
                val micGranted = runCatching {
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                val decision = SentinelMicStartPolicy.evaluate(
                    micSafety = micSafety,
                    permissionGranted = micGranted,
                    alwaysAliveEnabled = if (intent == null) persisted.alwaysAliveEnabled else true
                )
                when (decision) {
                    MicStartDecision.DENY_AMBIGUOUS_STATE -> {
                        recoveryJob?.cancel()
                        stopSentinelStandby()
                        AlwaysAliveHealthStore.recordEvent(
                            this,
                            "MIC_STATE_AMBIGUOUS_BLOCKED",
                            micError = micSafety.reason ?: "Ambiguous mic-off state"
                        )
                        pushTelemetry(running = false)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    MicStartDecision.DENY_MIC_OFF -> {
                        recoveryJob?.cancel()
                        stopSentinelStandby()
                        AlwaysAliveHealthStore.recordEvent(
                            this,
                            "MIC_OFF_BLOCKED_START",
                            micError = "Microphone is turned off"
                        )
                        pushTelemetry(running = false)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    MicStartDecision.DENY_PERMISSION_MISSING -> {
                        recoveryJob?.cancel()
                        stopSentinelStandby()
                        AlwaysAliveHealthStore.recordEvent(this, "MIC_PERMISSION_MISSING", micError = "RECORD_AUDIO denied")
                        pushTelemetry(running = false)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    MicStartDecision.DENY_DISABLED -> {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    MicStartDecision.ALLOW -> Unit
                }

                if (!ensureForeground()) {
                    AlwaysAliveHealthStore.recordEvent(this, "FGS_MIC_START_BLOCKED", micError = "Unable to enter microphone foreground")
                    pushTelemetry(running = false)
                    stopSelf()
                    return START_NOT_STICKY
                }

                val phraseModeName = intent?.getStringExtra(EXTRA_PHRASE_MODE) ?: persisted.phraseModeName
                val pronName = intent?.getStringExtra(EXTRA_PRONUNCIATION) ?: persisted.pronunciationName
                val sensName = intent?.getStringExtra(EXTRA_SENSITIVITY) ?: persisted.sensitivityName
                val customPhonemes = intent?.getStringExtra(EXTRA_CUSTOM_PHONEMES).orEmpty()
                val cooldownMs = intent?.getLongExtra(EXTRA_COOLDOWN_MS, WakeEngineConfig.DEFAULT_COOLDOWN_MS)
                    ?: WakeEngineConfig.DEFAULT_COOLDOWN_MS

                val nextConfig = WakeEngineConfig(
                    phraseMode = runCatching { WakePhraseMode.valueOf(phraseModeName) }.getOrNull()
                        ?: currentConfig.phraseMode,
                    pronunciation = runCatching { WakePronunciation.valueOf(pronName) }.getOrNull()
                        ?: currentConfig.pronunciation,
                    customPhonemes = customPhonemes,
                    sensitivity = runCatching { WakeSensitivity.valueOf(sensName) }.getOrNull()
                        ?: currentConfig.sensitivity,
                    cooldownMs = cooldownMs,
                    numThreads = 1
                )
                val speakerGuard = intent?.getBooleanExtra(EXTRA_SPEAKER_GUARD, false) ?: false
                currentConfig = nextConfig
                currentSpeakerGuard = speakerGuard
                if (intent == null) {
                    AlwaysAliveHealthStore.recordEvent(this, "STICKY_PROCESS_RESTART", incrementRecovery = true)
                }
                startOrUpdateStandby(nextConfig, speakerGuard)
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        val micSafety = AlwaysAliveHealthStore.readMicSafetyState(this)
        val persisted = AlwaysAliveHealthStore.read(this)
        if (!micSafety.micOff && !micSafety.ambiguous && persisted.alwaysAliveEnabled) {
            AlwaysAliveHealthStore.recordEvent(this, "TASK_REMOVED_SENTINEL_PERSISTED", incrementRecovery = true)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        recoveryJob?.cancel()
        stopSentinelStandby()
        AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = false)
        detector?.destroy()
        detector = null
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        return try {
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
            foregroundStarted = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to enter microphone foreground in :aora sentinel: ${t.message}")
            foregroundStarted = false
            false
        }
    }

    private fun startOrUpdateStandby(config: WakeEngineConfig, speakerGuard: Boolean) {
        val wakeDetector = detector ?: LocalWakeWordDetector(
            context = applicationContext,
            kwsEngine = SherpaOnnxWakeEngine(applicationContext),
            audioSource = AndroidWakeAudioSource(applicationContext),
            initialConfig = config,
            vadGateEnabled = true,
            signalVerificationEnabled = true
        ).also { created ->
            detector = created
            observeMetrics(created)
        }

        val configChanged = standbyActive && (appliedConfig != config || appliedSpeakerGuard != speakerGuard)
        if (configChanged) {
            Log.i("AoraLiveDiag", "STAGE=CONFIG_RELOAD old=${appliedConfig?.phraseMode}/${appliedConfig?.sensitivity} new=${config.phraseMode}/${config.sensitivity}")
            standbyActive = false
            wakeDetector.stopListening()
        }

        wakeDetector.updateConfig(config)
        wakeDetector.updateSpeakerGuard(speakerGuard, profile = null)
        appliedConfig = config
        appliedSpeakerGuard = speakerGuard
        if (!standbyActive) {
            recoveryJob?.cancel()
            standbyActive = true
            AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = true)
            AlwaysAliveHealthStore.recordEvent(this, "SENTINEL_STANDBY_READY", clearMicError = true)
            wakeDetector.startListening(
                onWakeDetected = {
                    recoveryAttempt = 0
                    handleWakeFromSentinel(wakeDetector)
                },
                onFailure = { reason ->
                    Log.w("AoraLiveDiag", "STAGE=SENTINEL_MIC_FAILURE reason=$reason")
                    standbyActive = false
                    AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = false)
                    AlwaysAliveHealthStore.recordEvent(
                        this,
                        event = "MIC_FAILURE: $reason",
                        micError = reason
                    )
                    pushTelemetry(running = false)
                    if (SentinelMicStartPolicy.shouldBlockForeverReason(reason)) {
                        recoveryJob?.cancel()
                        stopSelf()
                    } else if (recoveryAttempt < 5) {
                        scheduleMicRecovery()
                    }
                }
            )
            pushTelemetry(running = true)
        }
    }

    private fun scheduleMicRecovery() {
        recoveryJob?.cancel()
        val delays = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
        val waitMs = delays[recoveryAttempt.coerceIn(0, delays.lastIndex)]
        recoveryAttempt += 1
        recoveryJob = scope.launch {
            delay(waitMs)
            val micSafety = AlwaysAliveHealthStore.readMicSafetyState(this@AoraSentinelService)
            val micOk = runCatching {
                ContextCompat.checkSelfPermission(
                    this@AoraSentinelService,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            val persisted = AlwaysAliveHealthStore.read(this@AoraSentinelService)
            val decision = SentinelMicStartPolicy.evaluate(
                micSafety = micSafety,
                permissionGranted = micOk,
                alwaysAliveEnabled = persisted.alwaysAliveEnabled
            )
            if (decision == MicStartDecision.ALLOW && !standbyActive) {
                AlwaysAliveHealthStore.recordEvent(
                    this@AoraSentinelService,
                    event = "MIC_RECOVERY_ATTEMPT #$recoveryAttempt (${waitMs}ms)",
                    incrementRecovery = true,
                    clearMicError = true
                )
                startOrUpdateStandby(currentConfig, currentSpeakerGuard)
            } else if (decision != MicStartDecision.ALLOW) {
                pushTelemetry(running = false)
                stopSelf()
            }
        }
    }

    private fun stopSentinelStandby() {
        standbyActive = false
        AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = false)
        detector?.stopListening()
        pushTelemetry(running = false)
    }

    private fun handleWakeFromSentinel(wakeDetector: LocalWakeWordDetector) {
        val tWakeNs = android.os.SystemClock.elapsedRealtimeNanos()
        standbyActive = false
        val micSafety = AlwaysAliveHealthStore.readMicSafetyState(this)
        val micOk = runCatching {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (micSafety.micOff || micSafety.ambiguous || !micOk) {
            wakeDetector.stopListening()
            wakeDetector.releaseCaptureHardwareSync()
            AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = false)
            AlwaysAliveHealthStore.recordEvent(
                this,
                event = "WAKE_HANDOFF_BLOCKED_SAFETY",
                micError = if (!micOk) "RECORD_AUDIO denied" else (micSafety.reason ?: "Microphone is turned off")
            )
            pushTelemetry(running = false)
            stopSelf()
            return
        }
        val diag = wakeDetector.diagnostics.value
        val matchedPhrase = diag.lastDetectedPhrase ?: "@Hey_Ameila"
        AlwaysAliveHealthStore.recordActivation(
            context = this,
            phrase = matchedPhrase,
            rms = diag.lastWakeRms,
            snrRatio = diag.lastWakeSnrRatio
        )
        AlwaysAliveHealthStore.markHeartbeat(this, standbyActive = false)
        val tail = wakeDetector.consumeLastWakeAudioTail()
        val tReleaseStartNs = android.os.SystemClock.elapsedRealtimeNanos()
        wakeDetector.stopListening()
        // Synchronously release :aora's AudioRecord handle before triggering main-process ASR
        // so Samsung Exynos AudioFlinger doesn't block or fail the main capture handover.
        wakeDetector.releaseCaptureHardwareSync()
        val releaseMicMs = ((android.os.SystemClock.elapsedRealtimeNanos() - tReleaseStartNs) / 1_000_000L).coerceAtLeast(0L)
        pushTelemetry(running = false)

        // Acquire brief partial WakeLock so Exynos SoC finishes IPC + OpenDroidService wakeup reliably when screen is off
        val pm = getSystemService(PowerManager::class.java)
        val handoffWakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ame:sentinel_handoff")?.apply {
                setReferenceCounted(false)
                acquire(3_000L)
            }
        }.getOrNull()

        val tIpcSendNs = android.os.SystemClock.elapsedRealtimeNanos()
        val triggerIntent = Intent(this, OpenDroidService::class.java).apply {
            action = AoraProcessBridge.ACTION_SENTINEL_WAKE
            putExtra(AoraProcessBridge.EXTRA_PHRASE, matchedPhrase)
            putExtra(AoraProcessBridge.EXTRA_WAKE_DETECT_NS, tWakeNs)
            putExtra(AoraProcessBridge.EXTRA_RELEASE_MIC_MS, releaseMicMs)
            putExtra(AoraProcessBridge.EXTRA_IPC_SEND_NS, tIpcSendNs)
            if (tail != null && tail.isNotEmpty()) {
                putExtra(AoraProcessBridge.EXTRA_WAKE_TAIL_FLOATS, tail)
            }
        }
        Log.i(
            "AoraLiveDiag",
            "STAGE=IPC_SENDING phrase=$matchedPhrase tailSamples=${tail?.size ?: 0} " +
                "rms=${"%.4f".format(diag.lastWakeRms)} kwsFrameMs=${"%.2f".format(diag.lastFrameInferenceMs)} releaseMicMs=$releaseMicMs"
        )
        try {
            ContextCompat.startForegroundService(this, triggerIntent)
        } catch (t: Throwable) {
            Log.e("AoraLiveDiag", "STAGE=IPC_SEND_FAILED err=${t.message}", t)
            AlwaysAliveHealthStore.recordEvent(this, "WAKE_HANDOFF_FAILED: ${t.message}", micError = t.message)
        } finally {
            runCatching {
                if (handoffWakeLock?.isHeld == true) handoffWakeLock.release()
            }
        }
    }

    private fun observeMetrics(wakeDetector: LocalWakeWordDetector) {
        metricsCollectorJob?.cancel()
        metricsCollectorJob = scope.launch {
            wakeDetector.aoraMetrics.collectLatest { metrics ->
                val now = System.currentTimeMillis()
                val cadenceMs = if (liveDiagEnabled) 180L else 4_000L
                if (now - lastTelemetryPushMs >= cadenceMs || metrics.detectionsCount > 0L || metrics.lastRejectionReason != null) {
                    lastTelemetryPushMs = now
                    sendBroadcast(AoraProcessBridge.buildTelemetryIntent(applicationContext, standbyActive, metrics))
                }
            }
        }
    }

    private fun pushTelemetry(running: Boolean) {
        val metrics = detector?.currentAoraMetrics() ?: com.opendroid.ai.core.aora.AoraEnergyMetrics()
        lastTelemetryPushMs = System.currentTimeMillis()
        runCatching {
            sendBroadcast(AoraProcessBridge.buildTelemetryIntent(applicationContext, running, metrics))
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Ameila ZERO Standby",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Ultra-low-power offline wake detection ready for Ameila"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val suspendIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AoraSentinelService::class.java).setAction(ACTION_SUSPEND_NOTIFICATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val micOffIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AoraSentinelService::class.java).setAction(ACTION_MIC_OFF_NOTIFICATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ameila · Active Listening Ready")
            .setContentText("Offline VAD-gated wake standby (zero standby recording)")
            .setSmallIcon(R.drawable.ic_notification_ame)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .addAction(0, "Pause", suspendIntent)
            .addAction(0, "Mic Off", micOffIntent)
            .build()
    }

    companion object {
        private const val TAG = "AoraSentinelService"
        private const val CHANNEL_ID = "aora_sentinel_channel"
        private const val NOTIFICATION_ID = 3001

        const val ACTION_CONFIGURE_SENTINEL = "com.zarro.ame.action.AORA_CONFIGURE_SENTINEL"
        const val ACTION_PAUSE_SENTINEL = "com.zarro.ame.action.AORA_PAUSE_SENTINEL"
        const val ACTION_STOP_SENTINEL = "com.zarro.ame.action.AORA_STOP_SENTINEL"
        const val ACTION_SET_LIVE_DIAG = "com.zarro.ame.action.AORA_SET_LIVE_DIAG"
        const val ACTION_SUSPEND_NOTIFICATION = "com.zarro.ame.action.AORA_SUSPEND_NOTIFICATION"
        const val ACTION_MIC_OFF_NOTIFICATION = "com.zarro.ame.action.AORA_MIC_OFF_NOTIFICATION"

        private const val EXTRA_LIVE_DIAG = "extra_live_diag"
        private const val EXTRA_PHRASE_MODE = "extra_phrase_mode"
        private const val EXTRA_PRONUNCIATION = "extra_pronunciation"
        private const val EXTRA_SENSITIVITY = "extra_sensitivity"
        private const val EXTRA_CUSTOM_PHONEMES = "extra_custom_phonemes"
        private const val EXTRA_COOLDOWN_MS = "extra_cooldown_ms"
        private const val EXTRA_SPEAKER_GUARD = "extra_speaker_guard"

        fun pause(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, AoraSentinelService::class.java).setAction(ACTION_PAUSE_SENTINEL)
                )
            }
        }

        fun setLiveDiagMode(context: Context, enabled: Boolean) {
            runCatching {
                context.startService(
                    Intent(context, AoraSentinelService::class.java)
                        .setAction(ACTION_SET_LIVE_DIAG)
                        .putExtra(EXTRA_LIVE_DIAG, enabled)
                )
            }
        }

        fun startOrConfigure(
            context: Context,
            config: WakeEngineConfig,
            speakerGuard: Boolean
        ) {
            val intent = Intent(context, AoraSentinelService::class.java).apply {
                action = ACTION_CONFIGURE_SENTINEL
                putExtra(EXTRA_PHRASE_MODE, config.phraseMode.name)
                putExtra(EXTRA_PRONUNCIATION, config.pronunciation.name)
                putExtra(EXTRA_SENSITIVITY, config.sensitivity.name)
                putExtra(EXTRA_CUSTOM_PHONEMES, config.customPhonemes)
                putExtra(EXTRA_COOLDOWN_MS, config.cooldownMs)
                putExtra(EXTRA_SPEAKER_GUARD, speakerGuard)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AoraSentinelService::class.java))
            }
        }
    }
}
