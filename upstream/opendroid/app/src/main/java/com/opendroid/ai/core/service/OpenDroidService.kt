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
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.ListeningMode
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.RoutedSpeechRecognitionEngine
import com.opendroid.ai.core.voice.VoiceApprovalIntent
import com.opendroid.ai.core.voice.VoiceApprovalParser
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

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var foregroundStarted = false
    private var lifecycleReceiver: BroadcastReceiver? = null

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
                agentLoop.processQuery(query, this)
            },
            onVoiceQueryError = { _ ->
                if (agentLoop.agentState.value is AgentState.Listening) {
                    agentLoop.setAgentState(AgentState.Idle)
                }
                audioSessionCoordinator.clearError()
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

        // Bind Agent Loop TTS (both single-shot and Operation FLOW clause streaming) to the coordinator.
        agentLoop.voicePipelineTracer = voicePipelineTracer
        agentLoop.lastSpeechResultProvider = { routedSpeechEngine.lastTranscriptResult.value }
        agentLoop.onSpeechDeliveryContextCallback = { emotion, mode, intensity ->
            audioSessionCoordinator.setSpeechDeliveryContext(emotion, mode, intensity)
        }
        agentLoop.onSpeakCallback = { text ->
            val spokenId = audioSessionCoordinator.speak(text)
            if (spokenId.isEmpty() && agentLoop.agentState.value is AgentState.Speaking) {
                agentLoop.setAgentState(AgentState.Idle)
            }
        }
        agentLoop.onSpeakStreamStartCallback = {
            audioSessionCoordinator.beginSpeechStream()
        }
        agentLoop.onSpeakClauseCallback = { utteranceId, clause ->
            audioSessionCoordinator.enqueueSpeechClause(utteranceId, clause)
        }
        agentLoop.onSpeakStreamFinishCallback = { utteranceId ->
            audioSessionCoordinator.finishSpeechStream(utteranceId)
        }
        // Stop and Clear cancel the task; speech already playing or still being fetched
        // must stop with it.
        agentLoop.onStopSpeakingCallback = {
            audioSessionCoordinator.stopSpeaking()
        }

        // Mirror coordinator voice-query listening and TTS completion into AgentState.
        serviceScope.launch {
            var previousAudioState: AudioSessionState = audioSessionCoordinator.state.value
            audioSessionCoordinator.snapshot.collectLatest { audioSnapshot ->
                if (audioSnapshot.state == AudioSessionState.LISTENING &&
                    audioSnapshot.listeningMode == ListeningMode.VOICE_QUERY
                ) {
                    agentLoop.setAgentState(AgentState.Listening)
                }
                if (previousAudioState == AudioSessionState.SPEAKING &&
                    audioSnapshot.state != AudioSessionState.SPEAKING &&
                    agentLoop.agentState.value is AgentState.Speaking
                ) {
                    agentLoop.setAgentState(AgentState.Idle)
                }
                previousAudioState = audioSnapshot.state
            }
        }

        mcpServer.start()

        // Monitor wake & speech routing configuration dynamically.
        serviceScope.launch {
            settingsRepository.llmConfig.collectLatest { config ->
                localWakeWordDetector.updateConfig(config.toWakeEngineConfig())
                audioSessionCoordinator.setWakeGreeting(
                    if (config.playWakeGreeting) "Ame listening." else ""
                )
                audioSessionCoordinator.setWakeWordEnabled(!config.showFloatingButton)
                audioSessionCoordinator.setContinuousConversationEnabled(config.continuousConversationEnabled)
                audioSessionCoordinator.updateSpeechBackendStatus(
                    mode = config.speechProviderMode,
                    backend = routedSpeechEngine.diagnostics.value.activeBackend
                )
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

        // Synchronize agent execution/approval proposals with coordinator approval gates.
        serviceScope.launch {
            agentLoop.agentState.collectLatest { state ->
                audioSessionCoordinator.onAgentStateChanged(state)
            }
        }
    }

    private fun startForegroundCompat(): Boolean {
        val notification = createNotification()
        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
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
            ACTION_EMERGENCY_STOP -> audioSessionCoordinator.emergencyStop()
            ACTION_TRIGGER_RECORD -> startListeningForQuery()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterPowerAndLockReceiver()
        serviceScope.cancel()
        audioSessionCoordinator.onServiceDestroyed()
        if (!foregroundStarted) return
        mcpServer.stop()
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
                    }
                }
            }
        }
        lifecycleReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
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
