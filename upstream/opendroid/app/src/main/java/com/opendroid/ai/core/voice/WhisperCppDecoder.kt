package com.opendroid.ai.core.voice

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * JNI bridge to vendored ggml-org/whisper.cpp (MIT) compiled statically against ggml-base,
 * ggml-cpu (ARMv8.2-A dotprod/i8mm/fp16), and ggml-vulkan in `libame_whisper_jni.so`.
 */
object WhisperCppNativeBridge {
    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var nativeLoadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("ame_whisper_jni")
            isNativeLoaded = true
        } catch (t: Throwable) {
            isNativeLoaded = false
            nativeLoadError = t.message ?: t::class.java.simpleName
        }
    }

    external fun nativeLoadModel(
        modelPath: String,
        useGpu: Boolean,
        flashAttn: Boolean
    ): Long

    external fun nativeTranscribe(
        handle: Long,
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?,
        numThreads: Int,
        singleSegment: Boolean
    ): String

    external fun nativeAbort(handle: Long)

    external fun nativeGetBackendInfo(handle: Long): String

    external fun nativeFreeModel(handle: Long)
}

/**
 * Real offline Whisper.cpp GGML decoder implementing [OfflineWhisperDecoderPort] for quantized
 * Whisper models such as `ggml-large-v3-turbo-q5_0.bin` and `ggml-small-q5_1.bin`.
 */
