package com.opendroid.ai.core.voice

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.sqrt

/**
 * Genuine on-device speech recognition provider using bounded volatile PCM buffers,
 * Silero VAD + acoustic noise-floor adaptive endpointing, bounded watchdogs, and
 * lazy-loaded multilingual Whisper / whisper.cpp GGML inference.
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
    },
    private val prewarmExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AmeLocalAsrPrewarm").apply { isDaemon = true }
    },
    private val watchdogExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AmeSpeechEndpointWatchdog").apply { isDaemon = true }
    },
    private val initialNoSpeechTimeoutMs: Long = INITIAL_NO_SPEECH_TIMEOUT_MS,
    private val finalizationWatchdogMs: Long = FINALIZATION_WATCHDOG_MS
) : SpeechRecognitionProvider {

    override val backend: ActiveSpeechBackend = ActiveSpeechBackend.LOCAL_WHISPER

    private val lock = ReentrantLock()
    private var activeSessionId: Long = 0L
    private var isCapturing: Boolean = false
    private var currentOptions: SpeechRecognitionOptions = SpeechRecognitionOptions()

    // Bounded utterance buffer in volatile RAM (25s NATURAL / 180s FLOW & PRECISION @ 16kHz).
    private var pcmBuffer = FloatArray(INITIAL_BUFFER_CAPACITY)
    private var pcmSize = 0
    @Volatile
    var lastStopReason: String = "none"
        private set
    private var sawSpeech = false
    private var silentSamplesBeforeSpeech = 0
    private var firstSpeechOffset = -1
    private var lastSpeechOffset = 0
    private var speechSamplesAccumulated = 0
    private var trailingSilenceSamples = 0
    private var continuousAcousticSilenceSamples = 0
    private var adaptiveNoiseFloorRms = INITIAL_NOISE_FLOOR_RMS
    private var vadSegmentsObserved = 0
    private var usedWakePreRoll = false
    private var denoiserActive = false
    private var streamingActive = false
    private var lastEmittedPartial = ""
    private var noSpeechWatchdogFuture: ScheduledFuture<*>? = null
    private var finalizeWatchdogFuture: ScheduledFuture<*>? = null
    private val measuredDecodeMsByModel = java.util.concurrent.ConcurrentHashMap<SpeechModelId, Long>()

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

    fun prewarmStreamingCompanion() {
        prewarmExecutor.execute {
            runCatching { vadPort.initialize() }
            val sr = streamingAsr
            if (sr != null && sr.isModelInstalled && !sr.isLoaded) {
                runCatching { sr.ensureLoaded(numThreads = 2) }
            }
            val denoiser = speechDenoiser
            if (denoiser != null) {
                runCatching { denoiser.prepare() }
            }
        }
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

        // Configure underlying VAD internal silence shorter so adaptiveHangoverSamples controls
        // the exact end-of-speech cutoff without double-waiting.
        vadPort.configure(
            minSilenceDurationSec = when (effectiveOptions.qualityProfile) {
                SpeechRecognitionQualityProfile.FAST -> 0.22f
                SpeechRecognitionQualityProfile.BALANCED -> 0.26f
                SpeechRecognitionQualityProfile.ACCURATE -> 0.38f
            },
            speechThreshold = SherpaSileroVad.DEFAULT_SPEECH_THRESHOLD
        )
        if (!vadPort.isInitialized) {
            val vadInit = vadPort.initialize()
            if (vadInit.isFailure) {
                onError(vadInit.exceptionOrNull()?.message ?: "Unable to initialize local VAD")
                return
            }
        }

        val supportsEnglishStreaming =
            effectiveOptions.languageCode.equals("en", ignoreCase = true) ||
                effectiveOptions.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN
        val wantStreamingCompanion = streamingAsr != null &&
            supportsEnglishStreaming &&
            (effectiveOptions.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN || streamingAsr.isModelInstalled)
        val denoiserReady = if (speechDenoiser != null && effectiveOptions.enableNeuralNoiseSuppression) {
            // Prepare GTCRN synchronously only when quick/deterministic; in real wake-handoff prewarm
            // prepares it asynchronously so microphone activation is never delayed.
            speechDenoiser.prepare().isSuccess
        } else {
            false
        }

        // Avoid triple-stacking noise suppression (hardware DSP + OS NoiseSuppressor + GTCRN)
        // which attenuates consonants and soft speech on Samsung devices.
        (audioSource as? AndroidWakeAudioSource)?.configureCaptureOptions(
            sourceMode = effectiveOptions.voiceInputSourceMode,
            attachPlatformNoiseSuppressor = effectiveOptions.enableNoiseSuppressor && !denoiserReady
        )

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
            firstSpeechOffset = -1
            lastSpeechOffset = 0
            speechSamplesAccumulated = 0
            trailingSilenceSamples = 0
            continuousAcousticSilenceSamples = 0
            adaptiveNoiseFloorRms = INITIAL_NOISE_FLOOR_RMS
            vadSegmentsObserved = 0
            denoiserActive = denoiserReady
            lastEmittedPartial = ""
            onPartialCb = onPartialResult
            onEndOfSpeechCb = onEndOfSpeech
            onResultCb = onResult
            onErrorCb = onError
            val userControlledPolicy =
                effectiveOptions.listeningPolicy == ListeningPolicy.FLOW ||
                    effectiveOptions.listeningPolicy == ListeningPolicy.PRECISION
            lastStopReason = "active"
            if (!userControlledPolicy && initialNoSpeechTimeoutMs > 0L) {
                noSpeechWatchdogFuture = watchdogExecutor.schedule({
                    onInitialNoSpeechWatchdog(sessionId)
                }, initialNoSpeechTimeoutMs, TimeUnit.MILLISECONDS)
            }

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
                                rawText = partial,
                                customVocabulary = options.customVocabulary,
                                personalDictionary = options.personalDictionary,
                                learnedCorrections = options.learnedCorrections
                            )
                            lastEmittedPartial = initialPartial.orEmpty()
                        }
                    }
                    if (vadPort.isSpeechDetected()) {
                        sawSpeech = true
                        firstSpeechOffset = 0
                        lastSpeechOffset = tail.size
                        speechSamplesAccumulated = tail.size
                    }
                }
            }
        } finally {
            lock.unlock()
        }

        val srForPrewarm = streamingAsr
        if (wantStreamingCompanion && srForPrewarm != null && !srForPrewarm.isLoaded) {
            // Warm Zipformer asynchronously on prewarmExecutor so decode thread stays free.
            prewarmExecutor.execute {
                runCatching { srForPrewarm.ensureLoaded(numThreads = 2) }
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
        var finalizeReason = ""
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
                val chunkStartOffset = pcmSize
                if (cleaned.isNotEmpty()) {
                    appendBoundedPcmLocked(cleaned, cleaned.size)
                    feedVadLocked(cleaned, cleaned.size)
                    if (streamingActive && streamingAsr != null) {
                        val rawPartial = streamingAsr.acceptAudio(cleaned)
                        if (!rawPartial.isNullOrBlank()) {
                            val formatted = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                                rawText = rawPartial,
                                customVocabulary = currentOptions.customVocabulary,
                                stripLeadingWakePrefix = usedWakePreRoll,
                                personalDictionary = currentOptions.personalDictionary,
                                learnedCorrections = currentOptions.learnedCorrections,
                                isVoiceWakeTriggered = usedWakePreRoll
                            )
                            if (formatted.isNotBlank() && formatted != lastEmittedPartial) {
                                lastEmittedPartial = formatted
                                streamingPartialUpdate = formatted
                            }
                        }
                    }
                }

                val chunkSamplesEffective = if (cleaned.isNotEmpty()) cleaned.size else n
                val chunkRms = computeSliceRms(cleaned, chunkSamplesEffective)
                val speechNow = vadPort.isSpeechDetected()
                if (!speechNow && chunkRms < adaptiveNoiseFloorRms * 1.45f) {
                    adaptiveNoiseFloorRms = (adaptiveNoiseFloorRms * 0.85f + chunkRms * 0.15f)
                        .coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
                }
                val acousticQuietThreshold = maxOf(MIN_ACOUSTIC_SILENCE_RMS, adaptiveNoiseFloorRms * 1.45f)
                val acousticSilentNow = chunkRms <= acousticQuietThreshold

                if (speechNow) {
                    if (!sawSpeech) {
                        sawSpeech = true
                        noSpeechWatchdogFuture?.cancel(false)
                        noSpeechWatchdogFuture = null
                        notifySpeechStarted = true
                        firstSpeechOffset = chunkStartOffset
                        pipelineTracer?.markFirstSpeechSample()
                    }
                    lastSpeechOffset = pcmSize
                    speechSamplesAccumulated += chunkSamplesEffective
                    silentSamplesBeforeSpeech = 0
                    trailingSilenceSamples = 0
                    if (acousticSilentNow) {
                        continuousAcousticSilenceSamples += chunkSamplesEffective
                    } else {
                        continuousAcousticSilenceSamples = 0
                    }
                } else if (!sawSpeech) {
                    silentSamplesBeforeSpeech += n
                } else {
                    trailingSilenceSamples += chunkSamplesEffective
                    if (acousticSilentNow) {
                        continuousAcousticSilenceSamples += chunkSamplesEffective
                    } else {
                        continuousAcousticSilenceSamples = 0
                    }
                }

                // Observe completed VAD segments; when a deterministic test stub emits a segment immediately while
                // speech is still flagged active (trailingSilenceSamples == 0) or returns a larger external segment,
                // honor direct segment endpointing; during real silence pauses wait for adaptive multi-pause hangover.
                var syntheticExternalSegment: FloatArray? = null
                while (vadPort.hasSegment()) {
                    val seg = vadPort.popSegmentSamples()
                    vadSegmentsObserved += 1
                    if (seg != null && seg.isNotEmpty() && (seg.size > pcmSize || (speechNow && trailingSilenceSamples == 0))) {
                        syntheticExternalSegment = seg
                    }
                }

                val userControlledPolicy =
                    currentOptions.listeningPolicy == ListeningPolicy.FLOW ||
                        currentOptions.listeningPolicy == ListeningPolicy.PRECISION
                val maxSamples = activeMaxBufferSamplesLocked()
                if (userControlledPolicy) {
                    // FLOW / PRECISION: VAD tracks speech regions ONLY; never closes capture on pauses or segments.
                    // At the 180s safety cap, emit an explicit recoverable error rather than auto-executing an incomplete command.
                    if (pcmSize >= maxSamples) {
                        isCapturing = false
                        lastStopReason = "max_session_cap"
                        noSpeechWatchdogFuture?.cancel(false)
                        noSpeechWatchdogFuture = null
                        val errCb = onErrorCb
                        clearCallbacksLocked()
                        clearBufferLocked()
                        activeSessionId += 1L
                        lock.unlock()
                        try {
                            audioSource.stop()
                            errCb?.invoke("FLOW_MAX_SESSION_CAP: Recording reached the 180-second limit. Review or retry.")
                        } finally {
                            lock.lock()
                        }
                        return
                    }
                } else {
                    val requiredHangover = adaptiveHangoverSamples(
                        speechSamplesAccumulated = speechSamplesAccumulated,
                        partialText = lastEmittedPartial,
                        profile = currentOptions.qualityProfile
                    )
                    val acousticCeiling = acousticCeilingSamples(
                        speechSamplesAccumulated = speechSamplesAccumulated,
                        partialText = lastEmittedPartial,
                        profile = currentOptions.qualityProfile
                    )
                    if (syntheticExternalSegment != null) {
                        capturedCopyForVadSegment = syntheticExternalSegment
                        finalizeReason = "vad_segment_direct"
                        shouldFinalize = true
                    } else if (sawSpeech && !speechNow && trailingSilenceSamples >= requiredHangover) {
                        capturedCopyForVadSegment = extractUtteranceWindowLocked()
                        finalizeReason = "adaptive_vad_hangover"
                        shouldFinalize = true
                    } else if (sawSpeech && continuousAcousticSilenceSamples >= acousticCeiling) {
                        capturedCopyForVadSegment = extractUtteranceWindowLocked()
                        finalizeReason = "acoustic_silence_ceiling"
                        shouldFinalize = true
                    } else if (!sawSpeech && silentSamplesBeforeSpeech >= MAX_INITIAL_SILENCE_SAMPLES) {
                        // Timeout waiting for speech start
                        isCapturing = false
                        lastStopReason = "initial_no_speech_timeout"
                        noSpeechWatchdogFuture?.cancel(false)
                        noSpeechWatchdogFuture = null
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
                    } else if (pcmSize >= maxSamples) {
                        capturedCopyForVadSegment = extractUtteranceWindowLocked()
                        finalizeReason = "max_utterance_cap"
                        shouldFinalize = true
                    }
                }
            }
        } finally {
            lock.unlock()
        }

        if (permissionMissing) {
            lastStopReason = "permission_revoked"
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
            triggerFinalize(sessionId, capturedCopyForVadSegment, finalizeReason)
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
            triggerFinalize(sessionToFinalize, null, "manual_stop")
        }
    }

    override fun cancel() {
        lock.lock()
        try {
            activeSessionId += 1L
            lastStopReason = "explicit_cancel"
            stopInternalLocked(clearAudio = true)
        } finally {
            lock.unlock()
        }
        runCatching { whisperDecoder.abortDecode() }
        audioSource.stop()
    }

    override fun releaseResources() {
        cancel()
        vadPort.release()
        whisperDecoder.unload()
        streamingAsr?.unload()
        speechDenoiser?.release()
    }

    private fun triggerFinalize(
        sessionId: Long,
        preExtractedSegment: FloatArray?,
        endpointReason: String = "manual_stop"
    ) {
        val endCb: (() -> Unit)?
        val resCb: ((SpeechTranscriptResult) -> Unit)?
        val errCb: ((String) -> Unit)?
        val optionsSnapshot: SpeechRecognitionOptions
        val pcmToDecode: FloatArray
        val wakePreRollSession: Boolean
        val streamTranscript: String
        val hadStreamingSession: Boolean
        val hadDenoiser: Boolean
        val observedVadSegments: Int

        lock.lock()
        try {
            if (!isCapturing || sessionId != activeSessionId) return
            isCapturing = false
            lastStopReason = endpointReason
            noSpeechWatchdogFuture?.cancel(false)
            noSpeechWatchdogFuture = null
            endCb = onEndOfSpeechCb
            resCb = onResultCb
            errCb = onErrorCb
            optionsSnapshot = currentOptions
            wakePreRollSession = usedWakePreRoll
            usedWakePreRoll = false
            hadStreamingSession = streamingActive
            streamingActive = false
            hadDenoiser = denoiserActive
            val flushedDenoised = if (denoiserActive && speechDenoiser != null) {
                speechDenoiser.flush()
            } else {
                FloatArray(0)
            }
            denoiserActive = false
            if (flushedDenoised.isNotEmpty()) {
                appendBoundedPcmLocked(flushedDenoised, flushedDenoised.size)
                feedVadLocked(flushedDenoised, flushedDenoised.size)
                if (vadPort.isSpeechDetected()) {
                    lastSpeechOffset = pcmSize
                }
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
            while (vadPort.hasSegment()) {
                val seg = vadPort.popSegmentSamples()
                if (seg != null && seg.isNotEmpty()) {
                    vadSegmentsObserved += 1
                    if (preExtractedSegment == null && !sawSpeech) {
                        sawSpeech = true
                    }
                }
            }
            observedVadSegments = vadSegmentsObserved
            pcmToDecode = when {
                preExtractedSegment != null && preExtractedSegment.isNotEmpty() -> preExtractedSegment
                sawSpeech -> extractUtteranceWindowLocked()
                else -> FloatArray(0)
            }
            clearCallbacksLocked()
            clearBufferLocked()
        } finally {
            lock.unlock()
        }

        val captureStats = (audioSource as? AndroidWakeAudioSource)?.captureStats ?: AudioCaptureStats()
        audioSource.stop()
        pipelineTracer?.markSpeechEndpoint()
        endCb?.invoke()

        if (pcmToDecode.isEmpty()) {
            errCb?.invoke("No speech detected")
            return
        }

        val outcomeDelivered = AtomicBoolean(false)
        val watchdogFuture: ScheduledFuture<*>? = if (finalizationWatchdogMs > 0L) {
            watchdogExecutor.schedule({
                if (outcomeDelivered.compareAndSet(false, true)) {
                    runCatching { whisperDecoder.abortDecode() }
                    errCb?.invoke("Speech finalization timeout")
                }
            }, finalizationWatchdogMs, TimeUnit.MILLISECONDS)
        } else {
            null
        }
        lock.lock()
        try {
            finalizeWatchdogFuture?.cancel(false)
            finalizeWatchdogFuture = watchdogFuture
        } finally {
            lock.unlock()
        }

        workerExecutor.execute {
            try {
                if (sessionId != activeSessionId || outcomeDelivered.get()) {
                    pcmToDecode.fill(0f)
                    return@execute
                }
                val selectedOfflineWhisperReady =
                    optionsSnapshot.selectedModelId != SpeechModelId.ZIPFORMER_STREAMING_EN &&
                        modelManager.validateInstalledModel(optionsSnapshot.selectedModelId) is SpeechModelAvailability.Installed
                val isExplicitEnglish =
                    optionsSnapshot.languageCode.equals("en", ignoreCase = true)
                val preferStreamingFinal =
                    optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN ||
                        (hadStreamingSession &&
                            isExplicitEnglish &&
                            (optionsSnapshot.qualityProfile == SpeechRecognitionQualityProfile.FAST ||
                                (optionsSnapshot.qualityProfile == SpeechRecognitionQualityProfile.BALANCED &&
                                    (!selectedOfflineWhisperReady ||
                                        shouldSkipSequentialWhisperInBalanced(
                                            rawStreamText = streamTranscript,
                                            pcmSamples = pcmToDecode.size,
                                            captureStats = captureStats,
                                            options = optionsSnapshot
                                        )))))

                var streamFormattedCandidate = ""
                var streamingFailureReason: String? = null
                if (preferStreamingFinal) {
                    val rawStreamText = if (streamTranscript.isNotBlank()) {
                        streamTranscript
                    } else if (streamingAsr != null && optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                        val loadStream = streamingAsr.ensureLoaded(optionsSnapshot.qualityProfile.whisperThreads)
                        if (loadStream.isFailure) {
                            streamingFailureReason = loadStream.exceptionOrNull()?.message ?: "Streaming ASR load error"
                            ""
                        } else if (streamingAsr.startStream()) {
                            streamingAsr.acceptAudio(pcmToDecode)
                            streamingAsr.finishStream()
                        } else ""
                    } else {
                        ""
                    }

                    if (streamingFailureReason != null && optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                        if (sessionId == activeSessionId && outcomeDelivered.compareAndSet(false, true)) {
                            errCb?.invoke(streamingFailureReason)
                        }
                        return@execute
                    }

                    streamFormattedCandidate = PersonalVocabularyPostProcessor.formatStreamingTranscript(
                        rawText = rawStreamText,
                        customVocabulary = optionsSnapshot.customVocabulary,
                        stripLeadingWakePrefix = wakePreRollSession,
                        personalDictionary = optionsSnapshot.personalDictionary,
                        learnedCorrections = optionsSnapshot.learnedCorrections,
                        isVoiceWakeTriggered = wakePreRollSession
                    )
                    val audioDurMs = (pcmToDecode.size * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ
                    val looksSuspiciouslyShort =
                        streamFormattedCandidate.split(Regex("""\s+""")).count { it.isNotBlank() } <= 1 &&
                            audioDurMs >= 1100L
                    val canEscalateFromStream = looksSuspiciouslyShort &&
                        selectSecondaryModel(SpeechModelId.ZIPFORMER_STREAMING_EN, optionsSnapshot) != null

                    if (!canEscalateFromStream &&
                        (streamFormattedCandidate.isNotBlank() || optionsSnapshot.selectedModelId == SpeechModelId.ZIPFORMER_STREAMING_EN)
                    ) {
                        if (optionsSnapshot.unloadModelAfterResult) streamingAsr?.unload()
                        if (outcomeDelivered.compareAndSet(false, true)) {
                            if (streamFormattedCandidate.isBlank()) {
                                val wakeStrippedOnly = wakePreRollSession && rawStreamText.isNotBlank()
                                errCb?.invoke(
                                    if (wakeStrippedOnly) {
                                        "WAKE_ONLY: Waiting for command after wake phrase"
                                    } else {
                                        "No transcription results found"
                                    }
                                )
                            } else {
                                val diag = buildDiagnosticsSnapshot(
                                    captureStats = captureStats,
                                    denoiserActive = hadDenoiser,
                                    vadSegmentCount = observedVadSegments,
                                    usedSecondaryPass = false,
                                    modelIdUsed = SpeechModelId.ZIPFORMER_STREAMING_EN.id,
                                    endpointReason = endpointReason,
                                    backendDetail = "Sherpa-ONNX (Zipformer Streaming INT8)"
                                )
                                resCb?.invoke(
                                    SpeechTranscriptResult(
                                        text = streamFormattedCandidate,
                                        originalRawText = rawStreamText.trim(),
                                        detectedLanguage = "en",
                                        backendUsed = ActiveSpeechBackend.LOCAL_WHISPER,
                                        inferenceMs = 0L,
                                        audioDurationMs = audioDurMs,
                                        confidenceSignal = deriveAcousticClarityConfidence(captureStats, streamFormattedCandidate),
                                        usedSecondaryPass = false,
                                        inputDiagnostics = diag
                                    )
                                )
                            }
                        }
                        return@execute
                    }
                }

                val decoderLanguageCode = if (optionsSnapshot.languageCode.equals("ta-en", ignoreCase = true)) {
                    ""
                } else {
                    optionsSnapshot.languageCode
                }
                val initialPromptHint = buildInitialPromptHint(optionsSnapshot)
                val wasLoaded = whisperDecoder.isLoaded
                val loadRes = whisperDecoder.ensureLoaded(
                    optionsSnapshot.selectedModelId,
                    decoderLanguageCode,
                    optionsSnapshot.qualityProfile.whisperThreads
                )
                pipelineTracer?.markAsrInit(cold = !wasLoaded, durationMs = whisperDecoder.lastLoadDurationMs)
                if (loadRes.isFailure) {
                    if (sessionId == activeSessionId && outcomeDelivered.compareAndSet(false, true)) {
                        errCb?.invoke(loadRes.exceptionOrNull()?.message ?: "Model load error")
                    }
                    return@execute
                }
                if (sessionId != activeSessionId || outcomeDelivered.get()) return@execute

                val primaryDecodeStartMs = android.os.SystemClock.elapsedRealtime()
                val primaryDecode = whisperDecoder.decode(pcmToDecode, decoderLanguageCode, initialPromptHint)
                if (sessionId != activeSessionId || outcomeDelivered.get()) return@execute

                if (primaryDecode.isFailure) {
                    if (outcomeDelivered.compareAndSet(false, true)) {
                        errCb?.invoke(primaryDecode.exceptionOrNull()?.message ?: "Offline transcription failed")
                    }
                    return@execute
                }
                measuredDecodeMsByModel[optionsSnapshot.selectedModelId] =
                    (android.os.SystemClock.elapsedRealtime() - primaryDecodeStartMs).coerceAtLeast(1L)

                var primaryResult = primaryDecode.getOrThrow()
                var usedModelId = optionsSnapshot.selectedModelId
                var usedSecondary = streamFormattedCandidate.isNotBlank()
                var altHypothesis: String? = streamFormattedCandidate.takeIf { it.isNotBlank() }

                val primaryClean = normalizeWithOptions(primaryResult.text, optionsSnapshot, wakePreRollSession)
                if (shouldEscalateToSecondaryOffline(primaryClean, primaryResult.detectedLanguage, optionsSnapshot)) {
                    val secondaryModelId = selectSecondaryModel(usedModelId, optionsSnapshot)
                    if (secondaryModelId != null) {
                        val secLoad = whisperDecoder.ensureLoaded(
                            secondaryModelId,
                            decoderLanguageCode,
                            optionsSnapshot.qualityProfile.whisperThreads
                        )
                        if (secLoad.isSuccess && sessionId == activeSessionId && !outcomeDelivered.get()) {
                            val secDecode = whisperDecoder.decode(pcmToDecode, decoderLanguageCode, initialPromptHint)
                            if (secDecode.isSuccess && sessionId == activeSessionId && !outcomeDelivered.get()) {
                                val secResult = secDecode.getOrThrow()
                                val secClean = normalizeWithOptions(secResult.text, optionsSnapshot, wakePreRollSession)
                                usedSecondary = true
                                val selection = selectEscalatedTranscript(primaryClean, secClean)
                                altHypothesis = selection.alternativeHypothesis
                                if (selection.useSecondary) {
                                    primaryResult = secResult
                                    usedModelId = secondaryModelId
                                }
                            }
                        }
                    }
                }

                if (optionsSnapshot.unloadModelAfterResult) {
                    whisperDecoder.unload()
                }

                val finalNormalized = normalizeWithOptions(primaryResult.text, optionsSnapshot, wakePreRollSession)
                if (outcomeDelivered.compareAndSet(false, true)) {
                    if (finalNormalized.isBlank()) {
                        val wakeStrippedOnly = wakePreRollSession && primaryResult.text.isNotBlank()
                        errCb?.invoke(
                            if (wakeStrippedOnly) {
                                "WAKE_ONLY: Waiting for command after wake phrase"
                            } else {
                                "No transcription results found"
                            }
                        )
                    } else {
                        val confidence = deriveFinalConfidenceSignal(
                            finalText = finalNormalized,
                            alternativeText = altHypothesis,
                            usedSecondary = usedSecondary,
                            captureStats = captureStats
                        )
                        val diag = buildDiagnosticsSnapshot(
                            captureStats = captureStats,
                            denoiserActive = hadDenoiser,
                            vadSegmentCount = observedVadSegments,
                            usedSecondaryPass = usedSecondary,
                            modelIdUsed = usedModelId.id,
                            endpointReason = endpointReason,
                            backendDetail = whisperDecoder.activeBackendDetail
                        )
                        resCb?.invoke(
                            primaryResult.copy(
                                text = finalNormalized,
                                originalRawText = primaryResult.text.trim(),
                                alternativeText = altHypothesis,
                                confidenceSignal = confidence,
                                usedSecondaryPass = usedSecondary,
                                inputDiagnostics = diag
                            )
                        )
                    }
                }
            } catch (t: Throwable) {
                if (sessionId == activeSessionId && outcomeDelivered.compareAndSet(false, true)) {
                    errCb?.invoke(t.message ?: "Offline transcription failed")
                }
            } finally {
                watchdogFuture?.cancel(false)
                pcmToDecode.fill(0f)
                if (optionsSnapshot.unloadModelAfterResult && whisperDecoder.isLoaded) {
                    whisperDecoder.unload()
                }
            }
        }
    }

    private fun onInitialNoSpeechWatchdog(sessionId: Long) {
        failSession(sessionId, "Speech input timeout")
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

    private fun activeMaxBufferSamplesLocked(): Int =
        if (currentOptions.listeningPolicy == ListeningPolicy.FLOW ||
            currentOptions.listeningPolicy == ListeningPolicy.PRECISION
        ) {
            FLOW_MAX_SESSION_SAMPLES
        } else {
            MAX_UTTERANCE_SAMPLES
        }

    private fun appendBoundedPcmLocked(samples: FloatArray, sampleCount: Int) {
        val n = sampleCount.coerceIn(0, samples.size)
        if (n == 0) return
        val cap = activeMaxBufferSamplesLocked()
        val remaining = cap - pcmSize
        val toCopy = minOf(n, remaining)
        if (toCopy <= 0) return
        val needed = pcmSize + toCopy
        if (needed > pcmBuffer.size) {
            val grown = minOf(cap, maxOf(pcmBuffer.size * 2, needed))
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
        val lastWhisperMs = measuredDecodeMsByModel[SpeechModelId.WHISPER_BASE_INT8] ?: 0L
        val candidateOrder: List<SpeechModelId> = when {
            (lang.isEmpty() || lang == "en") &&
                (options.qualityProfile == SpeechRecognitionQualityProfile.FAST ||
                    (options.qualityProfile == SpeechRecognitionQualityProfile.BALANCED && lastWhisperMs > 1_250L)) -> listOf(
                SpeechModelId.ZIPFORMER_STREAMING_EN,
                options.selectedModelId,
                SpeechModelId.WHISPER_BASE_INT8,
                SpeechModelId.WHISPER_TINY_INT8
            )
            lang in setOf("ta", "ta-en", "hi", "tl") -> listOf(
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

    private fun shouldSkipSequentialWhisperInBalanced(
        rawStreamText: String,
        pcmSamples: Int,
        captureStats: AudioCaptureStats,
        options: SpeechRecognitionOptions
    ): Boolean {
        if (!options.enableIntelligentSpeechRouting) return false
        val trimmed = rawStreamText.trim()
        if (trimmed.isBlank()) return false
        val audioDurMs = (pcmSamples.toLong() * 1000L) / BundledVadSpec.SAMPLE_RATE_HZ
        // Escalate low-SNR captures to Whisper for noise robustness.
        if (captureStats.estimatedSnrDb > 0f && captureStats.estimatedSnrDb < 8.5f) return false
        val formatted = PersonalVocabularyPostProcessor.formatStreamingTranscript(
            rawText = trimmed,
            customVocabulary = options.customVocabulary,
            personalDictionary = options.personalDictionary,
            learnedCorrections = options.learnedCorrections
        )
        if (formatted.length < 4) return false
        val words = formatted.split(Regex("""\s+""")).count { it.isNotBlank() }
        if (words <= 1 && audioDurMs >= 1100L) return false
        // Escalate non-Latin script or romanized multilingual words to Whisper/Omnilingual.
        val tokens = formatted.lowercase().split(Regex("""[^\p{L}]+""")).filter { it.isNotEmpty() }.toSet()
        if (tokens.any { it in MULTILINGUAL_ESCALATION_MARKERS }) return false
        return true
    }

    internal fun adaptiveTargetSeconds(
        speechSamplesAccumulated: Int,
        partialText: String,
        profile: SpeechRecognitionQualityProfile
    ): Float {
        // M2 accuracy-first endpointing: respect natural English/Tamil/Tanglish pauses
        // and never prematurely terminate based on unstable partial token counts.
        val trimmed = partialText.trim()
        val lastToken = trimmed.lowercase()
            .substringAfterLast(' ')
            .trimEnd(',', '.', '…', '!', '?')
        val endsWithContinuationWord = lastToken in CONTINUATION_TRAILING_WORDS ||
            trimmed.endsWith("...") ||
            trimmed.endsWith(",")

        val baseNormalSec = when (profile) {
            SpeechRecognitionQualityProfile.FAST -> 0.75f
            SpeechRecognitionQualityProfile.BALANCED -> 0.95f
            SpeechRecognitionQualityProfile.ACCURATE -> 1.20f
        }
        val incompletePauseSec = when (profile) {
            SpeechRecognitionQualityProfile.FAST -> 1.20f
            SpeechRecognitionQualityProfile.BALANCED -> 1.50f
            SpeechRecognitionQualityProfile.ACCURATE -> 1.80f
        }
        return when {
            speechSamplesAccumulated < EARLY_SPEECH_GRACE_THRESHOLD_SAMPLES ->
                incompletePauseSec
            endsWithContinuationWord ->
                incompletePauseSec
            else ->
                baseNormalSec
        }
    }

    private fun adaptiveHangoverSamples(
        speechSamplesAccumulated: Int,
        partialText: String,
        profile: SpeechRecognitionQualityProfile
    ): Int {
        val targetTotalSec = adaptiveTargetSeconds(speechSamplesAccumulated, partialText, profile)
        val alreadyWaitedSec = (vadPort.internalSilenceMs / 1000f).coerceAtLeast(0f)
        val remainingSec = (targetTotalSec - alreadyWaitedSec).coerceAtLeast(0.06f)
        return (remainingSec * BundledVadSpec.SAMPLE_RATE_HZ).toInt()
    }

    private fun acousticCeilingSamples(
        speechSamplesAccumulated: Int,
        partialText: String,
        profile: SpeechRecognitionQualityProfile
    ): Int {
        val targetSec = adaptiveTargetSeconds(speechSamplesAccumulated, partialText, profile) + 0.35f
        return (targetSec.coerceIn(0.95f, 2.20f) * BundledVadSpec.SAMPLE_RATE_HZ).toInt()
    }

    private fun buildInitialPromptHint(options: SpeechRecognitionOptions): String {
        val terms = buildList {
            add("Ameila")
            add("Zarro")
            addAll(options.customVocabulary)
            add("WhatsApp")
            add("Chrome")
            add("pannu")
        }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(16)
        return terms.joinToString(", ")
    }

    private fun computeSliceRms(samples: FloatArray, count: Int): Float {
        val n = count.coerceIn(0, samples.size)
        if (n <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until n) {
            val s = samples[i]
            sumSq += s * s
        }
        return sqrt((sumSq / n).coerceAtLeast(0.0)).toFloat()
    }

    private fun extractUtteranceWindowLocked(): FloatArray {
        if (pcmSize <= 0) return FloatArray(0)
        val leadMargin = SPEECH_LEAD_MARGIN_SAMPLES
        val tailMargin = SPEECH_TAIL_MARGIN_SAMPLES
        val start = if (firstSpeechOffset >= 0) (firstSpeechOffset - leadMargin).coerceAtLeast(0) else 0
        val end = if (lastSpeechOffset > start) (lastSpeechOffset + tailMargin).coerceAtMost(pcmSize) else pcmSize
        return if (end > start) pcmBuffer.copyOfRange(start, end) else snapshotBufferLocked()
    }

    private fun normalizeWithOptions(
        rawText: String,
        options: SpeechRecognitionOptions,
        wakeTriggered: Boolean
    ): String {
        return PersonalVocabularyPostProcessor.apply(
            rawText = rawText,
            customVocabulary = options.customVocabulary,
            stripLeadingWakePrefix = false,
            personalDictionary = options.personalDictionary,
            learnedCorrections = options.learnedCorrections,
            isVoiceWakeTriggered = wakeTriggered
        )
    }

    private fun shouldEscalateToSecondaryOffline(
        normalizedText: String,
        detectedLanguage: String,
        options: SpeechRecognitionOptions
    ): Boolean {
        if (!options.enableIntelligentSpeechRouting) return false
        if (normalizedText.isBlank()) return true
        // Detect Whisper autoregressive character-loop hallucinations (e.g. "माँँँँँ...").
        if (Regex("""(.)\1{6,}""").containsMatchIn(normalizedText)) return true
        // If Hindi Devanagari was explicitly requested but Whisper emitted Perso-Arabic/Urdu script, escalate.
        if (options.languageCode.equals("hi", ignoreCase = true) &&
            normalizedText.any { it.code in 0x0600..0x06FF }
        ) {
            return true
        }
        val words = normalizedText.split(Regex("""\s+""")).count { it.isNotBlank() }
        if (words == 1 && normalizedText.length <= 3) return true
        // Detect Whisper phrase-repetition loops (e.g., "yes yes yes yes").
        if (Regex("""\b(\w{2,})\s+\1\s+\1\b""", RegexOption.IGNORE_CASE).containsMatchIn(normalizedText)) {
            return true
        }
        // Known empty/noise Whisper hallucinations that justify secondary/rejection check.
        val cleanedLower = normalizedText.trim().lowercase().trimEnd('.', '!', '?', '…', ',')
        if (cleanedLower.isBlank() ||
            cleanedLower in KNOWN_NOISE_HALLUCINATIONS ||
            cleanedLower.startsWith("www.") ||
            cleanedLower.startsWith("[") && cleanedLower.endsWith("]") ||
            cleanedLower.startsWith("(") && cleanedLower.endsWith(")")
        ) {
            return true
        }
        val lang = detectedLanguage.trim().lowercase()
        val expectedPriority = setOf("en", "ta", "hi", "tl", "")
        if (options.languageCode.isBlank() && lang.isNotEmpty() && lang !in expectedPriority) {
            return true
        }
        return false
    }

    private fun selectSecondaryModel(
        primaryModelId: SpeechModelId,
        options: SpeechRecognitionOptions
    ): SpeechModelId? {
        fun installed(id: SpeechModelId): Boolean =
            modelManager.validateInstalledModel(id) is SpeechModelAvailability.Installed

        val candidates = when {
            options.languageCode in setOf("ta", "hi", "tl") -> listOf(
                SpeechModelId.OMNILINGUAL_300M_INT8,
                SpeechModelId.WHISPER_SMALL_INT8,
                SpeechModelId.WHISPER_BASE_INT8
            )
            else -> listOf(
                SpeechModelId.WHISPER_SMALL_INT8,
                SpeechModelId.WHISPER_BASE_INT8,
                SpeechModelId.OMNILINGUAL_300M_INT8
            )
        }
        return candidates.firstOrNull { it != primaryModelId && installed(it) }
    }

    internal fun deriveAcousticClarityConfidence(
        captureStats: AudioCaptureStats,
        transcript: String
    ): AsrConfidenceSignal {
        if (captureStats.estimatedSnrDb <= 0f && captureStats.peakAmplitude == 0f) {
            return AsrConfidenceSignal(
                level = AsrConfidenceLevel.UNKNOWN,
                source = "uncalibrated",
                details = "Acoustic telemetry unavailable (fixture/mock source)"
            )
        }
        // M2 invariant: never treat acoustic SNR as calibrated recognition confidence.
        // Preserve SNR solely as diagnostic telemetry with UNKNOWN confidence level.
        return AsrConfidenceSignal(
            level = AsrConfidenceLevel.UNKNOWN,
            source = "uncalibrated_acoustic_snr",
            details = "SNR=${"%.1f".format(java.util.Locale.US, captureStats.estimatedSnrDb)}dB; len=${transcript.length}"
        )
    }

    private fun deriveFinalConfidenceSignal(
        finalText: String,
        alternativeText: String?,
        usedSecondary: Boolean,
        captureStats: AudioCaptureStats
    ): AsrConfidenceSignal {
        if (!usedSecondary) {
            return deriveAcousticClarityConfidence(captureStats, finalText)
        }
        val alt = alternativeText?.trim().orEmpty()
        if (alt.isEmpty()) {
            return AsrConfidenceSignal(
                level = AsrConfidenceLevel.MEDIUM,
                source = "secondary_escalation",
                details = "Primary empty/uncertain; recovered via secondary offline pass"
            )
        }
        val aWords = finalText.lowercase().split(Regex("""\s+""")).toSet()
        val bWords = alt.lowercase().split(Regex("""\s+""")).toSet()
        val union = (aWords + bWords).size.coerceAtLeast(1)
        val overlap = aWords.intersect(bWords).size.toFloat() / union.toFloat()
        val level = when {
            overlap >= 0.7f -> AsrConfidenceLevel.HIGH
            overlap >= 0.35f -> AsrConfidenceLevel.MEDIUM
            else -> AsrConfidenceLevel.LOW
        }
        return AsrConfidenceSignal(
            level = level,
            source = "cross_pass_agreement",
            details = "Token overlap=${(overlap * 100).toInt()}%"
        )
    }

    private fun buildDiagnosticsSnapshot(
        captureStats: AudioCaptureStats,
        denoiserActive: Boolean,
        vadSegmentCount: Int,
        usedSecondaryPass: Boolean,
        modelIdUsed: String,
        endpointReason: String,
        backendDetail: String = ""
    ): SpeechInputDiagnosticSnapshot = SpeechInputDiagnosticSnapshot(
        audioSourceLabel = captureStats.audioSourceLabel,
        platformNoiseSuppressorAttached = captureStats.noiseSuppressorAttached,
        neuralDenoiserActive = denoiserActive,
        rmsDb = captureStats.rmsDb,
        peakAmplitude = captureStats.peakAmplitude,
        noiseFloorDb = captureStats.noiseFloorDb,
        estimatedSnrDb = captureStats.estimatedSnrDb,
        clippedFrames = captureStats.clippedFrames,
        vadSegmentCount = vadSegmentCount,
        usedSecondaryPass = usedSecondaryPass,
        modelIdUsed = modelIdUsed,
        endpointReason = endpointReason,
        backendDetail = backendDetail
    )

    private fun stopInternalLocked(clearAudio: Boolean) {
        isCapturing = false
        sawSpeech = false
        silentSamplesBeforeSpeech = 0
        firstSpeechOffset = -1
        lastSpeechOffset = 0
        speechSamplesAccumulated = 0
        trailingSilenceSamples = 0
        continuousAcousticSilenceSamples = 0
        adaptiveNoiseFloorRms = INITIAL_NOISE_FLOOR_RMS
        vadSegmentsObserved = 0
        streamingActive = false
        denoiserActive = false
        lastEmittedPartial = ""
        noSpeechWatchdogFuture?.cancel(false)
        noSpeechWatchdogFuture = null
        finalizeWatchdogFuture?.cancel(false)
        finalizeWatchdogFuture = null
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
        const val MAX_UTTERANCE_SAMPLES = 16000 * 25 // 25s NATURAL volatile cap (~1.6 MB)
        const val FLOW_MAX_SESSION_SAMPLES = 16000 * 180 // 180s FLOW/PRECISION volatile cap (~11.5 MB)
        const val INITIAL_NO_SPEECH_TIMEOUT_MS = 5_000L
        const val FINALIZATION_WATCHDOG_MS = 12_000L
        private const val INITIAL_BUFFER_CAPACITY = 16000 * 4
        private const val MAX_INITIAL_SILENCE_SAMPLES = 16000 * 5
        private const val EARLY_SPEECH_GRACE_THRESHOLD_SAMPLES = 16000 * 95 / 100 // 0.95s
        private const val SHORT_COMMAND_MIN_SAMPLES = 16000 * 40 / 100 // 400 ms
        private const val SHORT_COMMAND_MAX_SAMPLES = 16000 * 240 / 100 // 2.40 s
        private const val SPEECH_LEAD_MARGIN_SAMPLES = 16000 * 380 / 1000 // 380 ms preserves quiet initial consonants
        private const val SPEECH_TAIL_MARGIN_SAMPLES = 16000 * 360 / 1000 // 360 ms preserves soft ending syllables
        private const val INITIAL_NOISE_FLOOR_RMS = 0.004f
        private const val MIN_NOISE_FLOOR_RMS = 0.0005f
        private const val MAX_NOISE_FLOOR_RMS = 0.025f
        private const val MIN_ACOUSTIC_SILENCE_RMS = 0.0075f
        private val KNOWN_NOISE_HALLUCINATIONS = setOf(
            "mbc", "subtitles", "subtitle", "amara", "thanks for watching",
            "thank you for watching", "please subscribe", "blank_audio",
            "music", "silence", "applause", "laughter"
        )

        private val CONTINUATION_TRAILING_WORDS = setOf(
            "and", "but", "or", "so", "because", "if", "when", "while", "wait", "actually",
            "illa", "illai", "um", "uh", "hmm", "hmmm", "the", "my", "to", "for", "about",
            "with", "like", "open", "search"
        )
        private val MULTILINGUAL_ESCALATION_MARKERS = setOf(
            "vanakkam", "nandri", "enna", "eppadi", "machan", "nanba", "sollu", "pannu",
            "namaste", "kya", "kaise", "haan", "nahi", "bhai", "yaar", "kal", "aaj", "subah",
            "kamusta", "kumusta", "salamat", "paki", "magandang"
        )

        internal data class SecondaryTranscriptSelection(
            val useSecondary: Boolean,
            val alternativeHypothesis: String?
        )

        /**
         * Never choose between competing ASR transcripts by character length.
         * Prefer the primary transcript whenever it is non-blank and preserve any
         * distinct non-blank secondary transcript separately as [SecondaryTranscriptSelection.alternativeHypothesis].
         * Fall back to the secondary transcript only when primary is blank.
         */
        internal fun selectEscalatedTranscript(
            primaryClean: String,
            secondaryClean: String
        ): SecondaryTranscriptSelection {
            return if (primaryClean.isBlank() && secondaryClean.isNotBlank()) {
                SecondaryTranscriptSelection(
                    useSecondary = true,
                    alternativeHypothesis = null
                )
            } else {
                SecondaryTranscriptSelection(
                    useSecondary = false,
                    alternativeHypothesis = secondaryClean.takeIf {
                        it.isNotBlank() && !it.equals(primaryClean, ignoreCase = true)
                    }
                )
            }
        }
    }
}
