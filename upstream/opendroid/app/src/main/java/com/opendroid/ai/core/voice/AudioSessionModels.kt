package com.opendroid.ai.core.voice

/**
 * Deterministic states for Ame's unified audio and microphone session coordinator.
 */
enum class AudioSessionState {
    DISABLED,
    STANDBY,
    WAKE_DETECTED,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    INTERRUPTED,
    ERROR
}

/**
 * Identifies which logical coordinator workflow owns the current audio session.
 */
enum class LogicalAudioOwner {
    NONE,
    WAKE_STANDBY,
    USER_DICTATION,
    VOICE_QUERY,
    APPROVAL_LISTEN,
    TTS_PLAYBACK,
    AGENT_THINKING
}

/**
 * Identifies whether Android microphone hardware/recognizer capture is currently held,
 * kept distinct from [LogicalAudioOwner] so speech playback, thinking, and idle states
 * are never confused with active microphone capture.
 */
enum class MicOwner {
    NONE,
    WAKE_WORD,
    SPEECH_RECOGNITION
}

/**
 * Active foreground speech recognition purpose.
 */
enum class ListeningMode {
    DICTATION,
    VOICE_QUERY,
    APPROVAL_LISTEN
}

/**
 * Active audio routing destination observed by the coordinator.
 */
enum class AudioRoute {
    BUILTIN,
    WIRED_HEADSET,
    BLUETOOTH,
    UNKNOWN
}

/**
 * Transient/permanent Android audio focus state tracked by the coordinator.
 */
enum class AudioFocusStatus {
    NONE,
    GRANTED,
    LOST_TRANSIENT,
    LOST_TRANSIENT_DUCK,
    LOST
}

/**
 * Strict arbitration levels ordered from highest preemption power to lowest.
 */
enum class AudioPriority(val level: Int) {
    IDLE(0),
    WAKE_STANDBY(20),
    SPEECH_OUTPUT(40),
    VOICE_QUERY(50),
    APPROVAL_LISTEN(60),
    EXPLICIT_USER_MIC(80),
    EMERGENCY_OR_REVOCATION(100)
}

/**
 * Recorded state-machine edge used for deterministic debugging and verification.
 */
data class AudioStateTransition(
    val from: AudioSessionState,
    val to: AudioSessionState,
    val reason: String,
    val sessionId: Long,
    val timestampMs: Long,
    val turnId: String? = null,
    val sessionEpoch: Long = 0L
)

/**
 * Observable snapshot of coordinator state, logical vs. Android microphone ownership,
 * active privacy flags, route/focus diagnostics, and current error message.
 */
data class AudioSessionSnapshot(
    val state: AudioSessionState = AudioSessionState.DISABLED,
    val logicalOwner: LogicalAudioOwner = LogicalAudioOwner.NONE,
    val micOwner: MicOwner = MicOwner.NONE,
    val listeningMode: ListeningMode? = null,
    val activeSessionId: Long = 0L,
    val activeTurnId: String? = null,
    val sessionEpoch: Long = 0L,
    val partialTranscript: String = "",
    val lastError: String? = null,
    val wakeOptInEnabled: Boolean = false,
    val hasMicPermission: Boolean = false,
    val hasAudioFocus: Boolean = false,
    val audioFocusStatus: AudioFocusStatus = AudioFocusStatus.NONE,
    val audioRoute: AudioRoute = AudioRoute.BUILTIN,
    val emergencyStopped: Boolean = false,
    val speechProviderMode: SpeechProviderMode = SpeechProviderMode.AUTO,
    val activeSpeechBackend: ActiveSpeechBackend = ActiveSpeechBackend.NONE,
    val continuousMode: Boolean = false
) {
    /** True only when an Android microphone consumer currently holds capture ownership. */
    val hasAndroidMicOwnership: Boolean
        get() = micOwner != MicOwner.NONE

    /** Visible privacy indicator: true whenever Ame is actively listening with mic ownership. */
    val isMicActive: Boolean
        get() = hasAndroidMicOwnership
}

/**
 * Port around background wake detection so [AudioSessionCoordinator] remains testable without Android.
 */
interface WakeWordEnginePort {
    fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit = {})
    fun stopListening()
    fun consumeLastWakeAudioTail(): FloatArray? = null
    fun setSelfOutputPlaybackActive(active: Boolean) {}
    fun currentAoraMetrics(): com.opendroid.ai.core.aora.AoraEnergyMetrics =
        com.opendroid.ai.core.aora.AoraEnergyMetrics()
    fun releaseResources() {}
    fun destroy()
}

