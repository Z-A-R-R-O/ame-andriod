package com.opendroid.ai.core.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import com.opendroid.ai.core.aora.AoraEnergyMetrics
import com.opendroid.ai.core.aora.AoraEnergyVadGate
import com.opendroid.ai.core.aora.AoraStrictSignalVerifier
import com.opendroid.ai.core.aora.OwnerVoiceProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.sqrt

/**
 * Local offline wake-word detector implementing [WakeWordEnginePort] for [AudioSessionCoordinator].
 *
 * Replaces cloud speech-recognizer looping with volatile, bounded in-memory PCM capture and
 * streaming keyword inference, strict session-token guards, duplicate suppression cooldown, and
 * fail-closed permission/model verification.
 */
class LocalWakeWordDetector(
    private val audioSource: WakeAudioCaptureSource,
    private val kwsEngine: KeywordSpotterEngine,
    private val hasMicPermission: () -> Boolean,
    private val isMicOff: () -> Boolean = { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val clockNanos: () -> Long = { System.nanoTime() },
    initialConfig: WakeEngineConfig = WakeEngineConfig(),
    private val vadGateEnabled: Boolean = false,
    private val signalVerificationEnabled: Boolean = false,
    initialSpeakerGuardEnabled: Boolean = false,
    initialSpeakerProfile: OwnerVoiceProfile? = null
) : WakeWordEnginePort {

    constructor(
        context: Context,
        kwsEngine: KeywordSpotterEngine = SherpaOnnxWakeEngine(context),
        audioSource: WakeAudioCaptureSource = AndroidWakeAudioSource(context),
        initialConfig: WakeEngineConfig = WakeEngineConfig(),
        vadGateEnabled: Boolean = true,
        signalVerificationEnabled: Boolean = true
    ) : this(
        audioSource = audioSource,
        kwsEngine = kwsEngine,
        hasMicPermission = {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        },
        isMicOff = { AlwaysAliveHealthStore.isMicOff(context) },
        initialConfig = initialConfig,
        vadGateEnabled = vadGateEnabled,
        signalVerificationEnabled = signalVerificationEnabled
    )

    private fun isMicOffFailClosed(): Boolean =
        runCatching { isMicOff() }.getOrDefault(true)

    private fun hasMicPermissionFailClosed(): Boolean =
        runCatching { hasMicPermission() }.getOrDefault(false)

    private val lock = ReentrantLock()
    private val boundedBuffer = BoundedPcmRingBuffer(WakeModelSpec.RING_BUFFER_CAPACITY_SAMPLES)
    private val vadGate = AoraEnergyVadGate()

    private var config: WakeEngineConfig = initialConfig
    private var activeSessionId: Long = 0L
    private var isListening = false
    private var lastTriggerTimeMs: Long = -1L
    private var standbyStartedAtMs: Long = 0L
    @Volatile
    private var selfOutputPlaybackActive: Boolean = false
    private var speakerGuardEnabled: Boolean = initialSpeakerGuardEnabled
    private var speakerProfile: OwnerVoiceProfile? = initialSpeakerProfile

    // Rolling recent acoustic window (~800ms) so strict verification does not judge a
    // post-keyword trailing-blank frame as silent after Sherpa finishes decoding.
    private var recentPeakRms: Float = 0f
    private var recentPeakRmsAgeFrames: Int = 0
    private var recentPeakSamples: FloatArray = FloatArray(0)
    private var recentPeakVoicedFrames: Int = 0
    private var wasVadActiveLastFrame: Boolean = false
    private var diagHeartbeatCounter: Int = 0

    private var onWakeDetectedCallback: (() -> Unit)? = null
    private var onFailureCallback: ((String) -> Unit)? = null
    private var lastTriggerAudioTail: FloatArray? = null

    private val _diagnostics = MutableStateFlow(WakeDiagnostics())
    val diagnostics: StateFlow<WakeDiagnostics> = _diagnostics.asStateFlow()

    private val _aoraMetrics = MutableStateFlow(AoraEnergyMetrics())
    val aoraMetrics: StateFlow<AoraEnergyMetrics> = _aoraMetrics.asStateFlow()

    override fun setSelfOutputPlaybackActive(active: Boolean) {
        selfOutputPlaybackActive = active
        if (active) {
            lock.lock()
            try {
                runCatching { kwsEngine.resetStream() }
            } finally {
                lock.unlock()
            }
        }
    }

    override fun currentAoraMetrics(): AoraEnergyMetrics = _aoraMetrics.value

    fun updateSpeakerGuard(enabled: Boolean, profile: OwnerVoiceProfile?) {
        lock.lock()
        try {
            speakerGuardEnabled = enabled
            speakerProfile = profile
        } finally {
            lock.unlock()
        }
    }

    /**
     * Updates phrase mode, pronunciation, sensitivity, and cooldown cleanly.
     * Takes effect immediately on next start (or next streaming session if restarted).
     */
    fun updateConfig(nextConfig: WakeEngineConfig) {
        lock.lock()
        try {
            if (config == nextConfig) return
            config = nextConfig
            if (!isListening && kwsEngine.isInitialized) {
                kwsEngine.release()
                _diagnostics.value = _diagnostics.value.copy(modelReady = false)
            }
        } finally {
            lock.unlock()
        }
    }

    override fun startListening(onWakeDetected: () -> Unit, onFailure: (String) -> Unit) {
        var sessionId = 0L
        var currentConfig = WakeEngineConfig()
        lock.lock()
        try {
            if (isMicOffFailClosed()) {
                stopListeningInternalLocked()
                _diagnostics.value = _diagnostics.value.copy(
                    modelReady = kwsEngine.isInitialized,
                    lastError = "Microphone is turned off"
                )
                onFailure("Microphone is turned off")
                return
            }
            if (!hasMicPermissionFailClosed()) {
                stopListeningInternalLocked()
                _diagnostics.value = _diagnostics.value.copy(
                    modelReady = kwsEngine.isInitialized,
                    lastError = "Microphone permission required"
                )
                onFailure("Microphone permission required")
                return
            }

            // Always reset previous capture before re-arming a new session.
            stopListeningInternalLocked()

            standbyStartedAtMs = clockMs()
            activeSessionId += 1L
            sessionId = activeSessionId
            onWakeDetectedCallback = onWakeDetected
            onFailureCallback = onFailure
            currentConfig = config
        } finally {
            lock.unlock()
        }

        val initResult = kwsEngine.initialize(currentConfig)
        if (initResult.isFailure) {
            val message = initResult.exceptionOrNull()?.message ?: "Wake engine initialization failed"
            lock.lock()
            val failureCb = if (sessionId == activeSessionId) {
                onFailureCallback.also { stopListeningInternalLocked() }
            } else {
                null
            }
            if (sessionId == activeSessionId || !isListening) {
                _diagnostics.value = _diagnostics.value.copy(
                    modelReady = false,
                    lastError = message
                )
            }
            lock.unlock()
            failureCb?.invoke(message)
            return
        }

        lock.lock()
        try {
            if (sessionId != activeSessionId) {
                // Session was cancelled while initializing engine.
                return
            }
            kwsEngine.resetStream()
            boundedBuffer.clear()
            isListening = true
            _diagnostics.value = _diagnostics.value.copy(
                modelReady = true,
                initTimeMs = kwsEngine.initDurationMs,
                lastError = null,
                bufferedSamples = 0
            )
        } finally {
            lock.unlock()
        }

        val started = audioSource.start(
            sampleRateHz = WakeModelSpec.SAMPLE_RATE_HZ,
            chunkSamples = WakeModelSpec.CHUNK_SAMPLES,
            onChunk = { samples, sampleCount ->
                processCapturedChunk(sessionId, samples, sampleCount)
            },
            onError = { err ->
                diagLog("STAGE=MIC_ERROR err=$err")
                handleSourceError(sessionId, err)
            }
        )

        if (started) {
            diagLog(
                "STAGE=LISTENING_STARTED session=$sessionId phraseMode=${currentConfig.phraseMode} " +
                    "sensitivity=${currentConfig.sensitivity}(score=${currentConfig.sensitivity.keywordsScore},thresh=${currentConfig.sensitivity.keywordsThreshold}) " +
                    "pron=${currentConfig.pronunciation} initMs=${kwsEngine.initDurationMs}"
            )
            _aoraMetrics.value = _aoraMetrics.value.copy(
                pipelineStage = "SENTINEL_STANDBY",
                lastRejectionReason = null
            )
        } else {
            diagLog("STAGE=MIC_START_FAILED session=$sessionId")
            var failureCb: ((String) -> Unit)? = null
            lock.lock()
            try {
                if (sessionId == activeSessionId && isListening) {
                    failureCb = onFailureCallback
                    stopListeningInternalLocked()
                    _diagnostics.value = _diagnostics.value.copy(
                        lastError = "Microphone capture failed to start",
                        bufferedSamples = 0
                    )
                }
            } finally {
                lock.unlock()
            }
            audioSource.abortParkedHandoff()
            audioSource.stop()
            failureCb?.invoke("Microphone capture failed to start")
        }
    }

    /**
     * Feeds a captured audio chunk through the bounded RAM buffer and local KWS model.
     * Callable directly in tests without starting Android AudioRecord hardware.
     */
    internal fun processCapturedChunk(
        sessionId: Long,
        samples: FloatArray,
        sampleCount: Int = samples.size
    ) {
        var callbackToInvoke: (() -> Unit)? = null
        var failureCallbackToInvoke: ((String) -> Unit)? = null
        var failureMessage: String? = null
        var shouldParkForHandoff = false
        var shouldAbortAndStop = false

        lock.lock()
        try {
            if (!isListening || sessionId != activeSessionId) {
                return
            }
            if (isMicOffFailClosed()) {
                failureCallbackToInvoke = onFailureCallback
                failureMessage = "Microphone is turned off"
                stopListeningInternalLocked()
                shouldAbortAndStop = true
                _diagnostics.value = _diagnostics.value.copy(lastError = failureMessage)
            } else if (!hasMicPermissionFailClosed()) {
                failureCallbackToInvoke = onFailureCallback
                failureMessage = "Microphone permission revoked"
                stopListeningInternalLocked()
                shouldAbortAndStop = true
                _diagnostics.value = _diagnostics.value.copy(lastError = failureMessage)
            } else if (selfOutputPlaybackActive) {
                // Hard self-echo suppression while AME output audio is playing.
                kwsEngine.resetStream()
                val frameRms = computeRms(samples, sampleCount)
                val prevMetrics = _aoraMetrics.value
                val totalCaptured = prevMetrics.totalFramesCaptured + 1L
                val skipped = prevMetrics.kwsFramesSkippedByVad + 1L
                val echoCount = if (frameRms >= AoraEnergyVadGate.DEFAULT_MIN_SPEECH_RMS) {
                    prevMetrics.suppressedEchoCount + 1L
                } else {
                    prevMetrics.suppressedEchoCount
                }
                _aoraMetrics.value = prevMetrics.copy(
                    totalFramesCaptured = totalCaptured,
                    kwsFramesSkippedByVad = skipped,
                    vadSilenceSkipPercent = ((skipped * 100L) / totalCaptured.coerceAtLeast(1L)).toInt(),
                    lastFrameRms = frameRms,
                    peakAmplitude = computePeak(samples, sampleCount),
                    vadActive = false,
                    pipelineStage = "ECHO_GUARD",
                    waveformBins = computeWaveformBins(samples, sampleCount),
                    suppressedEchoCount = echoCount,
                    standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                )
            } else {
                boundedBuffer.write(samples, sampleCount)
                val frameRms = computeRms(samples, sampleCount)
                val framePeak = computePeak(samples, sampleCount)
                val waveBins = computeWaveformBins(samples, sampleCount)
                if (frameRms >= recentPeakRms || recentPeakRmsAgeFrames >= 8) {
                    recentPeakRms = frameRms
                    recentPeakRmsAgeFrames = 0
                    recentPeakSamples = samples.copyOf(sampleCount.coerceIn(0, samples.size))
                } else {
                    recentPeakRmsAgeFrames += 1
                }
                val framesToFeed = if (vadGateEnabled) {
                    vadGate.processFrame(samples, sampleCount)
                } else {
                    listOf(samples.copyOf(sampleCount.coerceIn(0, samples.size)))
                }
                val curVoiced = vadGate.consecutiveActiveFrames()
                recentPeakVoicedFrames = maxOf(curVoiced, if (recentPeakRmsAgeFrames < 8) recentPeakVoicedFrames else 0)
                val noiseFloorNow = vadGate.currentNoiseFloorRms()
                val gateThresholdNow = vadGate.currentGateThresholdRms()
                val vadNowActive = framesToFeed.isNotEmpty()
                if (vadNowActive != wasVadActiveLastFrame) {
                    wasVadActiveLastFrame = vadNowActive
                    diagLog(
                        "STAGE=${if (vadNowActive) "VAD_ACTIVE" else "VAD_IDLE"} rms=${"%.4f".format(frameRms)} " +
                            "peak=${"%.4f".format(framePeak)} floor=${"%.4f".format(noiseFloorNow)} gate=${"%.4f".format(gateThresholdNow)} batch=${framesToFeed.size}"
                    )
                }
                diagHeartbeatCounter += 1
                if (diagHeartbeatCounter >= 20) {
                    diagHeartbeatCounter = 0
                    diagLog(
                        "STAGE=PCM_HEARTBEAT rms=${"%.4f".format(frameRms)} peak=${"%.4f".format(framePeak)} " +
                            "floor=${"%.4f".format(noiseFloorNow)} vad=$vadNowActive kwsFed=${_aoraMetrics.value.kwsFramesExecuted}"
                    )
                }

                if (framesToFeed.isEmpty()) {
                    val prevMetrics = _aoraMetrics.value
                    val totalCaptured = prevMetrics.totalFramesCaptured + 1L
                    val skipped = prevMetrics.kwsFramesSkippedByVad + 1L
                    _aoraMetrics.value = prevMetrics.copy(
                        totalFramesCaptured = totalCaptured,
                        kwsFramesSkippedByVad = skipped,
                        vadSilenceSkipPercent = ((skipped * 100L) / totalCaptured.coerceAtLeast(1L)).toInt(),
                        lastFrameRms = frameRms,
                        peakAmplitude = framePeak,
                        adaptiveNoiseFloorRms = noiseFloorNow,
                        vadGateThresholdRms = gateThresholdNow,
                        vadActive = false,
                        pipelineStage = "VAD_SKIP",
                        waveformBins = waveBins,
                        lastFrameLatencyMs = 0.0,
                        standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                    )
                    _diagnostics.value = _diagnostics.value.copy(bufferedSamples = boundedBuffer.size())
                } else {
                    val t0 = clockNanos()
                    val matchedResult = runCatching {
                        var hit: String? = null
                        for (frame in framesToFeed) {
                            val res = kwsEngine.acceptAudioChunk(frame, frame.size, WakeModelSpec.SAMPLE_RATE_HZ)
                            if (res != null) {
                                hit = res
                                break
                            }
                        }
                        hit
                    }
                    if (matchedResult.isFailure) {
                        val err = matchedResult.exceptionOrNull()?.message ?: "unknown error"
                        failureCallbackToInvoke = onFailureCallback
                        failureMessage = "Wake inference failure: $err"
                        stopListeningInternalLocked()
                        shouldAbortAndStop = true
                        _diagnostics.value = _diagnostics.value.copy(
                            lastError = failureMessage,
                            bufferedSamples = 0
                        )
                    } else {
                        val elapsedMs = ((clockNanos() - t0) / 1_000_000.0).coerceAtLeast(0.0)
                        val matched = matchedResult.getOrNull()
                        val prev = _diagnostics.value
                        val prevMetrics = _aoraMetrics.value
                        val totalCaptured = prevMetrics.totalFramesCaptured + 1L
                        val executedFrames = prevMetrics.kwsFramesExecuted + framesToFeed.size.toLong()
                        val skipPct = ((prevMetrics.kwsFramesSkippedByVad * 100L) / totalCaptured.coerceAtLeast(1L)).toInt()
                        val updatedFrames = prev.framesProcessed + 1L
                        val updatedPeak = maxOf(prev.peakFrameInferenceMs, elapsedMs)
                        val peakMetricsLatency = maxOf(prevMetrics.peakFrameLatencyMs, elapsedMs)

                        if (matched != null) {
                            val now = clockMs()
                            val withinCooldown = lastTriggerTimeMs >= 0L && (now - lastTriggerTimeMs) < config.cooldownMs
                            val verification = if (signalVerificationEnabled && vadGateEnabled) {
                                val verifySamples = if (recentPeakRms > frameRms && recentPeakSamples.isNotEmpty()) {
                                    recentPeakSamples
                                } else {
                                    samples
                                }
                                AoraStrictSignalVerifier.verify(
                                    matchedTag = matched,
                                    samples = verifySamples,
                                    sampleCount = verifySamples.size,
                                    noiseFloorRms = vadGate.currentNoiseFloorRms(),
                                    consecutiveActiveFrames = maxOf(vadGate.consecutiveActiveFrames(), recentPeakVoicedFrames),
                                    vadGateActive = true,
                                    speakerProfile = speakerProfile,
                                    enableSpeakerGuard = speakerGuardEnabled
                                )
                            } else {
                                null
                            }

                            if (verification != null && !verification.accepted) {
                                val rejectMsg = verification.rejectionReason ?: "Strict signal check rejected"
                                diagLog("STAGE=VERIFIER_REJECTED phrase=$matched reason=$rejectMsg rms=${"%.4f".format(verification.rms)} snr=${"%.2f".format(verification.snrRatio)}")
                                kwsEngine.resetStream()
                                _diagnostics.value = prev.copy(
                                    framesProcessed = updatedFrames,
                                    lastFrameInferenceMs = elapsedMs,
                                    peakFrameInferenceMs = updatedPeak,
                                    suppressedDuplicateCount = prev.suppressedDuplicateCount + 1L,
                                    lastSuppressedReason = rejectMsg,
                                    bufferedSamples = boundedBuffer.size()
                                )
                                _aoraMetrics.value = prevMetrics.copy(
                                    totalFramesCaptured = totalCaptured,
                                    kwsFramesExecuted = executedFrames,
                                    vadSilenceSkipPercent = skipPct,
                                    lastFrameRms = frameRms,
                                    peakAmplitude = framePeak,
                                    adaptiveNoiseFloorRms = noiseFloorNow,
                                    vadGateThresholdRms = gateThresholdNow,
                                    vadActive = true,
                                    pipelineStage = "REJECTED",
                                    lastDetectedPhrase = matched,
                                    lastRejectionReason = rejectMsg,
                                    waveformBins = waveBins,
                                    lastFrameLatencyMs = elapsedMs,
                                    peakFrameLatencyMs = peakMetricsLatency,
                                    suppressedStrictVerificationCount = prevMetrics.suppressedStrictVerificationCount + 1L,
                                    standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                                )
                            } else if (withinCooldown) {
                                val cdMsg = "Cooldown (${config.cooldownMs} ms)"
                                diagLog("STAGE=COOLDOWN_REJECTED phrase=$matched reason=$cdMsg")
                                kwsEngine.resetStream()
                                _diagnostics.value = prev.copy(
                                    framesProcessed = updatedFrames,
                                    lastFrameInferenceMs = elapsedMs,
                                    peakFrameInferenceMs = updatedPeak,
                                    suppressedDuplicateCount = prev.suppressedDuplicateCount + 1L,
                                    lastSuppressedReason = cdMsg,
                                    bufferedSamples = boundedBuffer.size()
                                )
                                _aoraMetrics.value = prevMetrics.copy(
                                    totalFramesCaptured = totalCaptured,
                                    kwsFramesExecuted = executedFrames,
                                    vadSilenceSkipPercent = skipPct,
                                    lastFrameRms = frameRms,
                                    peakAmplitude = framePeak,
                                    adaptiveNoiseFloorRms = noiseFloorNow,
                                    vadGateThresholdRms = gateThresholdNow,
                                    vadActive = true,
                                    pipelineStage = "COOLDOWN",
                                    lastDetectedPhrase = matched,
                                    lastRejectionReason = cdMsg,
                                    waveformBins = waveBins,
                                    lastFrameLatencyMs = elapsedMs,
                                    peakFrameLatencyMs = peakMetricsLatency,
                                    suppressedCooldownCount = prevMetrics.suppressedCooldownCount + 1L,
                                    standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                                )
                            } else {
                                lastTriggerTimeMs = now
                                callbackToInvoke = onWakeDetectedCallback
                                lastTriggerAudioTail?.fill(0f)
                                lastTriggerAudioTail = boundedBuffer.snapshotTailAndClear(config.preRollSamples)
                                stopListeningInternalLocked()
                                shouldParkForHandoff = true
                                val wakeRms = verification?.rms ?: maxOf(frameRms, recentPeakRms)
                                val wakeSnr = verification?.snrRatio ?: 1f
                                diagLog("STAGE=WAKE_TRIGGERED phrase=$matched rms=${"%.4f".format(wakeRms)} snr=${"%.2f".format(wakeSnr)} kwsMs=${"%.2f".format(elapsedMs)}")
                                _diagnostics.value = prev.copy(
                                    framesProcessed = updatedFrames,
                                    lastFrameInferenceMs = elapsedMs,
                                    peakFrameInferenceMs = updatedPeak,
                                    detectionsCount = prev.detectionsCount + 1L,
                                    lastDetectedPhrase = matched,
                                    lastError = null,
                                    bufferedSamples = 0,
                                    lastWakeRms = wakeRms,
                                    lastWakeSnrRatio = wakeSnr
                                )
                                _aoraMetrics.value = prevMetrics.copy(
                                    totalFramesCaptured = totalCaptured,
                                    kwsFramesExecuted = executedFrames,
                                    vadSilenceSkipPercent = skipPct,
                                    lastFrameRms = frameRms,
                                    peakAmplitude = framePeak,
                                    adaptiveNoiseFloorRms = noiseFloorNow,
                                    vadGateThresholdRms = gateThresholdNow,
                                    vadActive = true,
                                    pipelineStage = "WAKE_TRIGGERED",
                                    lastDetectedPhrase = matched,
                                    lastRejectionReason = null,
                                    waveformBins = waveBins,
                                    lastFrameLatencyMs = elapsedMs,
                                    peakFrameLatencyMs = peakMetricsLatency,
                                    detectionsCount = prevMetrics.detectionsCount + 1L,
                                    standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                                )
                            }
                        } else {
                            _diagnostics.value = prev.copy(
                                framesProcessed = updatedFrames,
                                lastFrameInferenceMs = elapsedMs,
                                peakFrameInferenceMs = updatedPeak,
                                bufferedSamples = boundedBuffer.size()
                            )
                            _aoraMetrics.value = prevMetrics.copy(
                                totalFramesCaptured = totalCaptured,
                                kwsFramesExecuted = executedFrames,
                                vadSilenceSkipPercent = skipPct,
                                lastFrameRms = frameRms,
                                peakAmplitude = framePeak,
                                adaptiveNoiseFloorRms = noiseFloorNow,
                                vadGateThresholdRms = gateThresholdNow,
                                vadActive = true,
                                pipelineStage = "KWS_EVALUATING",
                                waveformBins = waveBins,
                                lastFrameLatencyMs = elapsedMs,
                                peakFrameLatencyMs = peakMetricsLatency,
                                standbyUptimeMs = (clockMs() - standbyStartedAtMs).coerceAtLeast(0L)
                            )
                        }
                    }
                }
            }
        } finally {
            lock.unlock()
        }

        if (shouldAbortAndStop) {
            audioSource.abortParkedHandoff()
            audioSource.stop()
        } else if (shouldParkForHandoff) {
            audioSource.parkForImmediateHandoff()
        }
        val msg = failureMessage
        if (msg != null) {
            failureCallbackToInvoke?.invoke(msg)
        } else {
            callbackToInvoke?.invoke()
        }
    }

    /** Synchronously closes local capture hardware (used for cross-process sentinel wake handoff). */
    fun releaseCaptureHardwareSync() {
        audioSource.abortParkedHandoff()
        audioSource.stop()
    }

    private fun handleSourceError(sessionId: Long, errorMessage: String) {
        var failCb: ((String) -> Unit)? = null
        lock.lock()
        try {
            if (sessionId != activeSessionId || !isListening) return
            failCb = onFailureCallback
            stopListeningInternalLocked()
            _diagnostics.value = _diagnostics.value.copy(lastError = errorMessage, bufferedSamples = 0)
        } finally {
            lock.unlock()
        }
        audioSource.abortParkedHandoff()
        audioSource.stop()
        failCb?.invoke(errorMessage)
    }

    override fun consumeLastWakeAudioTail(): FloatArray? {
        lock.lock()
        return try {
            lastTriggerAudioTail.also { lastTriggerAudioTail = null }
        } finally {
            lock.unlock()
        }
    }

    override fun stopListening() {
        lock.lock()
        try {
            lastTriggerAudioTail?.fill(0f)
            lastTriggerAudioTail = null
            stopListeningInternalLocked()
        } finally {
            lock.unlock()
        }
        audioSource.abortParkedHandoff()
        audioSource.stop()
    }

    override fun releaseResources() {
        destroy()
    }

    override fun destroy() {
        lock.lock()
        try {
            stopListeningInternalLocked()
        } finally {
            lock.unlock()
        }
        audioSource.stop()
        lock.lock()
        try {
            kwsEngine.release()
            _diagnostics.value = _diagnostics.value.copy(modelReady = false, bufferedSamples = 0)
        } finally {
            lock.unlock()
        }
    }

    private fun stopListeningInternalLocked() {
        isListening = false
        activeSessionId += 1L
        onWakeDetectedCallback = null
        onFailureCallback = null
        boundedBuffer.clear()
        vadGate.reset()
        recentPeakRms = 0f
        recentPeakRmsAgeFrames = 0
        recentPeakSamples = FloatArray(0)
        recentPeakVoicedFrames = 0
        runCatching { kwsEngine.resetStream() }
        _diagnostics.value = _diagnostics.value.copy(bufferedSamples = 0)
    }

    private fun computeRms(samples: FloatArray, sampleCount: Int): Float {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = samples[i]
            sumSq += v * v
        }
        return sqrt((sumSq / count).coerceAtLeast(1e-12)).toFloat()
    }

    private fun computePeak(samples: FloatArray, sampleCount: Int): Float {
        val count = sampleCount.coerceIn(0, samples.size)
        var peak = 0f
        for (i in 0 until count) {
            val a = kotlin.math.abs(samples[i])
            if (a > peak) peak = a
        }
        return peak
    }

    private fun computeWaveformBins(samples: FloatArray, sampleCount: Int, bins: Int = 16): List<Float> {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count <= 0 || bins <= 0) return emptyList()
        val out = ArrayList<Float>(bins)
        val step = (count / bins).coerceAtLeast(1)
        for (b in 0 until bins) {
            val start = b * step
            if (start >= count) {
                out += 0f
                continue
            }
            val end = if (b == bins - 1) count else minOf(count, start + step)
            var segPeak = 0f
            for (i in start until end) {
                val a = kotlin.math.abs(samples[i])
                if (a > segPeak) segPeak = a
            }
            // Visually responsive perceptual scaling for soft speech (0.01..0.25) without distortion
            out += (segPeak * 4.5f).coerceIn(0f, 1f)
        }
        return out
    }

    private fun diagLog(message: String) {
        runCatching { android.util.Log.i(DIAG_TAG, message) }
    }

    private companion object {
        const val DIAG_TAG = "AoraLiveDiag"
        const val MAX_HANDOFF_TAIL_SAMPLES = 12800 // 0.80s continuous pre-roll / post-wake handoff
    }
}