class WhisperCppDecoder(
    private val modelManager: SpeechModelManager,
    private val preferGpu: Boolean = false,
    private val flashAttn: Boolean = true,
    private val elapsedRealtimeNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val idleUnloadMs: Long = SherpaWhisperDecoder.DEFAULT_IDLE_UNLOAD_MS
) : OfflineWhisperDecoderPort {

    private val lock = Any()
    private var nativeHandle: Long = 0L
    private var activeThreadCount: Int = DEFAULT_THREADS
    private var activeGpuState: Boolean = false
    private val idleHandler: Handler? = runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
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

    @Volatile
    override var activeBackendDetail: String = ""
        private set

    @Volatile
    var lastEncodeMs: Long = 0L
        private set

    @Volatile
    var lastDecodeOnlyMs: Long = 0L
        private set

    override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> =
        ensureLoaded(modelId, languageCode, DEFAULT_THREADS)

    override fun ensureLoaded(
        modelId: SpeechModelId,
        languageCode: String,
        numThreads: Int
    ): Result<Unit> = synchronized(lock) {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        if (!WhisperCppNativeBridge.isNativeLoaded) {
            return Result.failure(
                IllegalStateException(
                    "Native whisper.cpp runtime unavailable: ${WhisperCppNativeBridge.nativeLoadError ?: "load error"}"
                )
            )
        }
        if (modelId.architecture != SpeechModelArchitecture.WHISPER_GGML) {
            return Result.failure(IllegalStateException("${modelId.displayName} is not a GGML model"))
        }
        val clampedThreads = numThreads.coerceIn(2, Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
        if (isLoaded && nativeHandle != 0L && loadedModelId == modelId && activeGpuState == preferGpu) {
            activeThreadCount = clampedThreads
            return Result.success(Unit)
        }

        val status = modelManager.validateInstalledModel(modelId)
        if (status !is SpeechModelAvailability.Installed) {
            unloadLocked()
            val msg = when (status) {
                SpeechModelAvailability.NotInstalled -> "${modelId.displayName} is not downloaded"
                is SpeechModelAvailability.Corrupted -> status.reason
                is SpeechModelAvailability.Installed -> ""
            }
            return Result.failure(IllegalStateException(msg))
        }

        unloadLocked()
        val modelFile = File(status.modelDir, modelId.encoderFileName)
        val tStartNs = elapsedRealtimeNanos()

        var handle = WhisperCppNativeBridge.nativeLoadModel(
            modelPath = modelFile.absolutePath,
            useGpu = preferGpu,
            flashAttn = flashAttn
        )
        if (handle == 0L && preferGpu) {
            // Cleanly fall back to CPU NEON if Vulkan initialization fails on device.
            handle = WhisperCppNativeBridge.nativeLoadModel(
                modelPath = modelFile.absolutePath,
                useGpu = false,
                flashAttn = flashAttn
            )
        }
        if (handle == 0L) {
            return Result.failure(IllegalStateException("Failed to load GGML model ${modelFile.name}"))
        }

        nativeHandle = handle
        loadedModelId = modelId
        activeThreadCount = clampedThreads
        activeGpuState = preferGpu
        isLoaded = true
        activeBackendDetail = "whisper.cpp (${WhisperCppNativeBridge.nativeGetBackendInfo(handle)})"
        lastLoadDurationMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
        return Result.success(Unit)
    }

    override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> =
        decode(pcm16k, languageCode, initialPrompt = null)

    override fun decode(
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?
    ): Result<SpeechTranscriptResult> {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        return synchronized(lock) {
            val handle = nativeHandle
            if (!isLoaded || handle == 0L) {
                return Result.failure(IllegalStateException("Whisper.cpp GGML model is not loaded"))
            }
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
            val normalizedLang = normalizeLanguageCode(languageCode)
            val packed = WhisperCppNativeBridge.nativeTranscribe(
                handle = handle,
                pcm16k = pcm16k,
                languageCode = normalizedLang,
                initialPrompt = initialPrompt,
                numThreads = activeThreadCount,
                singleSegment = pcm16k.size <= SINGLE_SEGMENT_MAX_SAMPLES
            )
            val totalMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
            val audioMs = (pcm16k.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ

            val parts = packed.split(SEP, limit = 6)
            when (parts.firstOrNull()) {
                "OK" -> {
                    val detectedLang = parts.getOrNull(1).orEmpty().ifBlank { normalizedLang }
                    lastEncodeMs = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    lastDecodeOnlyMs = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                    val backend = parts.getOrNull(4).orEmpty()
                    if (backend.isNotBlank()) {
                        activeBackendDetail = "whisper.cpp ($backend)"
                    }
                    val text = parts.getOrNull(5).orEmpty().trim()
                    if (idleUnloadMs > 0L) {
                        idleHandler?.postDelayed(idleUnloadRunnable, idleUnloadMs)
                    }
                    Result.success(
                        SpeechTranscriptResult(
                            text = text,
                            detectedLanguage = detectedLang,
                            backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                            inferenceMs = totalMs,
                            audioDurationMs = audioMs
                        )
                    )
                }
                "ABORTED" -> Result.failure(IllegalStateException("Speech decoding aborted"))
                else -> Result.failure(
                    IllegalStateException(parts.getOrNull(1)?.ifBlank { null } ?: "Whisper.cpp transcription failed")
                )
            }
        }
    }

    override fun abortDecode() {
        val handle = nativeHandle
        if (handle != 0L) {
            WhisperCppNativeBridge.nativeAbort(handle)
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
        activeBackendDetail = ""
        val handle = nativeHandle
        nativeHandle = 0L
        if (handle != 0L) {
            runCatching { WhisperCppNativeBridge.nativeFreeModel(handle) }
        }
    }

    companion object {
        private const val SEP = '\u001F'
        const val DEFAULT_THREADS = 4
        private const val SINGLE_SEGMENT_MAX_SAMPLES = BundledVadSpec.SAMPLE_RATE_HZ * 12

        internal fun normalizeLanguageCode(code: String): String {
            val trimmed = code.trim().lowercase()
            return when {
                trimmed.isEmpty() || trimmed == "auto" || trimmed == "ta-en" -> ""
                else -> trimmed
            }
        }
    }
}

/**
 * Delegates [SpeechModelArchitecture.WHISPER_GGML] models to [WhisperCppDecoder] while keeping
 * existing Sherpa-ONNX models (`WHISPER`, `OMNILINGUAL_CTC`) on [SherpaWhisperDecoder], unloading
 * the inactive native runtime whenever switching architectures so RAM stays bounded.
 */
class RoutedOfflineWhisperDecoder(
    private val sherpaDecoder: OfflineWhisperDecoderPort,
    private val whisperCppDecoder: OfflineWhisperDecoderPort
) : OfflineWhisperDecoderPort {

    private val lock = Any()
    @Volatile
    private var activeDelegate: OfflineWhisperDecoderPort? = null

    override val isLoaded: Boolean
        get() = activeDelegate?.isLoaded == true

    override val loadedModelId: SpeechModelId?
        get() = activeDelegate?.loadedModelId

    override val lastLoadDurationMs: Long
        get() = activeDelegate?.lastLoadDurationMs ?: 0L

    override val activeBackendDetail: String
        get() = activeDelegate?.activeBackendDetail.orEmpty()

    override fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit> =
        ensureLoaded(modelId, languageCode, SherpaWhisperDecoder.DEFAULT_WHISPER_THREADS)

    override fun ensureLoaded(
        modelId: SpeechModelId,
        languageCode: String,
        numThreads: Int
    ): Result<Unit> = synchronized(lock) {
        val target = if (modelId.architecture == SpeechModelArchitecture.WHISPER_GGML) {
            whisperCppDecoder
        } else {
            sherpaDecoder
        }
        val other = if (target === whisperCppDecoder) sherpaDecoder else whisperCppDecoder
        if (other.isLoaded) {
            other.unload()
        }
        val res = target.ensureLoaded(modelId, languageCode, numThreads)
        activeDelegate = if (res.isSuccess) target else null
        res
    }

    override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> =
        decode(pcm16k, languageCode, null)

    override fun decode(
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?
    ): Result<SpeechTranscriptResult> {
        val delegate = activeDelegate
            ?: return Result.failure(IllegalStateException("No offline ASR decoder loaded"))
        return delegate.decode(pcm16k, languageCode, initialPrompt)
    }

    override fun abortDecode() {
        activeDelegate?.abortDecode()
    }

    override fun unload() = synchronized(lock) {
        sherpaDecoder.unload()
        whisperCppDecoder.unload()
        activeDelegate = null
    }
}
