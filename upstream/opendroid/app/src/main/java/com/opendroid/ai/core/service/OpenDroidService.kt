package com.opendroid.ai.core.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.aora.AoraProcessBridge
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.ListeningMode
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.RoutedSpeechRecognitionEngine
import com.opendroid.ai.core.voice.VoiceApprovalIntent
import com.opendroid.ai.core.voice.VoiceApprovalParser
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.toWakeEngineConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OpenDroidService : Service() {

    @Inject
    lateinit var agentLoop: AgentLoop

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var mcpServer: McpServer

    @Inject
    lateinit var audioSessionCoordinator: AudioSessionCoordinator

    @Inject
    lateinit var localWakeWordDetector: LocalWakeWordDetector

    @Inject
    lateinit var routedSpeechEngine: RoutedSpeechRecognitionEngine

    @Inject
    lateinit var voicePipelineTracer: com.opendroid.ai.core.voice.VoicePipelineTracer

    @Inject
    lateinit var liteRTLMProvider: com.opendroid.ai.core.llm.providers.LiteRTLMProvider

    @Inject
    lateinit var aoraExperienceController: com.opendroid.ai.core.aora.AoraExperienceController

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var foregroundStarted = false
    private var lifecycleReceiver: BroadcastReceiver? = null
    private var aoraTelemetryReceiver: BroadcastReceiver? = null
    private var latestConfig: LLMConfig = LLMConfig()
    private var sentinelRunningReported: Boolean = false

    companion object {
        const val ACTION_TRIGGER_RECORD = "com.zarro.ame.action.TRIGGER_RECORD"
        const val ACTION_EMERGENCY_STOP = "com.zarro.ame.action.EMERGENCY_STOP"
        private const val CHANNEL_ID = "ame_agent_channel"
        private const val NOTIFICATION_ID = 2024
        
        fun start(context: Context) {
            val intent = Intent(context, OpenDroidService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, OpenDroidService::class.java)
            context.stopService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()

        // Start Foreground Notification. A refused start (boot on Android 15, or a
        // sticky restart from the background) stops the service instead of crashing
        // the process; MainActivity and the Navigation ON_RESUME hook start it again.
        createNotificationChannel()
        foregroundStarted = startForegroundCompat()
        if (!foregroundStarted) {
            stopSelf()
            return
        }

        // Start unified audio coordinator and wire wake, query, approval, and TTS handlers.
        audioSessionCoordinator.onServiceStarted(
            wakeGreeting = AudioSessionCoordinator.DEFAULT_WAKE_GREETING,
            onVoiceQueryResult = { query ->
                android.util.Log.i("AoraLiveDiag", "STAGE=ASR_QUERY_RESULT len=${query.length}")
                agentLoop.processQuery(query, this)
            },
            onVoiceQueryError = { err ->
                android.util.Log.w("AoraLiveDiag", "STAGE=ASR_QUERY_ERROR err=$err")
                if (err.startsWith("WAKE_ONLY:") && !latestConfig.voiceOutputMuted) {
                    audioSessionCoordinator.speak("I'm listening, Zarro.")
                } else {
                    if (agentLoop.agentState.value is AgentState.Listening) {
                        agentLoop.setAgentState(AgentState.Idle)
                    }
                    audioSessionCoordinator.clearError()
                }
            },
            onApprovalUtterance = { planId, utterance ->
                when (VoiceApprovalParser.parse(utterance)) {
                    VoiceApprovalIntent.APPROVE -> agentLoop.approveProposedPlan(this, planId)
                    VoiceApprovalIntent.REJECT -> agentLoop.rejectProposedPlan()
                    VoiceApprovalIntent.NONE -> Unit
                }
            },
            onApprovalError = { _ ->
                audioSessionCoordinator.clearError()
            }
        )

        // Bind service-only tracer and speech-result provider; AgentLoop owns coordinator TTS defaults
        // so typed chat replies speak reliably even when microphone permission / service is off.
        agentLoop.voicePipelineTracer = voicePipelineTracer
        agentLoop.lastSpeechResultProvider = { routedSpeechEngine.lastTranscriptResult.value }

        // Mirror coordinator voice-query listening into AgentState.
        serviceScope.launch {
            audioSessionCoordinator.snapshot.collectLatest { audioSnapshot ->
                if (audioSnapshot.state == AudioSessionState.LISTENING &&
                    audioSnapshot.listeningMode == ListeningMode.VOICE_QUERY
                ) {
                    agentLoop.setAgentState(AgentState.Listening)
                }
            }
        }

        mcpServer.start()

        // Monitor wake & speech routing configuration dynamically.
        serviceScope.launch {
            settingsRepository.llmConfig.collectLatest { config ->
                latestConfig = config
                localWakeWordDetector.updateConfig(config.toWakeEngineConfig())
                localWakeWordDetector.updateSpeakerGuard(
                    enabled = config.aoraSpeakerGuardEnabled,
                    profile = config.ownerVoiceProfile
                )
                audioSessionCoordinator.setWakeGreeting(
                    if (config.playWakeGreeting) "Ame listening." else ""
                )
                audioSessionCoordinator.setAoraScreenOffStandby(config.aoraAllowScreenOffStandby)
                audioSessionCoordinator.setAoraTempSuspended(config.aoraTempSuspended, "user_toggle")
                audioSessionCoordinator.setAoraAdaptiveEchoEnabled(config.aoraAdaptiveEchoEnabled)
                audioSessionCoordinator.setWakeWordEnabled(!config.showFloatingButton)
                audioSessionCoordinator.setContinuousConversationEnabled(config.continuousConversationEnabled)
                audioSessionCoordinator.updateSpeechBackendStatus(
                    mode = config.speechProviderMode,
                    backend = routedSpeechEngine.diagnostics.value.activeBackend
                )
                syncAoraEnvironmentAndSentinel(config, audioSessionCoordinator.snapshot.value.state)
            }
        }

        // Re-sync isolated :aora sentinel cleanly after conversational turns complete, and
        // asynchronously warm the local LLM ONLY once LISTENING audio capture is already running.
        serviceScope.launch {
            audioSessionCoordinator.snapshot.collectLatest { audioSnapshot ->
                syncAoraEnvironmentAndSentinel(latestConfig, audioSnapshot.state)
                if (audioSnapshot.state == AudioSessionState.LISTENING &&
                    !liteRTLMProvider.isEngineResident()
                ) {
                    val zone = audioSessionCoordinator.aoraSnapshot.value.thermalZone
                    serviceScope.launch(Dispatchers.IO) {
                        liteRTLMProvider.prewarmIfSafe(thermalZone = zone)
                    }
                }
            }
        }

        // AORA ZERO strict memory discipline: immediately release resident heavy local weights
        // when settling into ZERO standby, disabled/suspended states, or critical thermal pressure.
        serviceScope.launch {
            audioSessionCoordinator.aoraSnapshot.collectLatest { aoraSnap ->
                val shouldUnload = aoraSnap.state == com.opendroid.ai.core.aora.AoraState.ZERO ||
                    aoraSnap.state == com.opendroid.ai.core.aora.AoraState.DISABLED ||
                    aoraSnap.state == com.opendroid.ai.core.aora.AoraState.SUSPENDED ||
                    aoraSnap.thermalZone == com.opendroid.ai.core.voice.ThermalZone.CRITICAL
                if (shouldUnload && liteRTLMProvider.isEngineResident()) {
                    serviceScope.launch(Dispatchers.IO) {
                        liteRTLMProvider.releaseEngine()
                    }
                }
            }
        }

        // Surface concrete speech recognition backend (Local / Cloud / System) to AudioSessionCoordinator.
        serviceScope.launch {
            routedSpeechEngine.diagnostics.collectLatest { diag ->
                val mode = audioSessionCoordinator.snapshot.value.speechProviderMode
                audioSessionCoordinator.updateSpeechBackendStatus(mode, diag.activeBackend)
            }
        }

        registerPowerAndLockReceiver()
        registerAoraTelemetryReceiver()

        // Synchronize agent execution/approval proposals with coordinator approval gates.
        serviceScope.launch {
            agentLoop.agentState.collectLatest { state ->
                audioSessionCoordinator.onAgentStateChanged(state)
            }
        }
    }

    private fun playWakeAckToneIfAllowed() {
        if (latestConfig.voiceOutputMuted) return
        runCatching {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 75)
            tg.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 90)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { tg.release() }
            }, 220L)
            android.util.Log.i("AoraLiveDiag", "STAGE=AUDIBLE_ACK_TONE")
        }
    }

    private fun startForegroundCompat(): Boolean {
        val notification = createNotification()
        val micGranted = com.opendroid.ai.core.voice.VoiceSubsystemPolicy.VOICE_ENABLED &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val types = ForegroundStart.typesFor(android.os.Build.VERSION.SDK_INT, micGranted)
        return ForegroundStart.startFirstAllowed(types) { type ->
            if (type == null) {
                startForeground(NOTIFICATION_ID, notification)
            } else {
                androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            }
        }
    }

    private fun startListeningForQuery() {
        audioSessionCoordinator.startVoiceQuery(
            onResult = { query ->
                agentLoop.processQuery(query, this)
            },
            onError = { _ ->
                if (agentLoop.agentState.value is AgentState.Listening) {
                    agentLoop.setAgentState(AgentState.Idle)
                }
                audioSessionCoordinator.clearError()
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The service is already stopping; a sticky restart would only be refused again.
        if (!foregroundStarted) return START_NOT_STICKY
        audioSessionCoordinator.refreshMicPermission()
        when (intent?.action) {
            ACTION_EMERGENCY_STOP -> {
                AoraSentinelService.stop(this)
                audioSessionCoordinator.emergencyStop()
            }
            ACTION_TRIGGER_RECORD -> {
                AoraSentinelService.stop(this)
                startListeningForQuery()
            }
            AoraProcessBridge.ACTION_SENTINEL_WAKE -> {
                val tIpcRecvNs = android.os.SystemClock.elapsedRealtimeNanos()
                val phrase = intent.getStringExtra(AoraProcessBridge.EXTRA_PHRASE) ?: "@Hey_Ameila"
                val wakeTail = intent.getFloatArrayExtra(AoraProcessBridge.EXTRA_WAKE_TAIL_FLOATS)
                val tWakeNs = intent.getLongExtra(AoraProcessBridge.EXTRA_WAKE_DETECT_NS, 0L)
                val releaseMicMs = intent.getLongExtra(AoraProcessBridge.EXTRA_RELEASE_MIC_MS, -1L)
                val tIpcSendNs = intent.getLongExtra(AoraProcessBridge.EXTRA_IPC_SEND_NS, 0L)
                val ipcTravelMs = if (tIpcSendNs > 0L) ((tIpcRecvNs - tIpcSendNs) / 1_000_000L).coerceAtLeast(0L) else -1L
                sentinelRunningReported = false
                val persisted = com.opendroid.ai.core.aora.AlwaysAliveHealthStore.read(this)
                if (persisted.alwaysAliveEnabled && !audioSessionCoordinator.snapshot.value.emergencyStopped) {
                    audioSessionCoordinator.setWakeWordEnabled(true)
                    audioSessionCoordinator.setAoraTempSuspended(false, "sentinel_wake_ipc")
                }
                // Do NOT play an audible ack beep over the continuous user command;
                // EDGE auto-expands visually via AoraExperienceController.
                audioSessionCoordinator.notifyExternalSentinelWake(phrase = phrase, wakeTail = wakeTail)
                val tAsrReadyNs = android.os.SystemClock.elapsedRealtimeNanos()
                val asrHandoffMs = ((tAsrReadyNs - tIpcRecvNs) / 1_000_000L).coerceAtLeast(0L)
                val totalWakeToAsrMs = if (tWakeNs > 0L) ((tAsrReadyNs - tWakeNs) / 1_000_000L).coerceAtLeast(0L) else -1L
                android.util.Log.i(
                    "AoraLiveDiag",
                    "STAGE=WAKE_TIMELINE phrase=$phrase tailSamples=${wakeTail?.size ?: 0} " +
                        "releaseMicMs=$releaseMicMs ipcTravelMs=$ipcTravelMs asrReadyMs=$asrHandoffMs " +
                        "totalWakeToAsrMs=$totalWakeToAsrMs state=${audioSessionCoordinator.snapshot.value.state}"
                )
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterPowerAndLockReceiver()
        unregisterAoraTelemetryReceiver()
        val keepSentinelAlive = com.opendroid.ai.core.aora.AlwaysAliveHealthStore.read(this).alwaysAliveEnabled &&
            !audioSessionCoordinator.snapshot.value.emergencyStopped &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!keepSentinelAlive) {
            AoraSentinelService.stop(this)
        } else {
            com.opendroid.ai.core.aora.AlwaysAliveHealthStore.recordEvent(
                this,
                "MAIN_SERVICE_DESTROYED_SENTINEL_KEPT_ALIVE",
                incrementRecovery = true
            )
        }
        runCatching { stopService(Intent(this, com.opendroid.ai.core.aora.AoraEdgeOverlayService::class.java)) }
        serviceScope.cancel()
        audioSessionCoordinator.onServiceDestroyed()
        if (!foregroundStarted) return
        mcpServer.stop()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val persisted = com.opendroid.ai.core.aora.AlwaysAliveHealthStore.read(this)
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (persisted.alwaysAliveEnabled && micOk && !audioSessionCoordinator.snapshot.value.emergencyStopped) {
            com.opendroid.ai.core.aora.AlwaysAliveHealthStore.recordEvent(
                this,
                "APP_SWIPED_RECENTS_SENTINEL_REARMED",
                incrementRecovery = true
            )
            AoraSentinelService.startOrConfigure(
                context = this,
                config = latestConfig.toWakeEngineConfig(),
                speakerGuard = latestConfig.aoraSpeakerGuardEnabled
            )
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun syncAoraEnvironmentAndSentinel(
        config: LLMConfig,
        audioState: AudioSessionState
    ) {
        val hw = AoraHardwareCapabilityAudit.inspect(this)
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        val availRamMb = if (am != null) {
            am.getMemoryInfo(memInfo)
            memInfo.availMem / (1024L * 1024L)
        } else {
            4096L
        }
        val useIsolated = config.aoraIsolatedSentinel
        audioSessionCoordinator.setExternalSentinelHandlesStandby(useIsolated)

        val wakeEnabled = !config.showFloatingButton
        com.opendroid.ai.core.aora.AlwaysAliveHealthStore.syncPreferences(
            context = this,
            alwaysAliveEnabled = wakeEnabled && !config.aoraTempSuspended,
            allowScreenOffStandby = config.aoraAllowScreenOffStandby,
            phraseModeName = config.wakePhraseMode.name,
            sensitivityName = config.wakeSensitivity.name,
            pronunciationName = config.wakePronunciation.name
        )

        val standbyAllowed = wakeEnabled &&
            !config.aoraTempSuspended &&
            !audioSessionCoordinator.snapshot.value.emergencyStopped &&
            hw.micPermissionGranted &&
            (!hw.isDeviceLocked || config.aoraAllowScreenOffStandby)

        val busyTurn = audioState in setOf(
            AudioSessionState.WAKE_DETECTED,
            AudioSessionState.LISTENING,
            AudioSessionState.TRANSCRIBING,
            AudioSessionState.THINKING,
            AudioSessionState.SPEAKING
        )

        if (useIsolated && standbyAllowed && !busyTurn) {
            AoraSentinelService.startOrConfigure(
                context = this,
                config = config.toWakeEngineConfig(),
                speakerGuard = config.aoraSpeakerGuardEnabled
            )
            sentinelRunningReported = true
        } else {
            if (sentinelRunningReported) {
                AoraSentinelService.stop(this)
                sentinelRunningReported = false
            }
        }

        val sentinelPssMb = AoraProcessBridge.querySentinelProcessPssMb(this)
        val overlayOk = AoraHardwareCapabilityAudit.canDrawOverlays(this)
        if (overlayOk && config.aoraEdgeConfig.enabled) {
            runCatching {
                startService(Intent(this, com.opendroid.ai.core.aora.AoraEdgeOverlayService::class.java))
            }
        } else {
            runCatching {
                stopService(Intent(this, com.opendroid.ai.core.aora.AoraEdgeOverlayService::class.java))
            }
        }
        audioSessionCoordinator.updateAoraEnvironmentState(
            isolatedSentinelEnabled = useIsolated,
            isolatedSentinelRunning = sentinelRunningReported,
            isDefaultAssistant = hw.isDefaultAssistant,
            ignoringBatteryOptimizations = hw.ignoringBatteryOptimizations,
            batteryLevelPct = hw.batteryPct,
            availableRamMb = availRamMb,
            sentinelPssMb = sentinelPssMb
        )
    }

    private fun registerAoraTelemetryReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    AoraProcessBridge.ACTION_TELEMETRY_UPDATE -> {
                        val (running, metrics) = AoraProcessBridge.parseTelemetry(intent)
                        sentinelRunningReported = running
                        val pss = AoraProcessBridge.querySentinelProcessPssMb(this@OpenDroidService)
                        audioSessionCoordinator.updateAoraEnvironmentState(
                            isolatedSentinelRunning = running,
                            sentinelPssMb = pss,
                            externalMetrics = metrics
                        )
                    }
                    AoraProcessBridge.ACTION_SENTINEL_SUSPEND_REQUEST -> {
                        serviceScope.launch {
                            settingsRepository.updateConfig { current ->
                                current.copy(aoraTempSuspended = true)
                            }
                        }
                        audioSessionCoordinator.setAoraTempSuspended(true, "notification_pause")
                    }
                    AoraProcessBridge.ACTION_SENTINEL_MIC_OFF_REQUEST -> {
                        serviceScope.launch {
                            settingsRepository.updateConfig { current ->
                                current.copy(showFloatingButton = true)
                            }
                        }
                        audioSessionCoordinator.emergencyStop()
                    }
                }
            }
        }
        aoraTelemetryReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(AoraProcessBridge.ACTION_TELEMETRY_UPDATE)
            addAction(AoraProcessBridge.ACTION_SENTINEL_SUSPEND_REQUEST)
            addAction(AoraProcessBridge.ACTION_SENTINEL_MIC_OFF_REQUEST)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun unregisterAoraTelemetryReceiver() {
        val receiver = aoraTelemetryReceiver ?: return
        aoraTelemetryReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun registerPowerAndLockReceiver() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        audioSessionCoordinator.setBatterySaverActive(powerManager?.isPowerSaveMode == true)
        audioSessionCoordinator.setScreenLocked(keyguardManager?.isKeyguardLocked == true)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> audioSessionCoordinator.setScreenLocked(true)
                    Intent.ACTION_USER_PRESENT -> audioSessionCoordinator.setScreenLocked(false)
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                        audioSessionCoordinator.setBatterySaverActive(pm?.isPowerSaveMode == true)
                        aoraExperienceController.refreshSystemFlags()
                    }
                    android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                        aoraExperienceController.refreshSystemFlags()
                    }
                }
            }
        }
        lifecycleReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        aoraExperienceController.refreshSystemFlags()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val aoraState = audioSessionCoordinator.aoraSnapshot.value.state
        @Suppress("DEPRECATION")
        val lowMemoryTrim = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
                aoraState == com.opendroid.ai.core.aora.AoraState.ZERO)
        if (lowMemoryTrim && liteRTLMProvider.isEngineResident()) {
            serviceScope.launch(Dispatchers.IO) {
                liteRTLMProvider.releaseEngine()
            }
        }
    }

    private fun unregisterPowerAndLockReceiver() {
        val receiver = lifecycleReceiver ?: return
        lifecycleReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AME Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps AME & Ameila background intelligence active"
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AME Active")
            .setContentText("Ameila background intelligence is running")
            .setSmallIcon(com.opendroid.ai.R.drawable.ic_notification_ame)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }
}
