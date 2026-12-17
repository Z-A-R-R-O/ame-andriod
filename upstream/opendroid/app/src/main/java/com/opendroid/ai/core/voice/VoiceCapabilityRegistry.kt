package com.opendroid.ai.core.voice

/**
 * Honest capability declaration matrix for all integrated and evaluated voice backends.
 * Never fabricates native emotional synthesis controls when a backend only supports plain/phoneme prosody.
 */
enum class VoiceCapability(val label: String) {
    NATURAL_SPEECH("Natural speech"),
    NATIVE_LAUGHTER("Native laughter"),
    NATIVE_GIGGLES("Native giggles"),
    NATIVE_SIGHING("Native sighing"),
    BREATHING("Breathing"),
    SPEAKER_CONDITIONING("Speaker conditioning"),
    EMOTION_CONDITIONING("Emotion conditioning"),
    NATURAL_LANGUAGE_VOCAL_DIRECTION("Natural-language vocal direction"),
    PHONEME_INPUT("Phoneme input"),
    PHONEME_DURATION_CONTROL("Phoneme duration control"),
    PITCH_CONTROL("Pitch control"),
    SPEAKING_RATE_CONTROL("Speaking rate control"),
    STREAMING("Streaming playback"),
    CANCELLATION("Immediate cancellation"),
    OFFLINE_EXECUTION("Offline execution"),
    HARDWARE_ACCELERATION("GPU / hardware acceleration"),
    MULTILINGUAL_SYNTHESIS("Multilingual synthesis")
}

enum class CapabilitySupport(val badge: String) {
    NATIVELY_SUPPORTED("Native"),
    EXPERIMENTALLY_SUPPORTED("Experimental"),
    APPROXIMATED("Approximated"),
    UNSUPPORTED("Unsupported")
}

data class VoiceBackendCapabilityProfile(
    val backendId: String,
    val displayName: String,
    val architecture: TtsModelArchitecture?,
    val license: String,
    val capabilities: Map<VoiceCapability, CapabilitySupport>,
    val honestyNote: String
) {
    fun supportFor(capability: VoiceCapability): CapabilitySupport =
        capabilities[capability] ?: CapabilitySupport.UNSUPPORTED

    fun supportsAtLeastApproximated(capability: VoiceCapability): Boolean =
        supportFor(capability) != CapabilitySupport.UNSUPPORTED

    fun supportsNatively(capability: VoiceCapability): Boolean =
        supportFor(capability) == CapabilitySupport.NATIVELY_SUPPORTED
}

object VoiceCapabilityRegistry {

