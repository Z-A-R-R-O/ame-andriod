package com.opendroid.ai.core.voice

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * On-device Silero VAD INT8 wrapper using the shared Sherpa-ONNX native runtime.
 */
class SherpaSileroVad(
    private val context: Context
) : VadPort {

    private val lock = Any()
    private var vad: Vad? = null
    private var configuredMinSilenceSec = DEFAULT_MIN_SILENCE_SEC
    private var configuredThreshold = DEFAULT_SPEECH_THRESHOLD

    @Volatile
    override var isInitialized: Boolean = false
        private set

    override fun configure(minSilenceDurationSec: Float, speechThreshold: Float) {
        synchronized(lock) {
            val clampedSilence = minSilenceDurationSec.coerceIn(0.32f, 1.50f)
            val clampedThreshold = speechThreshold.coerceIn(0.25f, 0.75f)
            if (kotlin.math.abs(configuredMinSilenceSec - clampedSilence) > 0.02f ||
                kotlin.math.abs(configuredThreshold - clampedThreshold) > 0.02f
            ) {
                configuredMinSilenceSec = clampedSilence
                configuredThreshold = clampedThreshold
                // Rebuild lazily on next initialize() if config changed across quality profiles.
                if (vad != null) {
                    releaseLocked()
                }
            }
        }
    }

    override fun initialize(): Result<Unit> = synchronized(lock) {
        if (isInitialized && vad != null) return Result.success(Unit)
        releaseLocked()

        val integrity = SpeechModelManager.validateBundledVadAsset(context.assets)
        if (integrity is VadIntegrityResult.Invalid) {
            return Result.failure(IllegalStateException(integrity.reason))
        }

        return try {
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = BundledVadSpec.ASSET_PATH,
                    threshold = configuredThreshold,
                    minSilenceDuration = configuredMinSilenceSec,
                    minSpeechDuration = 0.16f,
                    windowSize = BundledVadSpec.WINDOW_SIZE_SAMPLES,
                    maxSpeechDuration = 25.0f
                ),
                sampleRate = BundledVadSpec.SAMPLE_RATE_HZ,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            vad = Vad(context.assets, vadConfig)
            isInitialized = true
            Result.success(Unit)
        } catch (t: Throwable) {
            releaseLocked()
            Result.failure(IllegalStateException("Failed to initialize Silero VAD: ${t.message}", t))
        }
    }

    override fun acceptWaveform(samples: FloatArray) {
        synchronized(lock) {
            vad?.acceptWaveform(samples)
        }
    }

    override fun isSpeechDetected(): Boolean = synchronized(lock) {
        vad?.isSpeechDetected() ?: false
    }

    override fun flush() {
        synchronized(lock) {
            vad?.flush()
        }
    }

    override fun hasSegment(): Boolean = synchronized(lock) {
        val v = vad ?: return false
        !v.empty()
    }

    override fun popSegmentSamples(): FloatArray? = synchronized(lock) {
        val v = vad ?: return null
        if (v.empty()) return null
        val seg = v.front()
        v.pop()
        seg.samples
    }

    override fun reset() {
        synchronized(lock) {
            vad?.reset()
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        isInitialized = false
        vad?.let { runCatching { it.release() } }
        vad = null
    }

    companion object {
        const val DEFAULT_MIN_SILENCE_SEC = 0.55f
        const val DEFAULT_SPEECH_THRESHOLD = 0.42f
    }
}

/**
 * Lazy-loaded on-device Whisper INT8 decoder sharing Sherpa-ONNX JNI bindings with wake & VAD.
 */