/**
 * Port around foreground speech recognition sessions.
 */
interface SpeechRecognitionPort {
    fun prewarm() {}
    fun acceptWakePreRoll(pcm16k: FloatArray?) {}
    fun setNextListeningPolicy(policy: ListeningPolicy) {}
    fun startListening(
        onResult: (String) -> Unit,
        onPartialResult: (String) -> Unit = {},
        onEndOfSpeech: () -> Unit = {},
        onError: (String) -> Unit
    )
    fun stopListening()
    fun cancel()
    fun destroy()
}

enum class ResponseModalityPolicy(val label: String, val description: String) {
    ALWAYS_SPEAK("Always Speak", "Speak every ordinary assistant reply aloud, including typed chat."),
    ADAPTIVE("Adaptive", "Speak automatically for voice turns or when explicitly requested."),
    TEXT_ONLY("Text Only", "Silent by default; use per-message play buttons when you want audio.")
}

enum class VoicePlaybackStage {
    IDLE,
    PREPARING,
    SPEAKING,
    FAILED
}

data class VoicePlaybackStatus(
    val stage: VoicePlaybackStage = VoicePlaybackStage.IDLE,
    val activeUtteranceId: String? = null,
    val activeMessageId: String? = null,
    val backendLabel: String = "",
    val failureReason: String? = null,
    val lastSpokenMessageId: String? = null,
    val activeClauseText: String? = null,
    val completedSpokenCharCount: Int = 0,
    val turnId: String? = null,
    val sessionEpoch: Long = 0L
) {
    val isBusy: Boolean
        get() = stage == VoicePlaybackStage.PREPARING || stage == VoicePlaybackStage.SPEAKING
}

/**
 * Port around text-to-speech playback and release completion signaling.
 */
interface TextToSpeechPort {
    var onCompletionListener: ((utteranceId: String) -> Unit)?
    fun setPlaybackStartedListener(listener: ((utteranceId: String, backendLabel: String) -> Unit)?) {}
    fun setClausePlaybackListener(listener: ((utteranceId: String, clauseText: String) -> Unit)?) {}
    fun setFailureListener(listener: ((utteranceId: String, reason: String) -> Unit)?) {}
    fun setDeliveryContext(
        emotion: com.opendroid.ai.core.personality.TentativeEmotion = com.opendroid.ai.core.personality.TentativeEmotion.NEUTRAL,
        personalityMode: com.opendroid.ai.core.personality.AmePersonalityMode = com.opendroid.ai.core.personality.AmePersonalityMode.EVERYDAY,
        expressivenessIntensity: Float = 0.65f
    ) {}
    fun setExpressionModeOverride(mode: WhiteExpressionMode?) {}
    fun speak(text: String, utteranceId: String = java.util.UUID.randomUUID().toString()): String
    fun beginSpeechStream(utteranceId: String = java.util.UUID.randomUUID().toString()): Boolean = true
    fun enqueueSpeechClause(utteranceId: String, clauseText: String) {}
    fun finishSpeechStream(utteranceId: String) {
        onCompletionListener?.invoke(utteranceId)
    }
    fun speakLocalPreview(
        text: String,
        voiceName: String? = null,
        utteranceId: String = java.util.UUID.randomUUID().toString()
    ): String = speak(text, utteranceId)
    suspend fun listInstalledLocalVoices(): List<InstalledVoiceDescriptor> = emptyList()
    fun supportsFocusPauseResume(): Boolean = false
    fun pauseForTransientFocus(): Boolean = false
    fun resumeAfterTransientFocus(): Boolean = false
    fun setTransientDucking(ducked: Boolean) {}
    fun warmUp() {}
    fun stop()
    fun destroy()
}

/**
 * Port around Android audio focus negotiation.
 */
interface AudioFocusController {
    fun requestFocus(forSpeechOutput: Boolean, onFocusChanged: (AudioFocusStatus) -> Unit): Boolean
    fun abandonFocus()
    fun blockedFocusReason(): String = "Audio focus denied by another app"
}

/**
 * Port around wired headset / Bluetooth / noisy audio route events.
 */
interface AudioRouteMonitor {
    fun start(onRouteChanged: (route: AudioRoute, disruptiveDisconnect: Boolean) -> Unit)
    fun stop()
}

/**
 * Port checking runtime RECORD_AUDIO permission without leaking Context into state logic.
 */
fun interface MicPermissionChecker {
    fun hasRecordAudioPermission(): Boolean
}
