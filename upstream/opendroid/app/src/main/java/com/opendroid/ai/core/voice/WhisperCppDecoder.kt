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
 * Testable facade around [WhisperCppNativeBridge] so native lifecycle invariants
 * (cancellation, deferred release, double-free prevention) can be verified on the JVM.
 */
interface WhisperNativeOps {
    val isNativeLoaded: Boolean
    val nativeLoadError: String?
    fun loadModel(modelPath: String, useGpu: Boolean, flashAttn: Boolean): Long
    fun transcribe(
        handle: Long,
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?,
        numThreads: Int,
        singleSegment: Boolean
    ): String
    fun abort(handle: Long)
    fun getBackendInfo(handle: Long): String
    fun freeModel(handle: Long)
}

private object DefaultWhisperNativeOps : WhisperNativeOps {
    override val isNativeLoaded: Boolean
        get() = WhisperCppNativeBridge.isNativeLoaded
    override val nativeLoadError: String?
        get() = WhisperCppNativeBridge.nativeLoadError
    override fun loadModel(modelPath: String, useGpu: Boolean, flashAttn: Boolean): Long =
        WhisperCppNativeBridge.nativeLoadModel(modelPath, useGpu, flashAttn)
    override fun transcribe(
        handle: Long,
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?,
        numThreads: Int,
        singleSegment: Boolean
    ): String = WhisperCppNativeBridge.nativeTranscribe(
        handle = handle,
        pcm16k = pcm16k,
        languageCode = languageCode,
        initialPrompt = initialPrompt,
        numThreads = numThreads,
        singleSegment = singleSegment
    )
    override fun abort(handle: Long) = WhisperCppNativeBridge.nativeAbort(handle)
    override fun getBackendInfo(handle: Long): String = WhisperCppNativeBridge.nativeGetBackendInfo(handle)
    override fun freeModel(handle: Long) = WhisperCppNativeBridge.nativeFreeModel(handle)
}

/**
 * Real offline Whisper.cpp GGML decoder implementing [OfflineWhisperDecoderPort] for quantized
 * Whisper models such as `ggml-large-v3-turbo-q5_0.bin` and `ggml-small-q5_1.bin`.
 *
 * Native handle lifecycle is ref-counted under [lock] so [abortDecode] and [unload] can run
 * concurrently with [decode] without calling native abort/free on a freed pointer or freeing
 * the handle more than once.
 */
