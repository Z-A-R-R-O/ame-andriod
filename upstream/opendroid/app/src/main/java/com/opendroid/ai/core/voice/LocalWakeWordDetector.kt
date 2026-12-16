package com.opendroid.ai.core.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantLock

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
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val clockNanos: () -> Long = { System.nanoTime() },
    initialConfig: WakeEngineConfig = WakeEngineConfig()
) : WakeWordEnginePort {

    constructor(
        context: Context,
        kwsEngine: KeywordSpotterEngine = SherpaOnnxWakeEngine(context),
        audioSource: WakeAudioCaptureSource = AndroidWakeAudioSource(context),
        initialConfig: WakeEngineConfig = WakeEngineConfig()
    ) : this(
        audioSource = audioSource,
        kwsEngine = kwsEngine,
        hasMicPermission = {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        },
        initialConfig = initialConfig
    )

    private val lock = ReentrantLock()
    private val boundedBuffer = BoundedPcmRingBuffer(WakeModelSpec.RING_BUFFER_CAPACITY_SAMPLES)

    private var config: WakeEngineConfig = initialConfig
    private var activeSessionId: Long = 0L
    private var isListening = false
    private var lastTriggerTimeMs: Long = -1L

    private var onWakeDetectedCallback: (() -> Unit)? = null
    private var onFailureCallback: ((String) -> Unit)? = null
    private var lastTriggerAudioTail: FloatArray? = null

    private val _diagnostics = MutableStateFlow(WakeDiagnostics())
    val diagnostics: StateFlow<WakeDiagnostics> = _diagnostics.asStateFlow()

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
            if (!hasMicPermission()) {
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
                handleSourceError(sessionId, err)
            }
        )

        if (!started) {
            lock.lock()
            try {
                if (sessionId == activeSessionId && isListening) {
                    stopListeningInternalLocked()
                }
            } finally {
                lock.unlock()
            }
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
        var shouldStopCapture = false

        lock.lock()
        try {
            if (!isListening || sessionId != activeSessionId) {
                return
            }
            if (!hasMicPermission()) {
                failureCallbackToInvoke = onFailureCallback
                failureMessage = "Microphone permission revoked"
                stopListeningInternalLocked()
                shouldStopCapture = true
                _diagnostics.value = _diagnostics.value.copy(lastError = failureMessage)
            } else {
                boundedBuffer.write(samples, sampleCount)
                val t0 = clockNanos()
                val matchedResult = runCatching {
                    kwsEngine.acceptAudioChunk(samples, sampleCount, WakeModelSpec.SAMPLE_RATE_HZ)
                }
                if (matchedResult.isFailure) {
                    val err = matchedResult.exceptionOrNull()?.message ?: "unknown error"
                    failureCallbackToInvoke = onFailureCallback
                    failureMessage = "Wake inference failure: $err"
                    stopListeningInternalLocked()
                    shouldStopCapture = true
                    _diagnostics.value = _diagnostics.value.copy(
                        lastError = failureMessage,
                        bufferedSamples = 0
                    )
                } else {
                    val elapsedMs = ((clockNanos() - t0) / 1_000_000.0).coerceAtLeast(0.0)
                    val matched = matchedResult.getOrNull()
                    val prev = _diagnostics.value
                    val updatedFrames = prev.framesProcessed + 1L
                    val updatedPeak = maxOf(prev.peakFrameInferenceMs, elapsedMs)

                    if (matched != null) {
                        val now = clockMs()
                        val withinCooldown = lastTriggerTimeMs >= 0L && (now - lastTriggerTimeMs) < config.cooldownMs
                        if (withinCooldown) {
                            kwsEngine.resetStream()
                            _diagnostics.value = prev.copy(
                                framesProcessed = updatedFrames,
                                lastFrameInferenceMs = elapsedMs,
                                peakFrameInferenceMs = updatedPeak,
                                suppressedDuplicateCount = prev.suppressedDuplicateCount + 1L,
                                lastSuppressedReason = "Cooldown (${config.cooldownMs} ms)",
                                bufferedSamples = boundedBuffer.size()
                            )
                        } else {
                            lastTriggerTimeMs = now
                            callbackToInvoke = onWakeDetectedCallback
                            lastTriggerAudioTail?.fill(0f)
                            lastTriggerAudioTail = boundedBuffer.snapshotTailAndClear(MAX_HANDOFF_TAIL_SAMPLES)
                            stopListeningInternalLocked()
                            shouldStopCapture = true
                            _diagnostics.value = prev.copy(
                                framesProcessed = updatedFrames,
                                lastFrameInferenceMs = elapsedMs,
                                peakFrameInferenceMs = updatedPeak,
                                detectionsCount = prev.detectionsCount + 1L,
                                lastDetectedPhrase = matched,
                                lastError = null,
                                bufferedSamples = 0
                            )
                        }
                    } else {
                        _diagnostics.value = prev.copy(
                            framesProcessed = updatedFrames,
                            lastFrameInferenceMs = elapsedMs,
                            peakFrameInferenceMs = updatedPeak,
                            bufferedSamples = boundedBuffer.size()
                        )
                    }
                }
            }
        } finally {
            lock.unlock()
        }

        if (shouldStopCapture) {
            audioSource.parkForImmediateHandoff()
        }
        val msg = failureMessage
        if (msg != null) {
            failureCallbackToInvoke?.invoke(msg)
        } else {
            callbackToInvoke?.invoke()
        }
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
        runCatching { kwsEngine.resetStream() }
        _diagnostics.value = _diagnostics.value.copy(bufferedSamples = 0)
    }

    private companion object {
        const val MAX_HANDOFF_TAIL_SAMPLES = 1600 // 0.10s micro-overlap paired with 0ms WakeAudioHandoffBridge
    }
}