    val LITERT_KOKORO_GPU = VoiceBackendCapabilityProfile(
        backendId = "kokoro_litert_gpu",
        displayName = "Kokoro-82M (LiteRT GPU FP16)",
        architecture = TtsModelArchitecture.KOKORO_82M,
        license = "Apache-2.0",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.APPROXIMATED
        ),
        honestyNote = "Crystal-clear OpenCL FP16 streaming with speaker presets & speaking-rate control; no native <laugh>/<sigh> tokens."
    )

    val SHERPA_KOKORO_CPU = VoiceBackendCapabilityProfile(
        backendId = "kokoro_sherpa_cpu",
        displayName = "Kokoro-82M (Sherpa ONNX CPU)",
        architecture = TtsModelArchitecture.KOKORO_82M,
        license = "Apache-2.0",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.NATIVELY_SUPPORTED
        ),
        honestyNote = "Reliable CPU rollback fallback; supports custom IPA lexicon & speaking rate, but no native emotion conditioning."
    )

    val POCKET_TTS_CPU = VoiceBackendCapabilityProfile(
        backendId = "pocket_tts_int8",
        displayName = "Kyutai Pocket TTS 100M (INT8)",
        architecture = TtsModelArchitecture.POCKET_TTS,
        license = "CC-BY-4.0 / Apache-2.0",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.UNSUPPORTED
        ),
        honestyNote = "Zero-shot voice cloning from reference WAV; prosody follows text/punctuation cleanly but CPU first-audio is >1.5s on S24."
    )

    val SUPERTONIC_3_CPU = VoiceBackendCapabilityProfile(
        backendId = "supertonic_3_int8",
        displayName = "Supertonic 3 INT8",
        architecture = TtsModelArchitecture.SUPERTONIC_3,
        license = "OpenRAIL-M",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.EXPERIMENTALLY_SUPPORTED
        ),
        honestyNote = "Supports <laugh>/<sigh>/<breath> tokens natively, but sentence-level flow matching yields flat affect and >1.25s first-audio delay."
    )

    val CHATTERBOX_TURBO_CPU = VoiceBackendCapabilityProfile(
        backendId = "chatterbox_turbo_onnx",
        displayName = "Chatterbox Turbo (ONNX Android)",
        architecture = TtsModelArchitecture.CHATTERBOX_TURBO,
        license = "MIT",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.STREAMING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.EXPERIMENTALLY_SUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.UNSUPPORTED
        ),
        honestyNote = "ResembleAI Chatterbox Turbo (MIT) with native paralinguistic tokens ([laugh], [chuckle], [sigh], [gasp]) & clause pipelining; English-only, PyTorch PerTh watermarker unsupported on Android ONNX."
    )

    val KITTEN_V0_8_CPU = VoiceBackendCapabilityProfile(
        backendId = "kitten_v0_8_int8",
        displayName = "KittenTTS Nano v0.8 (INT8)",
        architecture = TtsModelArchitecture.KITTEN_V0_8,
        license = "Apache-2.0",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED
        ),
        honestyNote = "Compact 30 MB English fallback; weaker expressive range and lower pronunciation fidelity than Kokoro."
    )

    val ANDROID_SYSTEM_TTS = VoiceBackendCapabilityProfile(
        backendId = "android_system_tts",
        displayName = "Android System TTS",
        architecture = null,
        license = "OS / Device Vendor",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.APPROXIMATED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.NATIVELY_SUPPORTED
        ),
        honestyNote = "Multilingual device fallback (Tamil/Hindi); pitch & speech rate supported, native neural emotion unsupported."
    )

    val ELEVENLABS_CLOUD = VoiceBackendCapabilityProfile(
        backendId = "elevenlabs_cloud",
        displayName = "ElevenLabs Cloud TTS",
        architecture = null,
        license = "Commercial Cloud API (Optional)",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.APPROXIMATED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.NATIVELY_SUPPORTED
        ),
        honestyNote = "Optional user-configured remote API; requires explicit cloud credentials and network connectivity."
    )

    fun resolveForProfile(
        profile: KokoroVoiceProfile?,
        preferGpuKokoro: Boolean = true
    ): VoiceBackendCapabilityProfile = when (profile?.architecture) {
        TtsModelArchitecture.KOKORO_82M -> if (preferGpuKokoro) LITERT_KOKORO_GPU else SHERPA_KOKORO_CPU
        TtsModelArchitecture.CHATTERBOX_TURBO -> CHATTERBOX_TURBO_CPU
        TtsModelArchitecture.POCKET_TTS -> POCKET_TTS_CPU
        TtsModelArchitecture.SUPERTONIC_3 -> SUPERTONIC_3_CPU
        TtsModelArchitecture.KITTEN_V0_8 -> KITTEN_V0_8_CPU
        null -> LITERT_KOKORO_GPU
    }

    fun allBackends(): List<VoiceBackendCapabilityProfile> = listOf(
        LITERT_KOKORO_GPU,
        SHERPA_KOKORO_CPU,
        CHATTERBOX_TURBO_CPU,
        POCKET_TTS_CPU,
        SUPERTONIC_3_CPU,
        KITTEN_V0_8_CPU,
        ANDROID_SYSTEM_TTS,
        ELEVENLABS_CLOUD
    )
}
