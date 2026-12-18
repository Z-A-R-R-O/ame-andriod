package com.opendroid.ai.core.voice

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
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

    override val internalSilenceMs: Int
        get() = (configuredMinSilenceSec * 1000f).toInt()

    override fun configure(minSilenceDurationSec: Float, speechThreshold: Float) {
        synchronized(lock) {
            val clampedSilence = minSilenceDurationSec.coerceIn(0.22f, 1.50f)
            val clampedThreshold = speechThreshold.coerceIn(0.22f, 0.75f)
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
        const val DEFAULT_MIN_SILENCE_SEC = 0.42f
        const val DEFAULT_SPEECH_THRESHOLD = 0.36f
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
            val langMatches = modelId.architecture != SpeechModelArchitecture.WHISPER ||
                activeLanguageCode == normalizedLang
            if (isLoaded &&
                recognizer != null &&
                loadedModelId == modelId &&
                langMatches &&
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
            if (modelId.architecture == SpeechModelArchitecture.STREAMING_ZIPFORMER) {
                unloadLocked()
                return Result.failure(IllegalStateException("${modelId.displayName} uses OnlineRecognizer streaming path"))
            }
            if (modelId.architecture == SpeechModelArchitecture.WHISPER_GGML) {
                unloadLocked()
                return Result.failure(IllegalStateException("${modelId.displayName} uses whisper.cpp GGML backend"))
            }

            unloadLocked()
            val tStartNs = elapsedRealtimeNanos()
            return try {
                val dir = status.modelDir
                val modelConfig = when (modelId.architecture) {
                    SpeechModelArchitecture.WHISPER -> OfflineModelConfig(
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
                    SpeechModelArchitecture.OMNILINGUAL_CTC -> OfflineModelConfig(
                        omnilingual = OfflineOmnilingualAsrCtcModelConfig(
                            model = File(dir, modelId.encoderFileName).absolutePath
                        ),
                        tokens = File(dir, modelId.tokensFileName).absolutePath,
                        numThreads = clampedThreads,
                        debug = false,
                        provider = "cpu"
                    )
                    SpeechModelArchitecture.WHISPER_GGML,
                    SpeechModelArchitecture.STREAMING_ZIPFORMER ->
                        error("Unreachable")
                }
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
                Result.failure(IllegalStateException("Failed to initialize ASR model ${modelId.id}: ${t.message}", t))
            }
        }

    override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        return synchronized(lock) {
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
            val activeId = loadedModelId
            val stream = activeRec.createStream()
            try {
                if (activeId?.architecture == SpeechModelArchitecture.WHISPER) {
                    // Prevents truncation on token-dense scripts such as Tamil & Hindi (empirical 6 -> 32 tok/s).
                    stream.setOption("max_tokens_per_second", "32")
                    stream.setOption("max_context_tokens", "256")
                }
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

/**
 * Bundled real-time neural speech denoiser (GTCRN, ~523 KiB Apache-2.0/MIT) using Sherpa-ONNX.
 * Tested at 0.0897x RTF on Galaxy S24 (shift=256 samples @ 16 kHz).
 */
class SherpaOnlineSpeechDenoiser(
    private val context: Context
) : SpeechDenoiserPort {

    private val lock = Any()
    private var denoiser: OnlineSpeechDenoiser? = null
    private var frameShift: Int = BundledDenoiserSpec.FRAME_SHIFT_SAMPLES
    private var remainder = FloatArray(0)

    override fun prepare(): Result<Unit> = synchronized(lock) {
        if (denoiser != null) {
            remainder = FloatArray(0)
            denoiser?.reset()
            return Result.success(Unit)
        }
        val integrity = SpeechModelManager.validateBundledDenoiserAsset(context.assets)
        if (integrity is VadIntegrityResult.Invalid) {
            return Result.failure(IllegalStateException(integrity.reason))
        }
        return try {
            val instance = OnlineSpeechDenoiser(
                assetManager = context.assets,
                config = OnlineSpeechDenoiserConfig(
                    model = OfflineSpeechDenoiserModelConfig(
                        gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(
                            model = BundledDenoiserSpec.ASSET_PATH
                        ),
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                )
            )
            denoiser = instance
            frameShift = instance.frameShiftInSamples.coerceAtLeast(BundledDenoiserSpec.FRAME_SHIFT_SAMPLES)
            remainder = FloatArray(0)
            Result.success(Unit)
        } catch (t: Throwable) {
            releaseLocked()
            Result.failure(IllegalStateException("Failed to initialize GTCRN denoiser: ${t.message}", t))
        }
    }

    override fun processFrame(pcm16k: FloatArray): FloatArray = synchronized(lock) {
        val active = denoiser ?: return pcm16k
        if (pcm16k.isEmpty()) return pcm16k
        val combined = FloatArray(remainder.size + pcm16k.size)
        if (remainder.isNotEmpty()) System.arraycopy(remainder, 0, combined, 0, remainder.size)
        System.arraycopy(pcm16k, 0, combined, remainder.size, pcm16k.size)

        val chunks = mutableListOf<FloatArray>()
        var totalOut = 0
        var offset = 0
        while (offset + frameShift <= combined.size) {
            val block = combined.copyOfRange(offset, offset + frameShift)
            val cleaned = active.run(block, BundledDenoiserSpec.SAMPLE_RATE_HZ).samples
            if (cleaned.isNotEmpty()) {
                chunks += cleaned
                totalOut += cleaned.size
            }
            offset += frameShift
        }
        remainder = if (offset < combined.size) {
            combined.copyOfRange(offset, combined.size)
        } else {
            FloatArray(0)
        }
        if (totalOut == 0) return FloatArray(0)
        val merged = FloatArray(totalOut)
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, merged, pos, chunk.size)
            pos += chunk.size
        }
        return merged
    }

    override fun flush(): FloatArray = synchronized(lock) {
        val active = denoiser ?: return FloatArray(0)
        val parts = mutableListOf<FloatArray>()
        var total = 0
        if (remainder.isNotEmpty()) {
            val validLen = remainder.size
            // Pad ragged tail cleanly to exact GTCRN STFT frameShift before inference, then trim zero pad back.
            val padded = if (validLen < frameShift) {
                FloatArray(frameShift).also { System.arraycopy(remainder, 0, it, 0, validLen) }
            } else {
                remainder
            }
            val tail = active.run(padded, BundledDenoiserSpec.SAMPLE_RATE_HZ).samples
            if (tail.isNotEmpty()) {
                val trimmed = if (tail.size > validLen && validLen < frameShift) tail.copyOf(validLen) else tail
                parts += trimmed
                total += trimmed.size
            }
            remainder = FloatArray(0)
        }
        val flushed = active.flush().samples
        if (flushed.isNotEmpty()) {
            parts += flushed
            total += flushed.size
        }
        if (total == 0) return FloatArray(0)
        val out = FloatArray(total)
        var pos = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    override fun reset() {
        synchronized(lock) {
            remainder = FloatArray(0)
            denoiser?.reset()
        }
    }

    override fun release() = synchronized(lock) {
        releaseLocked()
    }

    private fun releaseLocked() {
        remainder = FloatArray(0)
        denoiser?.let { runCatching { it.release() } }
        denoiser = null
    }
}

/**
 * Real-time streaming English ASR companion backed by Apache-2.0 Sherpa-ONNX Zipformer INT8 (~70 MiB).
 * Emits word-by-word partial transcripts while the user speaks and releases automatically after idle timeout.
 */
class SherpaStreamingZipformerEngine(
    private val modelManager: SpeechModelManager,
    private val idleUnloadMs: Long = SherpaWhisperDecoder.DEFAULT_IDLE_UNLOAD_MS
) : StreamingPartialAsrPort {

    private val lock = Any()
    private val modelId = SpeechModelId.ZIPFORMER_STREAMING_EN
    private var recognizer: OnlineRecognizer? = null
    private var activeStream: OnlineStream? = null
    private var activeThreadCount: Int = 2
    private val idleHandler = runCatching { android.os.Looper.getMainLooper() }.getOrNull()?.let {
        android.os.Handler(it)
    }
    private val idleUnloadRunnable = Runnable { unload() }

    @Volatile
    override var isLoaded: Boolean = false
        private set

    override val isModelInstalled: Boolean
        get() = modelManager.validateInstalledModel(modelId) is SpeechModelAvailability.Installed

    override fun ensureLoaded(numThreads: Int): Result<Unit> = synchronized(lock) {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        val clamped = numThreads.coerceIn(2, 4)
        if (isLoaded && recognizer != null && activeThreadCount == clamped) {
            return Result.success(Unit)
        }
        val status = modelManager.validateInstalledModel(modelId)
        if (status !is SpeechModelAvailability.Installed) {
            unloadLocked()
            return Result.failure(IllegalStateException("${modelId.displayName} is not installed"))
        }
        unloadLocked()
        return try {
            val dir = status.modelDir
            recognizer = OnlineRecognizer(
                assetManager = null,
                config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = BundledVadSpec.SAMPLE_RATE_HZ,
                        featureDim = 80,
                        dither = 0.0f
                    ),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = File(dir, modelId.encoderFileName).absolutePath,
                            decoder = File(dir, modelId.decoderFileName).absolutePath,
                            joiner = File(dir, modelId.joinerFileName).absolutePath
                        ),
                        tokens = File(dir, modelId.tokensFileName).absolutePath,
                        numThreads = clamped,
                        debug = false,
                        provider = "cpu",
                        modelType = "zipformer2"
                    ),
                    enableEndpoint = false,
                    decodingMethod = "greedy_search"
                )
            )
            activeThreadCount = clamped
            isLoaded = true
            Result.success(Unit)
        } catch (t: Throwable) {
            unloadLocked()
            Result.failure(IllegalStateException("Failed to initialize Streaming Zipformer: ${t.message}", t))
        }
    }

    override fun startStream(): Boolean = synchronized(lock) {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        val rec = recognizer ?: return false
        releaseStreamLocked()
        activeStream = rec.createStream("")
        return activeStream != null
    }

    override fun acceptAudio(pcm16k: FloatArray): String? = synchronized(lock) {
        val rec = recognizer ?: return null
        val stream = activeStream ?: return null
        if (pcm16k.isEmpty()) return null
        stream.acceptWaveform(pcm16k, BundledVadSpec.SAMPLE_RATE_HZ)
        while (rec.isReady(stream)) {
            rec.decode(stream)
        }
        return rec.getResult(stream).text.trim().takeIf { it.isNotEmpty() }
    }

    override fun finishStream(): String = synchronized(lock) {
        val rec = recognizer ?: return ""
        val stream = activeStream ?: return ""
        return try {
            stream.inputFinished()
            while (rec.isReady(stream)) {
                rec.decode(stream)
            }
            rec.getResult(stream).text.trim()
        } catch (_: Throwable) {
            ""
        } finally {
            releaseStreamLocked()
            if (idleUnloadMs > 0L) {
                idleHandler?.postDelayed(idleUnloadRunnable, idleUnloadMs)
            }
        }
    }

    override fun resetStream() = synchronized(lock) {
        releaseStreamLocked()
    }

    override fun unload() {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        synchronized(lock) {
            unloadLocked()
        }
    }

    private fun releaseStreamLocked() {
        activeStream?.let { runCatching { it.release() } }
        activeStream = null
    }

    private fun unloadLocked() {
        releaseStreamLocked()
        isLoaded = false
        recognizer?.let { runCatching { it.release() } }
        recognizer = null
    }
}
