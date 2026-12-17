package com.opendroid.ai.core.cognition

import com.opendroid.ai.core.voice.ResponseModalityPolicy
import java.util.Locale

enum class VoiceControlIntent {
    NONE,
    ENABLE_SPEAK,
    READ_LAST_MESSAGE,
    STOP_SPEAKING,
    MUTE,
    UNMUTE,
    SET_TEXT_ONLY
}

data class VoiceControlDecision(
    val intent: VoiceControlIntent,
    val spokenFeedback: String = ""
)

/**
 * Deterministic voice & modality command handler (PHASE A — RESONANCE).
 *
 * Ensures commands like "Can you speak?", "Say that aloud.", "Read your last message.",
 * "Talk to me.", and "Stop speaking." directly control application speech behavior
 * instead of falling back to generic LLM explanations.
 */
object NexusVoiceCommandRouter {

    fun parseCommand(rawQuery: String): VoiceControlDecision {
        val norm = rawQuery.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[?.!,]+$"""), "")
            .trim()
        if (norm.isEmpty()) return VoiceControlDecision(VoiceControlIntent.NONE)

        return when {
            STOP_SPEAKING_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(VoiceControlIntent.STOP_SPEAKING)
            MUTE_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(VoiceControlIntent.MUTE, "Got it—I muted voice playback.")
            UNMUTE_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(VoiceControlIntent.UNMUTE, "Okay! Voice playback is back on.")
            TEXT_ONLY_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(VoiceControlIntent.SET_TEXT_ONLY, "Switched to text-only replies. Tap play on any message to hear me.")
            READ_LAST_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(VoiceControlIntent.READ_LAST_MESSAGE)
            ENABLE_SPEAK_REGEX.containsMatchIn(norm) ->
                VoiceControlDecision(
                    VoiceControlIntent.ENABLE_SPEAK,
                    "Yes! Voice playback is active, and I'm right here—you can hear me now."
                )
            else -> VoiceControlDecision(VoiceControlIntent.NONE)
        }
    }

    fun requestsSpokenReplyInText(rawQuery: String): Boolean {
        val lower = rawQuery.lowercase(Locale.US)
        return EXPLICIT_SPEECH_REQUEST_IN_QUERY.containsMatchIn(lower)
    }

    fun shouldSpeakAutoResponse(
        policy: ResponseModalityPolicy,
        muted: Boolean,
        inputWasVoice: Boolean,
        explicitSpeechRequested: Boolean
    ): Boolean {
        if (muted) return false
        return when (policy) {
            ResponseModalityPolicy.ALWAYS_SPEAK -> true
            ResponseModalityPolicy.ADAPTIVE -> inputWasVoice || explicitSpeechRequested
            ResponseModalityPolicy.TEXT_ONLY -> explicitSpeechRequested
        }
    }

    private val ENABLE_SPEAK_REGEX = Regex(
        """^(?:can you speak|are you able to speak|do you speak|talk to me|speak to me|speak aloud|turn on (?:your )?voice|enable (?:voice|speech|audio)(?: responses?)?)$"""
    )
    private val READ_LAST_REGEX = Regex(
        """^(?:say that aloud|say it aloud|read that aloud|read your last message(?: aloud)?|read the last message(?: aloud)?|speak your last message|repeat that aloud)$"""
    )
    private val STOP_SPEAKING_REGEX = Regex(
        """^(?:stop speaking|stop talking|be quiet|quiet please|silence|shut up|cancel speech)$"""
    )
    private val MUTE_REGEX = Regex(
        """^(?:mute|mute voice|mute audio|mute yourself|go silent)$"""
    )
    private val UNMUTE_REGEX = Regex(
        """^(?:unmute|unmute voice|unmute audio|unmute yourself)$"""
    )
    private val TEXT_ONLY_REGEX = Regex(
        """^(?:switch to text only|text only mode)$"""
    )
    private val EXPLICIT_SPEECH_REQUEST_IN_QUERY = Regex(
        """\b(?:say (?:that|it|this) aloud|read (?:that|it|this) aloud|speak (?:out loud|aloud)|answer (?:me )?out loud|talk to me)\b"""
    )
}