class WhisperCppDecoder(
    private val modelManager: SpeechModelManager,
    private val preferGpu: Boolean = false,
    private val flashAttn: Boolean = true,
    private val elapsedRealtimeNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val idleUnloadMs: Long = SherpaWhisperDecoder.DEFAULT_IDLE_UNLOAD_MS,
    private val nativeOps: WhisperNativeOps = DefaultWhisperNativeOps
) : OfflineWhisperDecoderPort {

    private val lock = Any()
    @Volatile
    private var nativeHandle: Long = 0L
    private var activeThreadCount: Int = DEFAULT_THREADS
    private var activeGpuState: Boolean = false
    private var activeDecodeCount: Int = 0
    private var activeAbortCount: Int = 0
    private var pendingFreeHandle: Long = 0L
    private var unloadRequested: Boolean = false
    private var decodeGeneration: Long = 0L
    private var abortGeneration: Long = 0L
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
    ): Result<Unit> {
        var staleHandleToFree = 0L
        val result = synchronized(lock) {
            idleHandler?.removeCallbacks(idleUnloadRunnable)
            if (!nativeOps.isNativeLoaded) {
                return Result.failure(
                    IllegalStateException(
                        "Native whisper.cpp runtime unavailable: ${nativeOps.nativeLoadError ?: "load error"}"
                    )
                )
            }
            if (modelId.architecture != SpeechModelArchitecture.WHISPER_GGML) {
                return Result.failure(IllegalStateException("${modelId.displayName} is not a GGML model"))
            }
            val clampedThreads = numThreads.coerceIn(2, Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            if (isLoaded && nativeHandle != 0L && !unloadRequested && loadedModelId == modelId && activeGpuState == preferGpu) {
                activeThreadCount = clampedThreads
                return Result.success(Unit)
            }

            val status = modelManager.validateInstalledModel(modelId)
            if (status !is SpeechModelAvailability.Installed) {
                staleHandleToFree = detachHandleForReleaseLocked()
                val msg = when (status) {
                    SpeechModelAvailability.NotInstalled -> "${modelId.displayName} is not downloaded"
                    is SpeechModelAvailability.Corrupted -> status.reason
                    is SpeechModelAvailability.Installed -> ""
                }
                Result.failure(IllegalStateException(msg))
            } else {
                staleHandleToFree = detachHandleForReleaseLocked()
                val modelFile = File(status.modelDir, modelId.encoderFileName)
                val tStartNs = elapsedRealtimeNanos()

                var handle = nativeOps.loadModel(
                    modelPath = modelFile.absolutePath,
                    useGpu = preferGpu,
                    flashAttn = flashAttn
                )
                if (handle == 0L && preferGpu) {
                    // Cleanly fall back to CPU NEON if Vulkan initialization fails on device.
                    handle = nativeOps.loadModel(
                        modelPath = modelFile.absolutePath,
                        useGpu = false,
                        flashAttn = flashAttn
                    )
                }
                if (handle == 0L) {
                    Result.failure(IllegalStateException("Failed to load GGML model ${modelFile.name}"))
                } else {
                    nativeHandle = handle
                    loadedModelId = modelId
                    activeThreadCount = clampedThreads
                    activeGpuState = preferGpu
                    unloadRequested = false
                    isLoaded = true
                    decodeGeneration += 1L
                    activeBackendDetail = "whisper.cpp (${nativeOps.getBackendInfo(handle)})"
                    lastLoadDurationMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
                    Result.success(Unit)
                }
            }
        }
        if (staleHandleToFree != 0L) {
            runCatching { nativeOps.freeModel(staleHandleToFree) }
        }
        return result
    }

    override fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult> =
        decode(pcm16k, languageCode, initialPrompt = null)

    override fun decode(
        pcm16k: FloatArray,
        languageCode: String,
        initialPrompt: String?
    ): Result<SpeechTranscriptResult> {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        val handle: Long
        val threads: Int
        val myDecodeGen: Long
        val myAbortGen: Long
        synchronized(lock) {
            handle = nativeHandle
            if (!isLoaded || unloadRequested || handle == 0L) {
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
            activeDecodeCount += 1
            threads = activeThreadCount
            myDecodeGen = decodeGeneration
            myAbortGen = abortGeneration
        }

        val tStartNs = elapsedRealtimeNanos()
        val normalizedLang = normalizeLanguageCode(languageCode)
        var handleToFree = 0L
        val packed = try {
            nativeOps.transcribe(
                handle = handle,
                pcm16k = pcm16k,
                languageCode = normalizedLang,
                initialPrompt = initialPrompt,
                numThreads = threads,
                singleSegment = pcm16k.size <= SINGLE_SEGMENT_MAX_SAMPLES
            )
        } catch (t: Throwable) {
            return Result.failure(t)
        } finally {
            synchronized(lock) {
                activeDecodeCount = (activeDecodeCount - 1).coerceAtLeast(0)
                if (activeDecodeCount == 0 && activeAbortCount == 0 && pendingFreeHandle != 0L) {
                    handleToFree = pendingFreeHandle
                    pendingFreeHandle = 0L
                }
            }
            if (handleToFree != 0L) {
                runCatching { nativeOps.freeModel(handleToFree) }
            }
        }

        val totalMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
        val audioMs = (pcm16k.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ

        val cancelledOrUnloaded = synchronized(lock) {
            unloadRequested || nativeHandle != handle || myDecodeGen != decodeGeneration || myAbortGen != abortGeneration
        }
        if (cancelledOrUnloaded) {
            return Result.failure(IllegalStateException("Speech decoding aborted"))
        }

        val parts = packed.split(SEP, limit = 6)
        return when (parts.firstOrNull()) {
            "OK" -> {
                val detectedLang = parts.getOrNull(1).orEmpty().ifBlank { normalizedLang }
                lastEncodeMs = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                lastDecodeOnlyMs = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                val backend = parts.getOrNull(4).orEmpty()
                synchronized(lock) {
                    if (unloadRequested || nativeHandle != handle || myDecodeGen != decodeGeneration || myAbortGen != abortGeneration) {
                        return Result.failure(IllegalStateException("Speech decoding aborted"))
                    }
                    if (backend.isNotBlank()) {
                        activeBackendDetail = "whisper.cpp ($backend)"
                    }
                    if (idleUnloadMs > 0L && isLoaded && !unloadRequested && nativeHandle == handle) {
                        idleHandler?.postDelayed(idleUnloadRunnable, idleUnloadMs)
                    }
                }
                val text = parts.getOrNull(5).orEmpty().trim()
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

    override fun abortDecode() {
        val handle = synchronized(lock) {
            abortGeneration += 1L
            val h = nativeHandle
            if (h != 0L) {
                activeAbortCount += 1
            }
            h
        }
        if (handle == 0L) return
        var handleToFree = 0L
        try {
            runCatching { nativeOps.abort(handle) }
        } finally {
            synchronized(lock) {
                activeAbortCount = (activeAbortCount - 1).coerceAtLeast(0)
                if (activeDecodeCount == 0 && activeAbortCount == 0 && pendingFreeHandle != 0L) {
                    handleToFree = pendingFreeHandle
                    pendingFreeHandle = 0L
                }
            }
            if (handleToFree != 0L) {
                runCatching { nativeOps.freeModel(handleToFree) }
            }
        }
    }

    override fun unload() {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        var abortHandle = 0L
        var handleToFree = 0L
        synchronized(lock) {
            unloadRequested = true
            decodeGeneration += 1L
            abortGeneration += 1L
            if (activeDecodeCount > 0 && nativeHandle != 0L) {
                // Signal abort on active decode before deferring native free until it exits.
                abortHandle = nativeHandle
                activeAbortCount += 1
            }
            handleToFree = detachHandleForReleaseLocked()
        }
        if (abortHandle != 0L) {
            var deferredFree = 0L
            try {
                runCatching { nativeOps.abort(abortHandle) }
            } finally {
                synchronized(lock) {
                    activeAbortCount = (activeAbortCount - 1).coerceAtLeast(0)
                    if (activeDecodeCount == 0 && activeAbortCount == 0 && pendingFreeHandle != 0L) {
                        deferredFree = pendingFreeHandle
                        pendingFreeHandle = 0L
                    }
                }
                if (deferredFree != 0L) {
                    runCatching { nativeOps.freeModel(deferredFree) }
                }
            }
        }
        if (handleToFree != 0L) {
            runCatching { nativeOps.freeModel(handleToFree) }
        }
    }

    /**
     * Detaches [nativeHandle] immediately so no new decode/abort sees it. If a decode or abort
     * is currently executing against it, records it in [pendingFreeHandle] and returns 0L so
     * freeing is deferred until the last native caller exits.
     */
    private fun detachHandleForReleaseLocked(): Long {
        isLoaded = false
        loadedModelId = null
        activeBackendDetail = ""
        val handle = nativeHandle
        nativeHandle = 0L
        if (handle == 0L) return 0L
        return if (activeDecodeCount > 0 || activeAbortCount > 0) {
            pendingFreeHandle = handle
            0L
        } else {
            handle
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
        val delegate = synchronized(lock) { activeDelegate }
            ?: return Result.failure(IllegalStateException("No offline ASR decoder loaded"))
        return delegate.decode(pcm16k, languageCode, initialPrompt)
    }

    override fun abortDecode() {
        val delegate = synchronized(lock) { activeDelegate }
        delegate?.abortDecode()
    }

    override fun unload() {
        synchronized(lock) {
            activeDelegate = null
            sherpaDecoder.unload()
            whisperCppDecoder.unload()
        }
    }
}
