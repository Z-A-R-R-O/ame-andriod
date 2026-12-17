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
    VERIFIED_EXTENSION("Verified Extension"),
    ASSET_BASED("Asset-Based"),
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

    val WHITE_ALIVE_HYBRID = VoiceBackendCapabilityProfile(
        backendId = "white_alive_hybrid",
        displayName = "Ame White · ALIVE Hybrid",
        architecture = TtsModelArchitecture.KOKORO_82M,
        license = "Apache-2.0 / Curated Local Assets",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.ASSET_BASED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.ASSET_BASED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.ASSET_BASED,
            VoiceCapability.BREATHING to CapabilitySupport.ASSET_BASED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.VERIFIED_EXTENSION,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.VERIFIED_EXTENSION,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.STREAMING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.APPROXIMATED
        ),
        honestyNote = "GPU-accelerated Kokoro White paired with curated offline White vocalization assets (laughter/chuckles/giggles/sighs/gasps/aww), calibrated speaking rate, and natural pauses on one continuous 24 kHz AudioTrack. Arbitrary pitch shifting remains unsupported."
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

    val OMNIVOICE_ADAPTIVE = VoiceBackendCapabilityProfile(
        backendId = "omnivoice_adaptive_vulkan",
        displayName = "OmniVoice Adaptive (Vulkan GPU)",
        architecture = TtsModelArchitecture.OMNIVOICE_GGUF,
        license = "Runtime MIT / Code Apache-2.0 / Pretrained Weights CC-BY-NC",
        capabilities = mapOf(
            VoiceCapability.NATURAL_SPEECH to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_LAUGHTER to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_GIGGLES to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATIVE_SIGHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.BREATHING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.SPEAKER_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.EMOTION_CONDITIONING to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.NATURAL_LANGUAGE_VOCAL_DIRECTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.PHONEME_INPUT to CapabilitySupport.UNSUPPORTED,
            VoiceCapability.PHONEME_DURATION_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.PITCH_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.SPEAKING_RATE_CONTROL to CapabilitySupport.APPROXIMATED,
            VoiceCapability.STREAMING to CapabilitySupport.VERIFIED_EXTENSION,
            VoiceCapability.CANCELLATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.OFFLINE_EXECUTION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.HARDWARE_ACCELERATION to CapabilitySupport.NATIVELY_SUPPORTED,
            VoiceCapability.MULTILINGUAL_SYNTHESIS to CapabilitySupport.APPROXIMATED
        ),
        honestyNote = "On-device Q8_0 Vulkan MaskGIT with native [laughter], [sigh], and surprise cues, cached .rvq speaker identity, clause-level AudioTrack pipelining, and automatic GPU Kokoro fallback. CMUdict bracket phonemes are unsupported and sanitized safely."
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
        preferGpuKokoro: Boolean = true,
        hybridExpressionsEnabled: Boolean = true,
        useOmniVoice: Boolean = false
    ): VoiceBackendCapabilityProfile = when {
        useOmniVoice -> OMNIVOICE_ADAPTIVE
        profile?.architecture == TtsModelArchitecture.KOKORO_82M || profile == null -> when {
            hybridExpressionsEnabled && preferGpuKokoro -> WHITE_ALIVE_HYBRID
            preferGpuKokoro -> LITERT_KOKORO_GPU
            else -> SHERPA_KOKORO_CPU
        }
        else -> LITERT_KOKORO_GPU
    }

    fun allBackends(): List<VoiceBackendCapabilityProfile> = listOf(
        OMNIVOICE_ADAPTIVE,
        WHITE_ALIVE_HYBRID,
        LITERT_KOKORO_GPU,
        SHERPA_KOKORO_CPU,
        ANDROID_SYSTEM_TTS,
        ELEVENLABS_CLOUD
    )
}
