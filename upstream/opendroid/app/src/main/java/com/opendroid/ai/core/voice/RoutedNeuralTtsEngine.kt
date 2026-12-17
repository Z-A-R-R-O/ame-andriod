package com.opendroid.ai.core.voice

import android.os.Build
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Coordinates neural TTS execution between the LiteRT-LM hardware-accelerated Kokoro-82M engine
 * (GPU FP16 via OpenCL / CPU XNNPACK) and the preserved Sherpa-ONNX CPU backend (rollback fallback
 * and KittenTTS Nano v0.8 fast presets).
 *
 * Ensures only one native neural TTS runtime stays resident at a time and automatically falls
 * back to Sherpa-ONNX Kokoro CPU on Android < 9 (API < 28), missing LiteRT models, or GPU failure.
 */
class RoutedNeuralTtsEngine(
    private val liteRtEngine: MediaPipeKokoroTtsEngine,
    private val sherpaEngine: SherpaKokoroTtsEngine,
    configFlow: Flow<LLMConfig>? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val chatterboxEngine: ChatterboxTurboTtsEngine? = null
) : OfflineKokoroTtsPort {

    @Volatile
    private var backendMode: KokoroBackendMode = KokoroBackendMode.AUTO

    @Volatile
    private var activeDelegate: OfflineKokoroTtsPort? = null

    init {
        if (configFlow != null) {
            scope.launch {
                configFlow.collect { cfg ->
                    backendMode = cfg.kokoroBackendMode
                }
            }
        }
    }

    override val isLoaded: Boolean
        get() = liteRtEngine.isLoaded || sherpaEngine.isLoaded

    override val lastLoadDurationMs: Long
        get() = activeDelegate?.lastLoadDurationMs
            ?: maxOf(liteRtEngine.lastLoadDurationMs, sherpaEngine.lastLoadDurationMs)

    override val sampleRateHz: Int
        get() = activeDelegate?.sampleRateHz ?: liteRtEngine.sampleRateHz

    fun setBackendModeForTesting(mode: KokoroBackendMode) {
        backendMode = mode
    }

    override fun isModelAvailable(): Boolean =
        liteRtEngine.isModelAvailable() ||
            sherpaEngine.isModelAvailable() ||
            (chatterboxEngine?.isModelAvailable() == true)

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean =
        when (architecture) {
            TtsModelArchitecture.CHATTERBOX_TURBO ->
                chatterboxEngine?.isArchitectureAvailable(architecture) == true
            TtsModelArchitecture.KITTEN_V0_8,
            TtsModelArchitecture.SUPERTONIC_3,
            TtsModelArchitecture.POCKET_TTS -> sherpaEngine.isArchitectureAvailable(architecture)
            TtsModelArchitecture.KOKORO_82M ->
                liteRtEngine.isModelAvailable() || sherpaEngine.isArchitectureAvailable(architecture)
        }

    override fun warmUp(architecture: TtsModelArchitecture) {
        when (architecture) {
            TtsModelArchitecture.CHATTERBOX_TURBO -> {
                if (liteRtEngine.isLoaded) liteRtEngine.unload()
                if (sherpaEngine.isLoaded) sherpaEngine.unload()
                chatterboxEngine?.warmUp(architecture)
            }
            TtsModelArchitecture.KITTEN_V0_8,
            TtsModelArchitecture.SUPERTONIC_3,
            TtsModelArchitecture.POCKET_TTS -> {
                if (liteRtEngine.isLoaded) liteRtEngine.unload()
                if (chatterboxEngine?.isLoaded == true) chatterboxEngine.unload()
                sherpaEngine.warmUp(architecture)
            }
            TtsModelArchitecture.KOKORO_82M -> {
                if (chatterboxEngine?.isLoaded == true) chatterboxEngine.unload()
                when (selectKokoroRoute()) {
                    Route.LITERT_GPU, Route.LITERT_CPU -> {
                        if (sherpaEngine.isLoaded) sherpaEngine.unload()
                        liteRtEngine.warmUp(architecture)
                    }
                    Route.SHERPA_CPU -> {
                        if (liteRtEngine.isLoaded) liteRtEngine.unload()
                        sherpaEngine.warmUp(architecture)
                    }
                    Route.NONE -> Unit
                }
            }
        }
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
        if (profile.architecture == TtsModelArchitecture.CHATTERBOX_TURBO) {
            val cb = chatterboxEngine ?: return null
            if (!cb.isArchitectureAvailable(TtsModelArchitecture.CHATTERBOX_TURBO)) return null
            switchDelegateTo(cb)
            return cb.openStreamingSessionForProfile(
                profile = profile,
                speed = speed,
                onPlaybackStarted = onPlaybackStarted,
                onCompleted = onCompleted
            )
        }

        if (profile.architecture == TtsModelArchitecture.KITTEN_V0_8 ||
            profile.architecture == TtsModelArchitecture.SUPERTONIC_3 ||
            profile.architecture == TtsModelArchitecture.POCKET_TTS
        ) {
            switchDelegateTo(sherpaEngine)
            return sherpaEngine.openStreamingSessionForProfile(
                profile = profile,
                speed = speed,
                onPlaybackStarted = onPlaybackStarted,
                onCompleted = onCompleted
            )
        }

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

    override fun stop() {
        liteRtEngine.stop()
        sherpaEngine.stop()
        chatterboxEngine?.stop()
    }

    override fun unload() {
        activeDelegate = null
        liteRtEngine.unload()
        sherpaEngine.unload()
        chatterboxEngine?.unload()
    }

    override fun onTrimMemory(level: Int) {
        liteRtEngine.onTrimMemory(level)
        chatterboxEngine?.onTrimMemory(level)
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
        val gpuReady = apiSupportsMediaPipe && liteRtEngine.isBackendAvailable(preferGpu = true)
        val cpuLiteRtReady = apiSupportsMediaPipe && liteRtEngine.isBackendAvailable(preferGpu = false)
        val sherpaReady = sherpaEngine.isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)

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
