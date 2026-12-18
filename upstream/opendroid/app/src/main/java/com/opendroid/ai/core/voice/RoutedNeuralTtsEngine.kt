package com.opendroid.ai.core.voice

import android.os.Build
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Coordinates neural TTS execution across:
 * 1. **OmniVoice Adaptive** (Vulkan GPU GGUF + cached `.rvq` identity + native nonverbal cues)
 * 2. **LiteRT-LM Kokoro-82M** (OpenCL GPU FP16 / CPU XNNPACK — Ame White)
 * 3. **Sherpa-ONNX Kokoro CPU** (permanent offline rollback fallback)
 *
 * Ensures at most ONE native GPU/neural TTS runtime stays resident at a time and executes any
 * thermal or memory fallback strictly at response boundaries (never mid-utterance).
 */
class RoutedNeuralTtsEngine(
    private val liteRtEngine: MediaPipeKokoroTtsEngine,
    private val sherpaEngine: SherpaKokoroTtsEngine,
    configFlow: Flow<LLMConfig>? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val omniVoiceEngine: OmniVoiceTtsEngine? = null
) : OfflineKokoroTtsPort {

    @Volatile
    private var backendMode: KokoroBackendMode = KokoroBackendMode.AUTO

    @Volatile
    private var voiceOutputProvider: VoiceOutputProvider = VoiceOutputProvider.AUTO

    @Volatile
    private var activeDelegate: OfflineKokoroTtsPort? = null

    init {
        if (configFlow != null) {
            scope.launch {
                configFlow.collect { cfg ->
                    backendMode = cfg.kokoroBackendMode
                    voiceOutputProvider = cfg.voiceOutputProvider
                    omniVoiceEngine?.configurePreferences(
                        identityId = cfg.omniVoiceIdentityId,
                        generationMode = cfg.omniVoiceGenerationMode,
                        thermalAutoAdapt = cfg.omniVoiceThermalAutoAdapt,
                        predictivePrewarm = cfg.omniVoicePredictivePrewarm
                    )
                }
            }
        }
    }

    override val isLoaded: Boolean
        get() = (omniVoiceEngine?.isLoaded == true) || liteRtEngine.isLoaded || sherpaEngine.isLoaded

    override val lastLoadDurationMs: Long
        get() = activeDelegate?.lastLoadDurationMs
            ?: maxOf(omniVoiceEngine?.lastLoadDurationMs ?: 0L, maxOf(liteRtEngine.lastLoadDurationMs, sherpaEngine.lastLoadDurationMs))

    override val sampleRateHz: Int
        get() = activeDelegate?.sampleRateHz ?: liteRtEngine.sampleRateHz

    fun setBackendModeForTesting(mode: KokoroBackendMode) {
        backendMode = mode
    }

    override fun isOmniVoiceReadyForTurn(config: LLMConfig?): Boolean {
        val ov = omniVoiceEngine ?: return false
        val provider = config?.voiceOutputProvider ?: voiceOutputProvider
        if (provider != VoiceOutputProvider.AUTO && provider != VoiceOutputProvider.OMNIVOICE_ADAPTIVE) {
            return false
        }
        return ov.isModelAvailable() && !ov.shouldYieldToKokoroAtTurnStart()
    }

    override fun omniVoiceDiagnostics(): String =
        omniVoiceEngine?.currentDiagnosticsSummary() ?: "OmniVoice unconfigured"

    override fun isModelAvailable(): Boolean =
        (omniVoiceEngine?.isModelAvailable() == true) ||
            liteRtEngine.isModelAvailable() ||
            sherpaEngine.isModelAvailable()

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean = when (architecture) {
        TtsModelArchitecture.OMNIVOICE_GGUF -> omniVoiceEngine?.isModelAvailable() == true
        TtsModelArchitecture.KOKORO_82M ->
            liteRtEngine.isModelAvailable() || sherpaEngine.isArchitectureAvailable(architecture)
    }

    override fun warmUp(architecture: TtsModelArchitecture) {
        if (architecture == TtsModelArchitecture.OMNIVOICE_GGUF) {
            val ov = omniVoiceEngine
            if (ov != null &&
                ov.isModelAvailable() &&
                !ov.isHardThermalSafetyBlocked() &&
                !ov.shouldYieldToKokoroAtTurnStart()
            ) {
                if (liteRtEngine.isLoaded) liteRtEngine.unload()
                if (sherpaEngine.isLoaded) sherpaEngine.unload()
                ov.warmUp(TtsModelArchitecture.OMNIVOICE_GGUF)
                return
            }
            // Thermal yield/block or unavailable: fall through to prewarm Kokoro so fallback starts hot.
        }
        when (selectKokoroRoute()) {
            Route.LITERT_GPU, Route.LITERT_CPU -> {
                if (omniVoiceEngine?.isLoaded == true) omniVoiceEngine.unload()
                if (sherpaEngine.isLoaded) sherpaEngine.unload()
                liteRtEngine.warmUp(TtsModelArchitecture.KOKORO_82M)
            }
            Route.SHERPA_CPU -> {
                if (omniVoiceEngine?.isLoaded == true) omniVoiceEngine.unload()
                if (liteRtEngine.isLoaded) liteRtEngine.unload()
                sherpaEngine.warmUp(TtsModelArchitecture.KOKORO_82M)
            }
            Route.NONE -> Unit
        }
    }

    override fun warmUpSmart(outputProvider: VoiceOutputProvider) {
        val ov = omniVoiceEngine
        val shouldWarmOmni = (outputProvider == VoiceOutputProvider.AUTO ||
            outputProvider == VoiceOutputProvider.OMNIVOICE_ADAPTIVE) &&
            ov != null &&
            ov.isModelAvailable() &&
            !ov.isHardThermalSafetyBlocked() &&
            !ov.shouldYieldToKokoroAtTurnStart()
        warmUp(
            if (shouldWarmOmni) TtsModelArchitecture.OMNIVOICE_GGUF
            else TtsModelArchitecture.KOKORO_82M
        )
    }

    override fun openOmniVoiceTurnSession(
        identityId: String,
        speed: Float,
        explicitMode: OmniVoiceGenerationMode?,
        preferLowLatency: Boolean,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        val ov = omniVoiceEngine ?: return null
        if (!ov.isModelAvailable()) return null
        // Hard thermal/RAM safety blocks ALL OmniVoice sessions, including explicit modes and Audition Studio.
        if (ov.isHardThermalSafetyBlocked()) return null
        if (explicitMode == null && ov.shouldYieldToKokoroAtTurnStart()) {
            return null
        }
        switchDelegateTo(ov)
        return ov.openStreamingSessionWithIdentity(
            identityId = identityId,
            speed = speed,
            explicitAuditionMode = explicitMode,
            preferLowLatency = preferLowLatency,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
    }

    override fun openStreamingSession(
        speakerId: Int,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        val profile = KokoroVoiceProfile.entries.firstOrNull { it.speakerId == speakerId }
            ?: KokoroVoiceProfile.AME_WHITE
        return openStreamingSessionForProfile(profile, speed, onPlaybackStarted, onCompleted)
    }

    override fun openStreamingSessionForProfile(
        profile: KokoroVoiceProfile,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        if (profile.architecture != TtsModelArchitecture.KOKORO_82M) return null

        val route = selectKokoroRoute()
        if (route == Route.LITERT_GPU) {
            switchDelegateTo(liteRtEngine)
            val session = liteRtEngine.openSessionForBackend(
                profile = profile,
                speed = speed,
                preferGpu = true,
                onPlaybackStarted = onPlaybackStarted,
                onCompleted = onCompleted
            )
            if (session != null) return session
        }
        if (route == Route.LITERT_GPU || route == Route.LITERT_CPU) {
            if (liteRtEngine.isBackendAvailable(preferGpu = false)) {
                switchDelegateTo(liteRtEngine)
                val session = liteRtEngine.openSessionForBackend(
                    profile = profile,
                    speed = speed,
                    preferGpu = false,
                    onPlaybackStarted = onPlaybackStarted,
                    onCompleted = onCompleted
                )
                if (session != null) return session
            }
        }
        if (sherpaEngine.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)) {
            switchDelegateTo(sherpaEngine)
            return sherpaEngine.openStreamingSessionForProfile(
                profile = profile,
                speed = speed,
                onPlaybackStarted = onPlaybackStarted,
                onCompleted = onCompleted
            )
        }
        return null
    }

    override fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val profile = KokoroVoiceProfile.entries.firstOrNull { it.speakerId == speakerId }
            ?: KokoroVoiceProfile.AME_WHITE
        return speakStreamingForProfile(text, profile, speed, onCompleted)
    }

    override fun speakStreamingForProfile(
        text: String,
        profile: KokoroVoiceProfile,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val session = openStreamingSessionForProfile(profile, speed, null, onCompleted) ?: return false
        val clauses = SherpaKokoroTtsEngine.splitIntoSpokenSentences(text)
        if (clauses.isEmpty()) {
            session.abort()
            return false
        }
        clauses.forEach(session::enqueueClause)
        session.finish()
        return true
    }

    override fun pausePlayback(): Boolean {
        val delegate = activeDelegate ?: omniVoiceEngine ?: liteRtEngine
        return delegate.pausePlayback()
    }

    override fun resumePlayback(): Boolean {
        val delegate = activeDelegate ?: omniVoiceEngine ?: liteRtEngine
        return delegate.resumePlayback()
    }

    override fun setTransientDucking(ducked: Boolean) {
        activeDelegate?.setTransientDucking(ducked)
            ?: omniVoiceEngine?.setTransientDucking(ducked)
        liteRtEngine.setTransientDucking(ducked)
    }

    override fun stop() {
        omniVoiceEngine?.stop()
        liteRtEngine.stop()
        sherpaEngine.stop()
    }

    override fun unload() {
        activeDelegate = null
        omniVoiceEngine?.unload()
        liteRtEngine.unload()
        sherpaEngine.unload()
    }

    override fun onTrimMemory(level: Int) {
        omniVoiceEngine?.onTrimMemory(level)
        liteRtEngine.onTrimMemory(level)
    }

    private fun switchDelegateTo(target: OfflineKokoroTtsPort) {
        val prev = activeDelegate
        if (prev != null && prev !== target) {
            prev.unload()
        }
        activeDelegate = target
    }

    private enum class Route {
        LITERT_GPU,
        LITERT_CPU,
        SHERPA_CPU,
        NONE
    }

    private fun selectKokoroRoute(): Route {
        val apiSupportsMediaPipe = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val gpuEmergency = omniVoiceEngine?.isGpuThermalEmergency() == true
        val gpuReady = !gpuEmergency && apiSupportsMediaPipe && liteRtEngine.isBackendAvailable(preferGpu = true)
        val cpuLiteRtReady = apiSupportsMediaPipe && liteRtEngine.isBackendAvailable(preferGpu = false)
        val sherpaReady = sherpaEngine.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)

        if (gpuEmergency) {
            return when {
                sherpaReady -> Route.SHERPA_CPU
                cpuLiteRtReady -> Route.LITERT_CPU
                else -> Route.NONE
            }
        }

        return when (backendMode) {
            KokoroBackendMode.SHERPA_CPU -> when {
                sherpaReady -> Route.SHERPA_CPU
                gpuReady -> Route.LITERT_GPU
                cpuLiteRtReady -> Route.LITERT_CPU
                else -> Route.NONE
            }
            KokoroBackendMode.LITERT_CPU -> when {
                cpuLiteRtReady -> Route.LITERT_CPU
                sherpaReady -> Route.SHERPA_CPU
                gpuReady -> Route.LITERT_GPU
                else -> Route.NONE
            }
            KokoroBackendMode.LITERT_GPU, KokoroBackendMode.AUTO -> when {
                gpuReady -> Route.LITERT_GPU
                cpuLiteRtReady -> Route.LITERT_CPU
                sherpaReady -> Route.SHERPA_CPU
                else -> Route.NONE
            }
        }
    }
}
