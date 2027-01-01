package com.opendroid.ai.core.voice

/**
 * Authoritative compile-time policy for the text-first intelligence core pivot.
 *
 * When [VOICE_ENABLED] is `false`, all microphone capture, wake-word detection,
 * speech recognition, dictation, TTS playback, voice model loading, and voice
 * foreground services remain strictly shut down across all entry points.
 *
 * Previously downloaded models, databases, and rollback APKs remain preserved on disk.
 */
object VoiceSubsystemPolicy {
    const val VOICE_ENABLED: Boolean = false
    const val DISABLED_REASON: String =
        "Voice and microphone subsystems are disabled in the text-first intelligence build."
}