class SherpaWhisperDecoder(
    private val modelManager: SpeechModelManager,
    private val elapsedRealtimeNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val idleUnloadMs: Long = DEFAULT_IDLE_UNLOAD_MS
) : OfflineWhisperDecoderPort {

    private val lock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var activeLanguageCode: String = ""
    private var activeThreadCount: Int = DEFAULT_WHISPER_THREADS
    private val idleHandler: android.os.Handler? =
        runCatching { android.os.Handler(android.os.Looper.getMainLooper()) }.getOrNull()
    private val idleUnloadRunnable = Runnable { unload() }

    @Volatile
    override var loadedModelId: SpeechModelId? = null
        private set

    @Volatile
    override var isLoaded: Boolean = false
        private set

    @Volatile
    override var lastLoadDurationMs: Long = 0L
        private set

    override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> =
        ensureLoaded(modelId, languageCode, DEFAULT_WHISPER_THREADS)

    override fun ensureLoaded(modelId: SpeechModelId, languageCode: String, numThreads: Int): Result<Unit> =
        synchronized(lock) {
            idleHandler?.removeCallbacks(idleUnloadRunnable)
            val normalizedLang = languageCode.trim().lowercase()
            val clampedThreads = numThreads.coerceIn(2, Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            if (isLoaded &&
                recognizer != null &&
                loadedModelId == modelId &&
                activeLanguageCode == normalizedLang &&
                activeThreadCount == clampedThreads
            ) {
                return Result.success(Unit)
            }

            val status = modelManager.validateInstalledModel(modelId)
            if (status !is SpeechModelAvailability.Installed) {
                unloadLocked()
                val reason = when (status) {
                    SpeechModelAvailability.NotInstalled -> "${modelId.displayName} is not downloaded"
                    is SpeechModelAvailability.Corrupted -> status.reason
                    is SpeechModelAvailability.Installed -> ""
                }
                return Result.failure(IllegalStateException(reason))
            }

            unloadLocked()
            val tStartNs = elapsedRealtimeNanos()
            return try {
                val dir = status.modelDir
                val modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = File(dir, modelId.encoderFileName).absolutePath,
                        decoder = File(dir, modelId.decoderFileName).absolutePath,
                        language = normalizedLang,
                        task = "transcribe",
                        tailPaddings = 1200
                    ),
                    tokens = File(dir, modelId.tokensFileName).absolutePath,
                    numThreads = clampedThreads,
                    debug = false,
                    provider = "cpu"
                )
                val recConfig = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = BundledVadSpec.SAMPLE_RATE_HZ,
                        featureDim = 80,
                        dither = 0.0f
                    ),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search",
                    maxActivePaths = 4
                )
                recognizer = OfflineRecognizer(null, recConfig)
                loadedModelId = modelId
                activeLanguageCode = normalizedLang
                activeThreadCount = clampedThreads
                isLoaded = true
                lastLoadDurationMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
                Result.success(Unit)
            } catch (t: Throwable) {
                unloadLocked()
                Result.failure(IllegalStateException("Failed to initialize Whisper model ${modelId.id}: ${t.message}", t))
            }
        }

    override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> = synchronized(lock) {
        val activeRec = recognizer
            ?: return Result.failure(IllegalStateException("Offline Whisper decoder is not loaded"))
        if (pcm16k.isEmpty()) {
            return Result.success(
                SpeechTranscriptResult(
                    text = "",
                    detectedLanguage = languageCode,
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                    inferenceMs = 0L,
                    audioDurationMs = 0L
                )
            )
        }

        val tStartNs = elapsedRealtimeNanos()
        val padded = FloatArray(pcm16k.size + EDGE_PADDING_SAMPLES * 2)
        System.arraycopy(pcm16k, 0, padded, EDGE_PADDING_SAMPLES, pcm16k.size)
        val stream = activeRec.createStream()
        return try {
            // Prevents truncation on token-dense scripts such as Tamil & Hindi (empirical 6 -> 32 tok/s).
            stream.setOption("max_tokens_per_second", "32")
            stream.setOption("max_context_tokens", "256")
            stream.acceptWaveform(padded, BundledVadSpec.SAMPLE_RATE_HZ)
            activeRec.decode(stream)
            val res = activeRec.getResult(stream)
            val infMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
            val audioMs = (pcm16k.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ
            if (idleUnloadMs > 0L) {
                idleHandler?.postDelayed(idleUnloadRunnable, idleUnloadMs)
            }
            Result.success(
                SpeechTranscriptResult(
                    text = res.text.trim(),
                    detectedLanguage = res.lang.trim().ifEmpty { languageCode },
                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                    inferenceMs = infMs,
                    audioDurationMs = audioMs
                )
            )
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("Offline Whisper decode failure: ${t.message}", t))
        } finally {
            runCatching { stream.release() }
        }
    }

    override fun unload() {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        synchronized(lock) {
            unloadLocked()
        }
    }

    private fun unloadLocked() {
        isLoaded = false
        loadedModelId = null
        activeLanguageCode = ""
        activeThreadCount = DEFAULT_WHISPER_THREADS
        recognizer?.let { runCatching { it.release() } }
        recognizer = null
    }

    companion object {
        const val DEFAULT_WHISPER_THREADS = 4
        const val DEFAULT_IDLE_UNLOAD_MS = 90_000L
        private const val EDGE_PADDING_SAMPLES = 2560 // 160 ms leading & trailing guard @ 16 kHz
    }
}
