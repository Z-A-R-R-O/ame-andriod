package com.opendroid.ai.core.personality

import com.opendroid.ai.core.voice.ActiveSpeechBackend
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.SpeechProviderMode

/**
 * Calm, caring, constructively honest microcopy for Ame.
 *
 * All messages reflect verified runtime state — never fabricating awareness, memory, or
 * offline guarantees.
 */
object AmePersonality {

    data class SpeechProviderSummary(
        val badgeLabel: String,
        val detailLine: String,
        val isStrictlyOffline: Boolean
    )

    /** Builds a time-aware greeting using the real stored user name when available. */
    fun greeting(userName: String?, hourOfDay: Int): String {
        val cleanName = userName?.trim()?.takeIf { it.isNotEmpty() }
        val timeGreeting = when (hourOfDay) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Hello"
        }
        return if (cleanName != null) {
            "$timeGreeting, $cleanName"
        } else {
            timeGreeting
        }
    }

    /** Human-readable status subtitle directly matching AudioSessionCoordinator state. */
    fun statusHeadline(snapshot: AudioSessionSnapshot): String = when (snapshot.state) {
        AudioSessionState.DISABLED -> if (snapshot.hasMicPermission) {
            "Ready whenever you want to talk"
        } else {
            "Microphone access is paused"
        }
        AudioSessionState.STANDBY -> "Listening gently for your wake phrase"
        AudioSessionState.WAKE_DETECTED -> "Wake phrase heard — getting ready"
        AudioSessionState.LISTENING -> "I'm listening…"
        AudioSessionState.TRANSCRIBING -> "Turning speech into text…"
        AudioSessionState.THINKING -> "Thinking this through…"
        AudioSessionState.SPEAKING -> "Speaking"
        AudioSessionState.INTERRUPTED -> "Paused — ready when you are"
        AudioSessionState.ERROR -> snapshot.lastError?.takeIf { it.isNotBlank() }
            ?: "Audio hit a snag — tap to retry"
    }

    /** Concise single-word or two-word state badge for screen readers and chips. */
    fun stateDisplayName(state: AudioSessionState): String = when (state) {
        AudioSessionState.DISABLED -> "Idle"
        AudioSessionState.STANDBY -> "Standby"
        AudioSessionState.WAKE_DETECTED -> "Awake"
        AudioSessionState.LISTENING -> "Listening"
        AudioSessionState.TRANSCRIBING -> "Transcribing"
        AudioSessionState.THINKING -> "Thinking"
        AudioSessionState.SPEAKING -> "Speaking"
        AudioSessionState.INTERRUPTED -> "Interrupted"
        AudioSessionState.ERROR -> "Needs attention"
    }

    /**
     * Explains active speech routing honestly — never claiming SYSTEM recognition is
     * guaranteed offline or concealing CLOUD audio transmission.
     */
    fun describeSpeechProvider(
        mode: SpeechProviderMode,
        activeBackend: ActiveSpeechBackend,
        localModelInstalled: Boolean,
        allowCloudFallback: Boolean
    ): SpeechProviderSummary = when (activeBackend) {
        ActiveSpeechBackend.LOCAL_WHISPER -> SpeechProviderSummary(
            badgeLabel = "Local Offline",
            detailLine = "On-device Whisper & Silero VAD. Audio stays on your phone.",
            isStrictlyOffline = true
        )
        ActiveSpeechBackend.CLOUD_WHISPER -> SpeechProviderSummary(
            badgeLabel = "Cloud Voice",
            detailLine = "Encrypted audio is sent to your configured cloud endpoint.",
            isStrictlyOffline = false
        )
        ActiveSpeechBackend.ANDROID_SYSTEM -> SpeechProviderSummary(
            badgeLabel = "System Voice",
            detailLine = "Uses Android SpeechRecognizer; network may be required by Android.",
            isStrictlyOffline = false
        )
        ActiveSpeechBackend.NONE -> when (mode) {
            SpeechProviderMode.LOCAL -> if (localModelInstalled) {
                SpeechProviderSummary(
                    badgeLabel = "Local Offline",
                    detailLine = "On-device Whisper is ready for offline speech.",
                    isStrictlyOffline = true
                )
            } else {
                SpeechProviderSummary(
                    badgeLabel = "Local (Needs Model)",
                    detailLine = "Download a local Whisper model in Settings to transcribe offline.",
                    isStrictlyOffline = true
                )
            }
            SpeechProviderMode.CLOUD -> SpeechProviderSummary(
                badgeLabel = "Cloud Voice",
                detailLine = "Configured for remote cloud transcription when recording.",
                isStrictlyOffline = false
            )
            SpeechProviderMode.SYSTEM -> SpeechProviderSummary(
                badgeLabel = "System Voice",
                detailLine = "Uses Android's built-in recognizer (not guaranteed offline).",
                isStrictlyOffline = false
            )
            SpeechProviderMode.AUTO -> if (localModelInstalled) {
                SpeechProviderSummary(
                    badgeLabel = "Auto · Local Ready",
                    detailLine = "Prefers on-device Whisper offline when available.",
                    isStrictlyOffline = true
                )
            } else if (allowCloudFallback) {
                SpeechProviderSummary(
                    badgeLabel = "Auto · Remote Fallback",
                    detailLine = "No local model installed; may use cloud or Android System recognizer.",
                    isStrictlyOffline = false
                )
            } else {
                SpeechProviderSummary(
                    badgeLabel = "Auto · System Voice",
                    detailLine = "Install Whisper for offline speech; currently uses Android recognizer.",
                    isStrictlyOffline = false
                )
            }
        }
    }

    /** Honest starter prompts reflecting real capabilities without fabricated claims. */
    val starterSuggestions: List<Pair<String, String>> = listOf(
        "Plan a task" to "Break down a multi-step device action I can review before it runs",
        "Check my schedule" to "Review active routines and today's saved tasks",
        "Check connectivity" to "Verify which voice and AI providers are ready right now"
    )
}
