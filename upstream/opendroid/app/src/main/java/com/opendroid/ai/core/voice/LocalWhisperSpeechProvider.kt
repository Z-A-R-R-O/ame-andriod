package com.opendroid.ai.core.voice

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock

/**
 * Genuine on-device speech recognition provider using bounded volatile PCM buffers,
 * Silero VAD endpointing, and lazy-loaded multilingual Whisper INT8 inference.
 */
class LocalWhisperSpeechProvider(
    private val audioSource: WakeAudioCaptureSource,
    private val vadPort: VadPort,
    private val whisperDecoder: OfflineWhisperDecoderPort,
    private val modelManager: SpeechModelManager,
    private val hasMicPermission: () -> Boolean,
    private val pipelineTracer: VoicePipelineTracer? = null,
    private val speechDenoiser: SpeechDenoiserPort? = null,
    private val streamingAsr: StreamingPartialAsrPort? = null,
    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AmeLocalAsrWorker").apply { isDaemon = true }
    }
) : SpeechRecognitionProvider {

    override val backend: ActiveSpeechBackend = ActiveSpeechBackend.LOCAL_WHISPER

    private val lock = ReentrantLock()
    private var activeSessionId: Long = 0L
    private var isCapturing: Boolean = false
    private var currentOptions: SpeechRecognitionOptions = SpeechRecognitionOptions()

    // Bounded utterance buffer in volatile RAM (capped at MAX_UTTERANCE_SAMPLES = 25s @ 16kHz).
    private var pcmBuffer = FloatArray(INITIAL_BUFFER_CAPACITY)
    private var pcmSize = 0
    private var sawSpeech = false
    private var silentSamplesBeforeSpeech = 0
    private var usedWakePreRoll = false
    private var denoiserActive = false
    private var streamingActive = false
    private var lastEmittedPartial = ""

    private var onPartialCb: ((String) -> Unit)? = null
    private var onEndOfSpeechCb: (() -> Unit)? = null
    private var onResultCb: ((SpeechTranscriptResult) -> Unit)? = null
    private var onErrorCb: ((String) -> Unit)? = null

    override fun isAvailable(options: SpeechRecognitionOptions): Boolean =
        if (options.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
            streamingAsr?.isModelInstalled == true ||
                modelManager.validateInstalledModel(options.selectedModelId) is SpeechModelAvailability.Installed
        } else {
            modelManager.validateInstalledModel(options.selectedModelId) is SpeechModelAvailability.Installed
        }

    override fun unavailableReason(options: SpeechRecognitionOptions): String =
        when (val status = modelManager.validateInstalledModel(options.selectedModelId)) {
            SpeechModelAvailability.NotInstalled ->
                "Offline model ${options.selectedModelId.displayName} is not downloaded"
            is SpeechModelAvailability.Corrupted ->
                "Offline model corrupted: ${status.reason}"
            is SpeechModelAvailability.Installed ->
                ""
        }

    override fun startCapture(
        options: SpeechRecognitionOptions,
        preBufferedPcm: FloatArray?,
        onPartialResult: (String) -> Unit,
        onEndOfSpeech: () -> Unit,
        onResult: (SpeechTranscriptResult) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!hasMicPermission()) {
            onError("Insufficient permissions")
            return
        }
        val status = modelManager.validateInstalledModel(options.selectedModelId)
        if (status !is SpeechModelAvailability.Installed) {
            val resolved = resolveTargetModelForSession(options)
            if (resolved == null) {
                onError(unavailableReason(options))
                return
            }
        }
        val effectiveModelId = resolveTargetModelForSession(options) ?: options.selectedModelId
        val effectiveOptions = if (effectiveModelId != options.selectedModelId) {
            options.copy(selectedModelId = effectiveModelId)
        } else {
            options
        }

        vadPort.configure(
            minSilenceDurationSec = effectiveOptions.qualityProfile.endpointSilenceSeconds,
            speechThreshold = SherpaSileroVad.DEFAULT_SPEECH_THRESHOLD
        )
        val vadInit = vadPort.initialize()
        if (vadInit.isFailure) {
            onError(vadInit.exceptionOrNull()?.message ?: "Unable to initialize local VAD")
            return
        }

        val supportsEnglishStreaming =
            effectiveOptions.languageCode.isBlank() || effectiveOptions.languageCode.equals("en", ignoreCase = true)
        val wantStreamingCompanion = streamingAsr != null &&
            supportsEnglishStreaming &&
            (effectiveOptions.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN || streamingAsr.isModelInstalled)
        val denoiserReady = if (speechDenoiser != null && effectiveOptions.enableNeuralNoiseSuppression) {
            speechDenoiser.prepare().isSuccess
        } else {
            false
        }

        val sessionId: Long
        var initialPartial: String? = null
        lock.lock()
        try {
            stopInternalLocked(clearAudio = true)
            activeSessionId += 1L
            sessionId = activeSessionId
            currentOptions = effectiveOptions
            isCapturing = true
            sawSpeech = false
            silentSamplesBeforeSpeech = 0
            denoiserActive = denoiserReady
            lastEmittedPartial = ""
            onPartialCb = onPartialResult
            onEndOfSpeechCb = onEndOfSpeech
            onResultCb = onResult
            onErrorCb = onError

            vadPort.reset()
            streamingActive = if (wantStreamingCompanion && streamingAsr != null && streamingAsr.isLoaded) {
                streamingAsr.startStream()
            } else {
                false
            }
            usedWakePreRoll = preBufferedPcm?.isNotEmpty() == true
            preBufferedPcm?.takeIf { it.isNotEmpty() }?.let { rawTail ->
                val tail = if (denoiserActive && speechDenoiser != null) speechDenoiser.processFrame(rawTail) else rawTail
                if (tail.isNotEmpty()) {
                    appendBoundedPcmLocked(tail, tail.size)
                    feedVadLocked(tail, tail.size)
                    if (streamingActive) {
                        val partial = streamingAsr?.acceptAudio(tail)
                        if (!partial.isNullOrBlank()) {
                            initialPartial = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                                partial, options.customVocabulary
                            )
                            lastEmittedPartial = initialPartial.orEmpty()
                        }
                    }
                    if (vadPort.isSpeechDetected()) {
                        sawSpeech = true
                    }
                }
            }
        } finally {
            lock.unlock()
        }

        if (wantStreamingCompanion && streamingAsr != null && !streamingAsr.isLoaded) {
            // Warm Zipformer asynchronously so subsequent frames/turns stream without stalling mic start.
            workerExecutor.execute {
                streamingAsr.ensureLoaded(numThreads = 2)
            }
        }

        val pendingInitial = initialPartial
        if (!pendingInitial.isNullOrBlank()) {
            onPartialResult(pendingInitial)
        } else if (sawSpeech) {
            onPartialResult("Listening...")
        }

        val started = audioSource.start(
            sampleRateHz = BundledVadSpec.SAMPLE_RATE_HZ,
            chunkSamples = BundledVadSpec.WINDOW_SIZE_SAMPLES,
            onChunk = { samples, sampleCount ->
                onAudioChunk(sessionId, samples, sampleCount)
            },
            onError = { err ->
                failSession(sessionId, err)
            }
        )
        if (!started) {
            failSession(sessionId, "Failed to open local microphone capture")
        }
    }

    internal fun onAudioChunk(sessionId: Long, samples: FloatArray, sampleCount: Int) {
        var shouldFinalize = false
        var notifySpeechStarted = false
        var streamingPartialUpdate: String? = null
        var capturedCopyForVadSegment: FloatArray? = null
        var permissionMissing = false

        lock.lock()
        try {
            if (!isCapturing || sessionId != activeSessionId) return
            if (!hasMicPermission()) {
                permissionMissing = true
            } else {
                val n = sampleCount.coerceIn(0, samples.size)
                val rawSlice = if (n == samples.size) samples else samples.copyOf(n)
                val cleaned = if (denoiserActive && speechDenoiser != null) {
                    speechDenoiser.processFrame(rawSlice)
                } else {
                    rawSlice
                }
                if (cleaned.isNotEmpty()) {
                    appendBoundedPcmLocked(cleaned, cleaned.size)
                    feedVadLocked(cleaned, cleaned.size)
                    if (streamingActive && streamingAsr != null) {
                        val rawPartial = streamingAsr.acceptAudio(cleaned)
                        if (!rawPartial.isNullOrBlank()) {
                            val formatted = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                                rawPartial, currentOptions.customVocabulary
                            )
                            if (formatted.isNotBlank() && formatted != lastEmittedPartial) {
                                lastEmittedPartial = formatted
                                streamingPartialUpdate = formatted
                            }
                        }
                    }
                }

                if (vadPort.isSpeechDetected()) {
                    if (!sawSpeech) {
                        sawSpeech = true
                        notifySpeechStarted = true
                        pipelineTracer?.markFirstSpeechSample()
                    }
                    silentSamplesBeforeSpeech = 0
                } else if (!sawSpeech) {
                    silentSamplesBeforeSpeech += sampleCount
                }

                if (vadPort.hasSegment()) {
                    capturedCopyForVadSegment = drainAllVadSegmentsLocked()
                    shouldFinalize = true
                } else if (!sawSpeech && silentSamplesBeforeSpeech >= MAX_INITIAL_SILENCE_SAMPLES) {
                    // Timeout waiting for speech start
                    isCapturing = false
                    val errCb = onErrorCb
                    clearCallbacksLocked()
                    clearBufferLocked()
                    activeSessionId += 1L
                    lock.unlock()
                    try {
                        audioSource.stop()
                        errCb?.invoke("Speech input timeout")
                    } finally {
                        lock.lock()
                    }
                    return
                } else if (pcmSize >= MAX_UTTERANCE_SAMPLES) {
                    capturedCopyForVadSegment = snapshotBufferLocked()
                    shouldFinalize = true
                }
            }
        } finally {
            lock.unlock()
        }

        if (permissionMissing) {
            failSession(sessionId, "Insufficient permissions")
            return
        }

        val partialText = streamingPartialUpdate
        if (!partialText.isNullOrBlank()) {
            onPartialCb?.invoke(partialText)
        } else if (notifySpeechStarted && lastEmittedPartial.isBlank()) {
            onPartialCb?.invoke("Listening...")
        }

        if (shouldFinalize) {
            triggerFinalize(sessionId, capturedCopyForVadSegment)
        }
    }

    override fun stopCapture() {
        var sessionToFinalize = -1L
        lock.lock()
        try {
            if (!isCapturing) return
            sessionToFinalize = activeSessionId
        } finally {
            lock.unlock()
        }
        if (sessionToFinalize >= 0L) {
            triggerFinalize(sessionToFinalize, null)
        }
    }

    override fun cancel() {
        lock.lock()
        try {
            activeSessionId += 1L
            stopInternalLocked(clearAudio = true)
        } finally {
            lock.unlock()
        }
        audioSource.stop()
    }

    override fun releaseResources() {
        cancel()
        vadPort.release()
        whisperDecoder.unload()
        streamingAsr?.unload()
        speechDenoiser?.release()
    }

    private fun triggerFinalize(sessionId: Long, preExtractedSegment: FloatArray?) {
        val endCb: (() -> Unit)?
        val resCb: ((SpeechTranscriptResult) -> Unit)?
        val errCb: ((String) -> Unit)?
        val optionsSnapshot: SpeechRecognitionOptions
        val pcmToDecode: FloatArray
        val wakePreRollSession: Boolean
        val streamTranscript: String
        val hadStreamingSession: Boolean

        lock.lock()
        try {
            if (!isCapturing || sessionId != activeSessionId) return
            isCapturing = false
            endCb = onEndOfSpeechCb
            resCb = onResultCb
            errCb = onErrorCb
            optionsSnapshot = currentOptions
            wakePreRollSession = usedWakePreRoll
            usedWakePreRoll = false
            hadStreamingSession = streamingActive
            streamingActive = false
            val flushedDenoised = if (denoiserActive && speechDenoiser != null) {
                speechDenoiser.flush()
            } else {
                FloatArray(0)
            }
            denoiserActive = false
            if (flushedDenoised.isNotEmpty()) {
                appendBoundedPcmLocked(flushedDenoised, flushedDenoised.size)
                feedVadLocked(flushedDenoised, flushedDenoised.size)
                if (hadStreamingSession) {
                    streamingAsr?.acceptAudio(flushedDenoised)
                }
            }
            streamTranscript = if (hadStreamingSession && streamingAsr != null) {
                streamingAsr.finishStream()
            } else {
                ""
            }
            vadPort.flush()
            val segment = preExtractedSegment ?: drainAllVadSegmentsLocked()
            pcmToDecode = if (segment != null && segment.isNotEmpty()) {
                segment
            } else if (sawSpeech) {
                snapshotBufferLocked()
            } else {
                FloatArray(0)
            }
            clearCallbacksLocked()
            clearBufferLocked()
        } finally {
            lock.unlock()
        }

        audioSource.stop()
        pipelineTracer?.markSpeechEndpoint()
        endCb?.invoke()

        if (pcmToDecode.isEmpty()) {
            errCb?.invoke("No speech detected")
            return
        }

        workerExecutor.execute {
            try {
                if (sessionId != activeSessionId) {
                    pcmToDecode.fill(0f)
                    return@execute
                }
                val preferStreamingFinal =
                    optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN ||
                        (hadStreamingSession &&
                            optionsSnapshot.qualityProfile == SpeechRecognitionQualityProfile.FAST &&
                            optionsSnapshot.languageCode.equals("en", ignoreCase = true))

                if (preferStreamingFinal) {
                    val rawStreamText = if (streamTranscript.isNotBlank()) {
                        streamTranscript
                    } else if (streamingAsr != null && optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                        val loadStream = streamingAsr.ensureLoaded(optionsSnapshot.qualityProfile.whisperThreads)
                        if (loadStream.isFailure) {
                            if (sessionId == activeSessionId) {
                                errCb?.invoke(loadStream.exceptionOrNull()?.message ?: "Streaming ASR load error")
                            }
                            return@execute
                        }
                        if (streamingAsr.startStream()) {
                            streamingAsr.acceptAudio(pcmToDecode)
                            streamingAsr.finishStream()
                        } else ""
                    } else {
                        ""
                    }

                    val formatted = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                        rawText = rawStreamText,
                        customVocabulary = optionsSnapshot.customVocabulary,
                        stripLeadingWakePrefix = false
                    )
                    if (formatted.isNotBlank() || optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                        pcmToDecode.fill(0f)
                        if (optionsSnapshot.unloadModelAfterResult) streamingAsr?.unload()
                        if (formatted.isBlank()) {
                            errCb?.invoke("No transcription results found")
                        } else {
                            val durMs = (pcmToDecode.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ
                            resCb?.invoke(
                                SpeechTranscriptResult(
                                    text = formatted,
                                    detectedLanguage = "en",
                                    backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                                    inferenceMs = 0L,
                                    audioDurationMs = durMs
                                )
                            )
                        }
                        return@execute
                    }
                }

                val wasLoaded = whisperDecoder.isLoaded
                val loadRes = whisperDecoder.ensureLoaded(
                    optionsSnapshot.selectedModelId,
                    optionsSnapshot.languageCode,
                    optionsSnapshot.qualityProfile.whisperThreads
                )
                pipelineTracer?.markAsrInit(cold = !wasLoaded, durationMs = whisperDecoder.lastLoadDurationMs)
                if (loadRes.isFailure) {
                    if (sessionId == activeSessionId) {
                        errCb?.invoke(loadRes.exceptionOrNull()?.message ?: "Model load error")
                    }
                    return@execute
                }
                if (sessionId != activeSessionId) return@execute

                val decoded = whisperDecoder.decode(pcmToDecode, optionsSnapshot.languageCode)
                if (sessionId != activeSessionId) return@execute

                pcmToDecode.fill(0f)
                if (optionsSnapshot.unloadModelAfterResult) {
                    whisperDecoder.unload()
                }
                var delivered = false
                decoded.fold(
                    onSuccess = { result ->
                        val normalized = PersonalVocabularyPostProcessor.apply(
                            rawText = result.text,
                            customVocabulary = optionsSnapshot.customVocabulary,
                            stripLeadingWakePrefix = false
                        )
                        delivered = true
                        if (normalized.isBlank()) {
                            errCb?.invoke("No transcription results found")
                        } else {
                            resCb?.invoke(result.copy(text = normalized))
                        }
                    },
                    onFailure = { t ->
                        delivered = true
                        errCb?.invoke(t.message ?: "Offline transcription failed")
                    }
                )
                if (!delivered && sessionId == activeSessionId) {
                    errCb?.invoke("Offline transcription failed")
                }
            } finally {
                pcmToDecode.fill(0f)
                if (optionsSnapshot.unloadModelAfterResult && whisperDecoder.isLoaded) {
                    whisperDecoder.unload()
                }
            }
        }
    }

    private fun failSession(sessionId: Long, error: String) {
        var errCb: ((String) -> Unit)? = null
        lock.lock()
        try {
            if (sessionId != activeSessionId || !isCapturing) return
            errCb = onErrorCb
            activeSessionId += 1L
            stopInternalLocked(clearAudio = true)
        } finally {
            lock.unlock()
        }
        audioSource.stop()
        errCb?.invoke(error)
    }

    private fun feedVadLocked(samples: FloatArray, sampleCount: Int) {
        val window = BundledVadSpec.WINDOW_SIZE_SAMPLES
        var offset = 0
        while (offset + window <= sampleCount) {
            val slice = samples.copyOfRange(offset, offset + window)
            vadPort.acceptWaveform(slice)
            offset += window
        }
        if (offset < sampleCount) {
            vadPort.acceptWaveform(samples.copyOfRange(offset, sampleCount))
        }
    }

    private fun drainAllVadSegmentsLocked(): FloatArray? {
        val chunks = mutableListOf<FloatArray>()
        var total = 0
        while (vadPort.hasSegment()) {
            val seg = vadPort.popSegmentSamples() ?: break
            chunks += seg
            total += seg.size
        }
        if (total == 0) return null
        val out = FloatArray(total)
        var pos = 0
        for (c in chunks) {
            System.arraycopy(c, 0, out, pos, c.size)
            pos += c.size
        }
        return out
    }

    private fun appendBoundedPcmLocked(samples: FloatArray, sampleCount: Int) {
        val n = sampleCount.coerceIn(0, samples.size)
        if (n == 0) return
        val remaining = MAX_UTTERANCE_SAMPLES - pcmSize
        val toCopy = minOf(n, remaining)
        if (toCopy <= 0) return
        val needed = pcmSize + toCopy
        if (needed > pcmBuffer.size) {
            val grown = minOf(MAX_UTTERANCE_SAMPLES, maxOf(pcmBuffer.size * 2, needed))
            pcmBuffer = pcmBuffer.copyOf(grown)
        }
        System.arraycopy(samples, 0, pcmBuffer, pcmSize, toCopy)
        pcmSize += toCopy
    }

    private fun snapshotBufferLocked(): FloatArray =
        if (pcmSize <= 0) FloatArray(0) else pcmBuffer.copyOf(pcmSize)

    private fun clearBufferLocked() {
        pcmBuffer.fill(0f)
        pcmSize = 0
    }

    private fun resolveTargetModelForSession(options: SpeechRecognitionOptions): SpeechModelId? {
        fun isInstalled(id: SpeechModelId): Boolean =
            if (id == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                streamingAsr?.isModelInstalled == true ||
                    modelManager.validateInstalledModel(id) is SpeechModelAvailability.Installed
            } else {
                modelManager.validateInstalledModel(id) is SpeechModelAvailability.Installed
            }

        if (!options.enableIntelligentSpeechRouting) {
            return options.selectedModelId.takeIf(::isInstalled)
        }

        val lang = options.languageCode.trim().lowercase()
        val candidateOrder: List<SpeechModelId> = when {
            lang == "en" && options.qualityProfile == SpeechRecognitionQualityProfile.FAST -> listOf(
                SpeechModelId.ZIPFORMER_STREAMING_EN,
                options.selectedModelId,
                SpeechModelId.WHISPER_BASE_INT8,
                SpeechModelId.WHISPER_TINY_INT8
            )
            lang in setOf("ta", "hi", "tl") && options.qualityProfile != SpeechRecognitionQualityProfile.ACCURATE -> listOf(
                SpeechModelId.OMNILINGUAL_300M_INT8,
                options.selectedModelId,
                SpeechModelId.WHISPER_SMALL_INT8,
                SpeechModelId.WHISPER_BASE_INT8
            )
            options.qualityProfile == SpeechRecognitionQualityProfile.ACCURATE -> listOf(
                SpeechModelId.WHISPER_SMALL_INT8,
                options.selectedModelId,
                SpeechModelId.OMNILINGUAL_300M_INT8,
                SpeechModelId.WHISPER_BASE_INT8
            )
            else -> listOf(
                options.selectedModelId,
                SpeechModelId.WHISPER_BASE_INT8,
                SpeechModelId.OMNILINGUAL_300M_INT8,
                SpeechModelId.WHISPER_TINY_INT8
            )
        }
        return candidateOrder.distinct().firstOrNull(::isInstalled)
    }

    private fun stopInternalLocked(clearAudio: Boolean) {
        isCapturing = false
        sawSpeech = false
        silentSamplesBeforeSpeech = 0
        streamingActive = false
        denoiserActive = false
        lastEmittedPartial = ""
        clearCallbacksLocked()
        if (clearAudio) {
            clearBufferLocked()
        }
        runCatching { vadPort.reset() }
        runCatching { streamingAsr?.resetStream() }
        runCatching { speechDenoiser?.reset() }
    }

    private fun clearCallbacksLocked() {
        onPartialCb = null
        onEndOfSpeechCb = null
        onResultCb = null
        onErrorCb = null
    }

    companion object {
        const val MAX_UTTERANCE_SAMPLES = 16000 * 25 // 25s volatile cap (~1.6 MB)
        private const val INITIAL_BUFFER_CAPACITY = 16000 * 4
        private const val MAX_INITIAL_SILENCE_SAMPLES = 16000 * 6
    }
}
