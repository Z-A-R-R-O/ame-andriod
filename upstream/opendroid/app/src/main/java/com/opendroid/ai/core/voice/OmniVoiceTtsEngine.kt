package com.opendroid.ai.core.voice

import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

enum class OmniVoiceEngineState(val label: String) {
    UNLOADED("Unloaded"),
    LOADING("Loading Vulkan Runtime"),
    READY("Warm Ready"),
    SYNTHESIZING("Synthesizing"),
    CANCELLING("Cancelling"),
    THERMAL_PAUSED("Thermal Paused"),
    ERROR("Unavailable")
}

data class OmniVoiceSynthesisResult(
    val samples: FloatArray,
    val sampleRateHz: Int,
    val metrics: OmniVoiceNativeMetrics,
    val wallSynthMs: Long,
    val rtf: Float,
    val decision: AdaptiveInferenceDecision,
    val fallbackRecommended: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Android-native OmniVoice Adaptive engine backed by `libame_omnivoice_jni.so` (`omnivoice.cpp` +
 * Vulkan Xclipse 940 `VkPipelineCache` + decode-only codec + Even/Odd CFG + per-step cancellation).
 *
 * Implements [OfflineKokoroTtsPort] for seamless integration with FLOW III continuous 24 kHz
 * playback while enforcing strict single-threaded native ownership, `<50 ms` audible barge-in,
 * `.rvq` identity caching, and automatic thermal/RAM lifecycle management.
 */
class OmniVoiceTtsEngine(
    private val context: Context,
    private val voiceModelManager: VoiceModelManager,
    val identityManager: VoiceIdentityManager,
    val adaptiveController: OmniVoiceAdaptiveController = OmniVoiceAdaptiveController(),
    private val nativePort: OmniVoiceNativePort = OmniVoiceNativeBridge,
    private val pipelineTracer: VoicePipelineTracer? = null,
    private val telemetryProvider: () -> ThermalTelemetrySnapshot = { AndroidThermalTelemetryReader.capture(context) },
    private val audioTrackFactory: ((Int) -> AudioTrack?)? = null,
    private val elapsedMsClock: () -> Long = { SystemClock.elapsedRealtime() }
) : OfflineKokoroTtsPort {

    private val engineLock = Any()
    private val nativeExecLock = Any()
    private val streamLock = Any()

    @Volatile
    private var nativeHandle: Long = 0L

    @Volatile
    private var loadedDecodeOnly: Boolean = true

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var loadDurationMsInternal: Long = 0L

    @Volatile
    private var requestedGenerationMode: OmniVoiceGenerationMode = OmniVoiceGenerationMode.AUTO

    @Volatile
    private var requestedIdentityId: String = ResonanceIdentityCatalog.PROVISIONAL_DEFAULT_ID

    @Volatile
    private var thermalAutoAdaptEnabled: Boolean = true

    @Volatile
    private var predictivePrewarmEnabled: Boolean = true

    @Volatile
    private var isBackgrounded: Boolean = false

    @Volatile
    private var lastThermalZone: ThermalZone = ThermalZone.COOL

    @Volatile
    private var lastFallbackReason: String? = null

    private val playbackGeneration = AtomicLong(0L)
    private val isSynthesizing = AtomicBoolean(false)
    private val pausedByFocus = AtomicBoolean(false)
    private val pauseLock = Object()

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var activeSession: OmniVoiceStreamSession? = null

    private val synthExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AmeOmniVoiceSynth").apply { isDaemon = true }
    }
    private val idleUnloadScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "AmeOmniVoiceIdle").apply { isDaemon = true }
    }
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private val _engineState = MutableStateFlow(OmniVoiceEngineState.UNLOADED)
    val engineState: StateFlow<OmniVoiceEngineState> = _engineState.asStateFlow()

    override val isLoaded: Boolean
        get() = nativeHandle != 0L

    override val lastLoadDurationMs: Long
        get() = loadDurationMsInternal

    override val sampleRateHz: Int
        get() = DEFAULT_SAMPLE_RATE_HZ

    fun configurePreferences(
        identityId: String,
        generationMode: OmniVoiceGenerationMode,
        thermalAutoAdapt: Boolean,
        predictivePrewarm: Boolean
    ) {
        requestedIdentityId = identityId.ifBlank { ResonanceIdentityCatalog.PROVISIONAL_DEFAULT_ID }
        requestedGenerationMode = generationMode
        thermalAutoAdaptEnabled = thermalAutoAdapt
        predictivePrewarmEnabled = predictivePrewarm
    }

    fun currentDiagnosticsSummary(): String {
        val zone = adaptiveController.currentThermalZone()
        val rtf = adaptiveController.recentAverageRtf()
        val fallback = adaptiveController.isKokoroFallbackActive()
        val rtfLabel = rtf?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "--"
        return "${_engineState.value.label} · ${zone.label} · avgRTF=$rtfLabel" +
            if (fallback) " · Fallback->Kokoro" else ""
    }

    fun isGpuThermalEmergency(): Boolean =
        adaptiveController.isGpuThermalEmergency(telemetryProvider())

    fun isHardThermalSafetyBlocked(): Boolean =
        adaptiveController.isHardThermalBlocked(telemetryProvider())

    fun shouldYieldToKokoroAtTurnStart(): Boolean {
        if (!isModelAvailable()) return true
        val telemetry = telemetryProvider()
        if (adaptiveController.isHardThermalBlocked(telemetry)) {
            lastThermalZone = ThermalZone.CRITICAL
            lastFallbackReason = "Hard thermal/memory safety active (osThermal=${telemetry.osThermalStatus})"
            _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
            return true
        }
        if (!thermalAutoAdaptEnabled) return false
        val probe = adaptiveController.evaluateForTurn(
            sampleText = "turn probe",
            requestedMode = requestedGenerationMode,
            telemetry = telemetry,
            autoAdaptEnabled = true,
            explicitAudition = false
        )
        lastThermalZone = probe.thermalZone
        lastFallbackReason = probe.fallbackReason
        if (probe.recommendFallbackToKokoro) {
            _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
        }
        return probe.recommendFallbackToKokoro
    }

    override fun isModelAvailable(): Boolean =
        nativePort.isNativeAvailable &&
            voiceModelManager.validateOmniVoiceInstalled() is VoiceModelAvailability.Installed

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean =
        architecture == TtsModelArchitecture.OMNIVOICE_GGUF && isModelAvailable()

    /**
     * Predictive background prewarm triggered during ASR endpointing or initial LLM tokens.
     * Skips cleanly when memory headroom is tight or thermals are already elevated.
     */
    override fun warmUp(architecture: TtsModelArchitecture) {
        if (architecture != TtsModelArchitecture.OMNIVOICE_GGUF) return
        prewarmIfSafeAsync()
    }

    fun prewarmIfSafeAsync() {
        if (!predictivePrewarmEnabled || !isModelAvailable() || isLoaded) return
        val telemetry = telemetryProvider()
        if (adaptiveController.isHardThermalBlocked(telemetry)) {
            lastThermalZone = ThermalZone.CRITICAL
            _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
            return
        }
        if (telemetry.lowMemoryFlag || telemetry.availableRamMb < MIN_PREWARM_RAM_MB) return
        if (telemetry.osThermalStatus >= VoiceThermalPolicy.THERMAL_STATUS_MODERATE) return
        synthExecutor.execute {
            if (!isSynthesizing.get() && activeSession == null && !isLoaded) {
                synchronized(engineLock) {
                    if (!isSynthesizing.get() && !isLoaded) {
                        ensureInitializedLocked(decodeOnly = true)
                    }
                }
            }
        }
    }

    override fun openStreamingSession(
        speakerId: Int,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = openStreamingSessionWithIdentity(
        identityId = requestedIdentityId,
        speed = speed,
        explicitAuditionMode = null,
        onPlaybackStarted = onPlaybackStarted,
        onCompleted = onCompleted
    )

    override fun openStreamingSessionForProfile(
        profile: KokoroVoiceProfile,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = openStreamingSessionWithIdentity(
        identityId = requestedIdentityId,
        speed = speed,
        explicitAuditionMode = null,
        onPlaybackStarted = onPlaybackStarted,
        onCompleted = onCompleted
    )

    fun openStreamingSessionWithIdentity(
        identityId: String,
        speed: Float,
        explicitAuditionMode: OmniVoiceGenerationMode? = null,
        preferLowLatency: Boolean = false,
        onPlaybackStarted: (() -> Unit)? = null,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        if (!isModelAvailable()) return null
        if (isHardThermalSafetyBlocked()) {
            lastThermalZone = ThermalZone.CRITICAL
            _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
            if (isLoaded && !isSynthesizing.get()) {
                unload()
            }
            return null
        }
        val sessionGen = playbackGeneration.incrementAndGet()
        cancelIdleUnloadTimerLocked()

        synchronized(streamLock) {
            activeSession?.signalStopWithoutCallback()
            activeSession = null
            releaseTrackLocked()
        }

        val effectiveMode = explicitAuditionMode ?: requestedGenerationMode
        val session = OmniVoiceStreamSession(
            sessionGen = sessionGen,
            identityId = identityId.ifBlank { requestedIdentityId },
            speakingRate = speed.coerceIn(0.75f, 1.30f),
            requestedMode = effectiveMode,
            explicitAudition = explicitAuditionMode != null,
            preferLowLatency = preferLowLatency && explicitAuditionMode == null,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
        synchronized(streamLock) {
            activeSession = session
        }
        session.start()
        return session
    }

    override fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val session = openStreamingSession(speakerId, speed, null, onCompleted) ?: return false
        session.enqueueClause(text)
        session.finish()
        return true
    }

    /**
     * Synthesizes a single phrase directly for Studio Auditions or S24 qualification without playing
     * concurrently, returning authentic native latency metrics and normalized 24 kHz float PCM.
     */
    fun synthesizeForAudition(
        text: String,
        identityId: String,
        mode: OmniVoiceGenerationMode,
        pace: Float = KokoroModelSpec.DEFAULT_SPEED,
        seedOverride: Long? = null
    ): OmniVoiceSynthesisResult {
        if (!isModelAvailable()) {
            return OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = OmniVoiceNativeMetrics(),
                wallSynthMs = 0L,
                rtf = 0f,
                decision = adaptiveController.evaluateForTurn(
                    sampleText = text,
                    requestedMode = mode,
                    telemetry = telemetryProvider(),
                    autoAdaptEnabled = false,
                    explicitAudition = true
                ),
                errorMessage = "OmniVoice GGUF models not installed"
            )
        }
        val genSnapshot = playbackGeneration.get()
        val future = synthExecutor.submit<OmniVoiceSynthesisResult> {
            runBlockingSynthesisInternal(
                rawText = text,
                identityId = identityId,
                requestedMode = mode,
                pace = pace,
                seedOverride = seedOverride,
                explicitAudition = true,
                cancelCheck = { playbackGeneration.get() != genSnapshot }
            )
        }
        return runCatching { future.get() }.getOrElse { err ->
            OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = OmniVoiceNativeMetrics(),
                wallSynthMs = 0L,
                rtf = 0f,
                decision = AdaptiveInferenceDecision(
                    effectiveMode = mode,
                    steps = mode.defaultSteps,
                    cfgScheduleMode = mode.cfgMode,
                    guidanceScale = 2.0f,
                    preferCompactAnchor = false,
                    recommendFallbackToKokoro = false,
                    fallbackReason = null,
                    thermalZone = lastThermalZone,
                    hasExpressiveCues = false
                ),
                errorMessage = err.message ?: "Audition synthesis failed"
            )
        }
    }

    /**
     * Immediate barge-in / emergency stop:
     * 1. Flushes & releases active [AudioTrack] FIRST (< 15 ms audible silence).
     * 2. Signals native `cancel_requested` so `maskgit_generate` terminates on next step boundary.
     */
    override fun pausePlayback(): Boolean {
        val hasSession = synchronized(streamLock) { activeSession != null || activeTrack != null }
        if (!hasSession) return false
        pausedByFocus.set(true)
        synchronized(streamLock) {
            activeTrack?.let { tr ->
                runCatching {
                    if (tr.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        tr.pause()
                    }
                }
            }
        }
        return true
    }

    override fun resumePlayback(): Boolean {
        val hasSession = synchronized(streamLock) { activeSession != null || activeTrack != null }
        pausedByFocus.set(false)
        synchronized(streamLock) {
            activeTrack?.let { tr ->
                runCatching {
                    if (hasSession && tr.state == AudioTrack.STATE_INITIALIZED) {
                        tr.play()
                    }
                }
            }
        }
        synchronized(pauseLock) { pauseLock.notifyAll() }
        return hasSession
    }

    override fun setTransientDucking(ducked: Boolean) {
        synchronized(streamLock) {
            activeTrack?.let { tr ->
                runCatching { tr.setVolume(if (ducked) 0.25f else 1.0f) }
            }
        }
    }

    override fun stop() {
        val stopStartNs = System.nanoTime()
        playbackGeneration.incrementAndGet()
        pausedByFocus.set(false)
        synchronized(pauseLock) { pauseLock.notifyAll() }
        synchronized(streamLock) {
            activeSession?.signalStopWithoutCallback()
            activeSession = null
            releaseTrackLocked()
        }
        val h = nativeHandle
        if (h != 0L) {
            if (isSynthesizing.get()) {
                _engineState.value = OmniVoiceEngineState.CANCELLING
            }
            runCatching { nativePort.cancel(h) }
        }
        val audibleStopMs = ((System.nanoTime() - stopStartNs) / 1_000_000L).coerceAtLeast(0L)
        pipelineTracer?.recordCancellationMs(audibleStopMs)
        scheduleIdleUnloadTimerLocked()
    }

    override fun unload() {
        stop()
        synchronized(engineLock) {
            isBackgrounded = false
            cancelIdleUnloadTimerLocked()
            releaseNativeHandleLocked()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                isBackgrounded = true
                if (nativeHandle != 0L && !isSynthesizing.get() && activeSession == null) {
                    scheduleIdleUnloadTimerLocked(BACKGROUND_IDLE_UNLOAD_MS)
                }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                isBackgrounded = true
                if (nativeHandle != 0L && !isSynthesizing.get() && activeSession == null) {
                    synthExecutor.execute {
                        if (!isSynthesizing.get() && activeSession == null) {
                            synchronized(engineLock) {
                                if (!isSynthesizing.get() && activeSession == null) {
                                    isBackgrounded = false
                                    cancelIdleUnloadTimerLocked()
                                    releaseNativeHandleLocked()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun runBlockingSynthesisInternal(
        rawText: String,
        identityId: String,
        requestedMode: OmniVoiceGenerationMode,
        pace: Float,
        seedOverride: Long?,
        explicitAudition: Boolean,
        preferLowLatency: Boolean = false,
        cancelCheck: () -> Boolean
    ): OmniVoiceSynthesisResult {
        val telemetry = telemetryProvider()
        val decision = adaptiveController.evaluateForTurn(
            sampleText = rawText,
            requestedMode = requestedMode,
            telemetry = telemetry,
            autoAdaptEnabled = thermalAutoAdaptEnabled,
            explicitAudition = explicitAudition,
            preferLowLatency = preferLowLatency && !explicitAudition
        )
        lastThermalZone = decision.thermalZone
        lastFallbackReason = decision.fallbackReason

        val profile = identityManager.getActiveProfile(identityId)
        val cleanPronText = VoicePronunciationGuard.applyValidatedPronunciations(
            text = rawText,
            pronunciations = profile.customPronunciations
        )
        val normalizedText = VoicePronunciationGuard.applyOmniVoiceSpokenPhonetics(
            text = cleanPronText,
            pronunciations = profile.customPronunciations
        )
        if (normalizedText.isBlank()) {
            return OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = OmniVoiceNativeMetrics(),
                wallSynthMs = 0L,
                rtf = 0f,
                decision = decision,
                errorMessage = "Empty synthesis text"
            )
        }

        if (decision.hardThermalSafetyBlocked || (decision.recommendFallbackToKokoro && !explicitAudition)) {
            _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
            if (decision.hardThermalSafetyBlocked && nativeHandle != 0L && !isSynthesizing.get()) {
                synchronized(engineLock) {
                    if (nativeHandle != 0L && !isSynthesizing.get()) {
                        nativePort.free(nativeHandle)
                        nativeHandle = 0L
                    }
                }
            }
            return OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = OmniVoiceNativeMetrics(),
                wallSynthMs = 0L,
                rtf = 0f,
                decision = decision,
                fallbackRecommended = true,
                errorMessage = decision.fallbackReason
            )
        }

        val cachedRef = resolveOrExtractReference(profile, decision.preferCompactAnchor)
        val ready = synchronized(engineLock) {
            ensureInitializedLocked(decodeOnly = true)
        }
        if (!ready || nativeHandle == 0L || cancelCheck()) {
            return OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = OmniVoiceNativeMetrics(),
                wallSynthMs = 0L,
                rtf = 0f,
                decision = decision,
                errorMessage = if (cancelCheck()) "Cancelled" else nativePort.lastError()
            )
        }

        val handle = nativeHandle
        nativePort.clearCancel(handle)
        isSynthesizing.set(true)
        _engineState.value = OmniVoiceEngineState.SYNTHESIZING
        val t0 = elapsedMsClock()
        val rawSamples = try {
            synchronized(nativeExecLock) {
                if (nativeHandle != handle || handle == 0L || cancelCheck()) {
                    null
                } else {
                    nativePort.synthesize(
                        handle = handle,
                        text = normalizedText,
                        lang = "en",
                        instruct = if (cachedRef != null) "" else profile.instructHint,
                        refTokens = cachedRef?.tokens,
                        refT = cachedRef?.refT ?: 0,
                        refText = cachedRef?.refText,
                        steps = decision.steps,
                        guidanceScale = decision.guidanceScale,
                        cfgScheduleMode = decision.cfgScheduleMode.nativeCode,
                        seed = seedOverride ?: profile.generationSeed,
                        denoise = cachedRef != null,
                        tOverride = 0
                    )
                }
            }
        } finally {
            isSynthesizing.set(false)
            _engineState.value = if (nativeHandle != 0L) OmniVoiceEngineState.READY else OmniVoiceEngineState.UNLOADED
        }
        val wallMs = (elapsedMsClock() - t0).coerceAtLeast(1L)
        val metrics = nativePort.lastMetrics(handle)
        if (rawSamples == null || rawSamples.isEmpty() || cancelCheck()) {
            return OmniVoiceSynthesisResult(
                samples = FloatArray(0),
                sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                metrics = metrics,
                wallSynthMs = wallMs,
                rtf = 0f,
                decision = decision,
                errorMessage = if (cancelCheck()) "Cancelled" else nativePort.lastError()
            )
        }

        val trimmed = trimChunkEdges(rawSamples, DEFAULT_SAMPLE_RATE_HZ)
        val paced = applySimplePaceStretchIfNeeded(trimmed, pace)
        val audioMs = ((paced.size.toLong() * 1000L) / DEFAULT_SAMPLE_RATE_HZ).coerceAtLeast(1L)
        val rtf = wallMs.toFloat() / audioMs.toFloat()
        if (!explicitAudition) {
            adaptiveController.recordTurnMetrics(audioDurationMs = audioMs, totalSynthMs = wallMs)
        }
        return OmniVoiceSynthesisResult(
            samples = paced,
            sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
            metrics = metrics,
            wallSynthMs = wallMs,
            rtf = rtf,
            decision = decision
        )
    }

    private fun resolveOrExtractReference(
        profile: VoiceIdentityProfile,
        preferCompact: Boolean
    ): CachedVoiceReference? {
        identityManager.loadValidatedReference(profile, preferCompact = preferCompact)?.let { return it }
        // Optional extraction from staged WAV if present and `.rvq` cache was invalidated.
        val wavFile = profile.referenceWavName.takeIf { it.isNotBlank() }?.let {
            File(voiceModelManager.voiceIdentitiesDirectory(), it)
        }
        if (wavFile != null && wavFile.isFile) {
            val pcm = readWav24kMono(wavFile)
            if (pcm != null && pcm.isNotEmpty()) {
                val extracted = extractAndCacheReference(profile, pcm, isCompact = false)
                if (extracted != null) return extracted
            }
        }
        return null
    }

    private fun extractAndCacheReference(
        profile: VoiceIdentityProfile,
        pcm24k: FloatArray,
        isCompact: Boolean
    ): CachedVoiceReference? = synchronized(engineLock) {
        if (!ensureInitializedLocked(decodeOnly = false)) return@synchronized null
        val h = nativeHandle
        if (h == 0L) return@synchronized null
        val (k, tokens) = synchronized(nativeExecLock) {
            if (nativeHandle != h) return@synchronized (0 to null)
            val codebooks = nativePort.numCodebooks(h).coerceAtLeast(RvqCodecUtils.DEFAULT_NUM_CODEBOOKS)
            val refs = nativePort.extractVoiceRef(h, pcm24k)
            codebooks to refs
        }
        if (tokens == null || k <= 0) return@synchronized null
        val refT = tokens.size / k
        if (refT <= 0) return@synchronized null
        identityManager.saveValidatedReference(
            profile = profile,
            tokens = tokens,
            refT = refT,
            numCodebooks = k,
            isCompact = isCompact
        )
        return@synchronized CachedVoiceReference(
            identityId = profile.identityId,
            tokens = tokens,
            refT = refT,
            numCodebooks = k,
            refText = if (isCompact) profile.compactReferenceText else profile.referenceText,
            isCompact = isCompact,
            revisionTag = profile.cacheRevisionTag()
        )
    }

    private fun ensureInitializedLocked(decodeOnly: Boolean): Boolean {
        if (!nativePort.isNativeAvailable) {
            _engineState.value = OmniVoiceEngineState.ERROR
            return false
        }
        val preferQ4 = telemetryProvider().availableRamMb < LOW_RAM_PREFER_Q4_MB
        val modelFile = voiceModelManager.resolveOmniVoiceModelFile(preferLowMemoryQuant = preferQ4)
        val tokFile = voiceModelManager.resolveOmniVoiceTokenizerFile()
        if (modelFile == null || tokFile == null) {
            _engineState.value = OmniVoiceEngineState.UNLOADED
            return false
        }

        if (nativeHandle != 0L && loadedModelPath == modelFile.absolutePath && (!loadedDecodeOnly || decodeOnly)) {
            _engineState.value = OmniVoiceEngineState.READY
            return true
        }

        // Reload only when upgrading from decode-only to full codec for one-time RVQ extraction,
        // or when model path changed.
        if (nativeHandle != 0L) {
            releaseNativeHandleLocked()
        }

        _engineState.value = OmniVoiceEngineState.LOADING
        val vkCache = voiceModelManager.vkPipelineCacheFile()
        vkCache.parentFile?.mkdirs()
        val t0 = elapsedMsClock()
        val h = synchronized(nativeExecLock) {
            nativePort.init(
                modelPath = modelFile.absolutePath,
                codecPath = tokFile.absolutePath,
                device = "Vulkan0",
                decodeOnly = decodeOnly,
                vkCachePath = vkCache.absolutePath
            )
        }
        val elapsed = (elapsedMsClock() - t0).coerceAtLeast(1L)
        if (h == 0L) {
            Log.e(TAG, "OmniVoice init failed: ${nativePort.lastError()}")
            _engineState.value = OmniVoiceEngineState.ERROR
            pipelineTracer?.markTtsInit(cold = true, durationMs = elapsed)
            return false
        }
        nativeHandle = h
        loadedDecodeOnly = decodeOnly
        loadedModelPath = modelFile.absolutePath
        loadDurationMsInternal = elapsed
        _engineState.value = OmniVoiceEngineState.READY
        pipelineTracer?.markTtsInit(cold = true, durationMs = elapsed)
        return true
    }

    private fun releaseNativeHandleLocked() {
        val h = nativeHandle
        nativeHandle = 0L
        loadedModelPath = null
        loadedDecodeOnly = true
        loadDurationMsInternal = 0L
        if (h != 0L) {
            runCatching { nativePort.cancel(h) }
            synchronized(nativeExecLock) {
                runCatching { nativePort.free(h) }
            }
        }
        if (_engineState.value != OmniVoiceEngineState.THERMAL_PAUSED) {
            _engineState.value = OmniVoiceEngineState.UNLOADED
        }
    }

    private fun cancelIdleUnloadTimerLocked() {
        idleUnloadFuture?.cancel(false)
        idleUnloadFuture = null
    }

    private fun scheduleIdleUnloadTimerLocked(
        timeoutMs: Long = if (isBackgrounded) BACKGROUND_IDLE_UNLOAD_MS else FOREGROUND_IDLE_UNLOAD_MS
    ) {
        isBackgrounded = false
        cancelIdleUnloadTimerLocked()
        idleUnloadFuture = idleUnloadScheduler.schedule({
            if (!isSynthesizing.get() && activeSession == null) {
                synchronized(engineLock) {
                    if (!isSynthesizing.get() && activeSession == null) {
                        releaseNativeHandleLocked()
                    }
                }
            }
        }, timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun releaseTrackLocked() {
        val track = activeTrack ?: return
        activeTrack = null
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack? {
        audioTrackFactory?.let { factory ->
            return factory(sampleRate)
        }
        return runCatching {
            val sr = sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ)
            val minBuf = AudioTrack.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(sr / 10 * 4)
            val targetBuf = maxOf(minBuf * 4, sr * 4)
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(targetBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()
    }

    private sealed interface ClauseItem {
        data class Text(val text: String, val cadenceRate: Float = 1.0f) : ClauseItem
        data class Silence(val durationMs: Int) : ClauseItem
        data object Finish : ClauseItem
    }

    private sealed interface PcmItem {
        data class Chunk(
            val samples: FloatArray,
            val sampleRateHz: Int,
            val rtf: Float,
            val clauseText: String? = null
        ) : PcmItem
        data object EndOfStream : PcmItem
    }

    private inner class OmniVoiceStreamSession(
        private val sessionGen: Long,
        private val identityId: String,
        private val speakingRate: Float,
        private val requestedMode: OmniVoiceGenerationMode,
        private val explicitAudition: Boolean,
        private val preferLowLatency: Boolean,
        private val onPlaybackStarted: (() -> Unit)?,
        private val onCompleted: (completedNaturally: Boolean) -> Unit
    ) : KokoroStreamSession {

        private val clauseQueue = ArrayBlockingQueue<ClauseItem>(MAX_CLAUSE_QUEUE)
        private val pcmQueue = ArrayBlockingQueue<PcmItem>(MAX_PCM_QUEUE)
        private val stopped = AtomicBoolean(false)
        private val finishedPushing = AtomicBoolean(false)
        private val completedDispatched = AtomicBoolean(false)
        private val doneLatch = CountDownLatch(1)
        private var consumerThread: Thread? = null
        @Volatile private var clauseAudioStartListener: ((String) -> Unit)? = null

        override fun setOnClauseAudioStartListener(listener: ((clauseText: String) -> Unit)?) {
            clauseAudioStartListener = listener
        }

        fun start() {
            consumerThread = Thread({ runConsumer() }, "AmeOmniVoicePlay-$sessionGen").apply {
                isDaemon = true
                start()
            }
            synthExecutor.execute { runProducer() }
        }

        override fun enqueueClause(text: String) {
            enqueueClause(text, cadenceRate = 1.0f)
        }

        override fun enqueueClause(text: String, cadenceRate: Float) {
            val clean = text.trim()
            if (clean.isEmpty() || stopped.get() || finishedPushing.get()) return
            if (playbackGeneration.get() != sessionGen) return
            pipelineTracer?.markClauseQueued()
            clauseQueue.offer(ClauseItem.Text(clean, cadenceRate.coerceIn(0.88f, 1.12f)))
        }

        override fun enqueueSilenceMs(durationMs: Int) {
            if (durationMs < 20 || stopped.get() || finishedPushing.get()) return
            if (playbackGeneration.get() != sessionGen) return
            clauseQueue.offer(ClauseItem.Silence(durationMs.coerceIn(20, 400)))
        }

        override fun finish() {
            if (finishedPushing.compareAndSet(false, true)) {
                clauseQueue.offer(ClauseItem.Finish)
            }
        }

        override fun abort() {
            signalStopWithoutCallback()
            dispatchCompletion(natural = false, underruns = 0)
        }

        fun signalStopWithoutCallback() {
            stopped.set(true)
            clauseQueue.clear()
            pcmQueue.clear()
            clauseQueue.offer(ClauseItem.Finish)
            pcmQueue.offer(PcmItem.EndOfStream)
            consumerThread?.interrupt()
            dispatchCompletion(natural = false, underruns = 0)
        }

        override fun awaitCompletion(timeoutMs: Long): Boolean =
            doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

        private fun runProducer() {
            try {
                while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                    val item = try {
                        clauseQueue.take()
                    } catch (_: InterruptedException) {
                        break
                    }
                    when (item) {
                        ClauseItem.Finish -> break
                        is ClauseItem.Silence -> {
                            val silentSamples = FloatArray((DEFAULT_SAMPLE_RATE_HZ * item.durationMs) / 1000)
                            if (!stopped.get() && playbackGeneration.get() == sessionGen) {
                                pcmQueue.put(PcmItem.Chunk(silentSamples, DEFAULT_SAMPLE_RATE_HZ, 0f))
                            }
                        }
                        is ClauseItem.Text -> {
                            if (adaptiveController.isHardThermalBlocked(telemetryProvider())) {
                                lastThermalZone = ThermalZone.CRITICAL
                                _engineState.value = OmniVoiceEngineState.THERMAL_PAUSED
                                stopped.set(true)
                                break
                            }
                            pipelineTracer?.markTtsSynthStart()
                            val combinedPace = (speakingRate * item.cadenceRate).coerceIn(0.80f, 1.25f)
                            val res = runBlockingSynthesisInternal(
                                rawText = item.text,
                                identityId = identityId,
                                requestedMode = requestedMode,
                                pace = combinedPace,
                                seedOverride = null,
                                explicitAudition = explicitAudition,
                                preferLowLatency = preferLowLatency,
                                cancelCheck = { stopped.get() || playbackGeneration.get() != sessionGen }
                            )
                            if (res.samples.isNotEmpty() && !stopped.get() && playbackGeneration.get() == sessionGen) {
                                pipelineTracer?.markFirstGeneratedAudio()
                                pcmQueue.put(PcmItem.Chunk(res.samples, res.sampleRateHz, res.rtf, clauseText = item.text))
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // Cancelled cleanly
            } catch (t: Throwable) {
                Log.w(TAG, "OmniVoice producer error: ${t.message}")
            } finally {
                pcmQueue.offer(PcmItem.EndOfStream)
            }
        }

        private fun runConsumer() {
            var track: AudioTrack? = null
            var trackStarted = false
            var totalFramesWritten = 0L
            val staged = ArrayList<PcmItem.Chunk>()
            var stagedSamples = 0
            var streamEnded = false

            fun startStaged(sr: Int): Boolean {
                if (staged.isEmpty()) return false
                val targetTrack = track ?: buildAudioTrack(sr)?.also { track = it } ?: return false
                val first = staged.first()
                // Throughput-aware prebuffer: once a whole synthesized clause is already in memory (~1-3s),
                // write 120 ms before play() and immediately stream remaining frames smoothly without delay.
                val prefillMax = minOf(first.samples.size, (sr * INITIAL_PREFILL_MS) / 1000)
                val writtenInit = targetTrack.write(first.samples, 0, prefillMax, AudioTrack.WRITE_BLOCKING)
                if (writtenInit < 0) return false
                totalFramesWritten += writtenInit
                while (true) {
                    if (!waitWhilePausedIfActive()) return false
                    if (stopped.get() || playbackGeneration.get() != sessionGen) return false
                    synchronized(streamLock) {
                        if (stopped.get() || playbackGeneration.get() != sessionGen) return false
                        if (!pausedByFocus.get()) {
                            activeTrack = targetTrack
                            targetTrack.play()
                            trackStarted = true
                        }
                    }
                    if (trackStarted) break
                }
                pipelineTracer?.markAudioTrackApiStarted()
                // Monitor real AudioTrack hardware playbackHeadPosition so meaningfulPlaybackMs
                // captures true audible HAL start rather than premature API play() return.
                if (audioTrackFactory == null) {
                    val halDeadline = elapsedMsClock() + 20L
                    while (!stopped.get() &&
                        playbackGeneration.get() == sessionGen &&
                        elapsedMsClock() < halDeadline
                    ) {
                        val head = runCatching { targetTrack.playbackHeadPosition }.getOrDefault(0)
                        if (head > 0) break
                        try {
                            Thread.sleep(2L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
                pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                onPlaybackStarted?.invoke()
                first.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                if (prefillMax < first.samples.size) {
                    totalFramesWritten += writeRemainingSafely(targetTrack, first.samples, prefillMax)
                }
                for (i in 1 until staged.size) {
                    if (stopped.get() || playbackGeneration.get() != sessionGen) break
                    staged[i].clauseText?.let { clauseAudioStartListener?.invoke(it) }
                    totalFramesWritten += writeRemainingSafely(targetTrack, staged[i].samples, 0)
                }
                staged.clear()
                stagedSamples = 0
                return true
            }

            try {
                while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                    val packet = try {
                        pcmQueue.take()
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (packet is PcmItem.EndOfStream) {
                        streamEnded = true
                        if (!trackStarted && staged.isNotEmpty()) {
                            startStaged(staged.first().sampleRateHz)
                        }
                        break
                    }
                    val chunk = packet as PcmItem.Chunk
                    if (chunk.samples.isEmpty()) continue
                    if (stopped.get() || playbackGeneration.get() != sessionGen) break

                    if (!trackStarted) {
                        staged.add(chunk)
                        stagedSamples += chunk.samples.size
                        val dynamicBufferMs = if (chunk.rtf > 1.25f && clauseQueue.isNotEmpty()) 120 else INITIAL_PREFILL_MS
                        val minStartSamples = (chunk.sampleRateHz.toLong() * dynamicBufferMs) / 1000L
                        if (stagedSamples >= minStartSamples || !isSynthesizing.get()) {
                            if (!startStaged(chunk.sampleRateHz)) break
                        }
                    } else {
                        val activeOut = track ?: break
                        chunk.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                        totalFramesWritten += writeRemainingSafely(activeOut, chunk.samples, 0)
                    }
                }

                val natural = !stopped.get() && playbackGeneration.get() == sessionGen && streamEnded
                val activeOut = track
                if (natural && trackStarted && activeOut != null && totalFramesWritten > 0L) {
                    val speechFrames = totalFramesWritten
                    val cushionFrames = (activeOut.sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ) * TAIL_CUSHION_MS) / 1000
                    writeRemainingSafely(activeOut, FloatArray(cushionFrames), 0)
                    waitForDrainSafely(activeOut, speechFrames)
                }
                val underruns = runCatching { track?.underrunCount ?: 0 }.getOrDefault(0)
                val finalNatural = natural && !stopped.get() && playbackGeneration.get() == sessionGen
                dispatchCompletion(natural = finalNatural, underruns = underruns)
            } finally {
                synchronized(streamLock) {
                    if (activeSession === this) {
                        releaseTrackLocked()
                        activeSession = null
                    } else if (track != null) {
                        runCatching { track.pause() }
                        runCatching { track.flush() }
                        runCatching { track.release() }
                    }
                }
                scheduleIdleUnloadTimerLocked()
            }
        }

        private fun waitWhilePausedIfActive(): Boolean {
            if (!pausedByFocus.get()) return true
            synchronized(pauseLock) {
                while (pausedByFocus.get() && !stopped.get() && playbackGeneration.get() == sessionGen) {
                    try {
                        pauseLock.wait(250L)
                    } catch (_: InterruptedException) {
                        return false
                    }
                }
            }
            return !stopped.get() && playbackGeneration.get() == sessionGen
        }

        private fun writeRemainingSafely(
            track: AudioTrack,
            samples: FloatArray,
            offset: Int
        ): Long {
            var writtenTotal = 0L
            var pos = offset
            val chunkStep = 2048
            while (pos < samples.size && !stopped.get() && playbackGeneration.get() == sessionGen) {
                if (!waitWhilePausedIfActive()) return writtenTotal
                val len = minOf(chunkStep, samples.size - pos)
                val res = try {
                    track.write(samples, pos, len, AudioTrack.WRITE_BLOCKING)
                } catch (_: Throwable) {
                    return writtenTotal
                }
                if (res <= 0) break
                com.opendroid.ai.core.lovq.LovqOutputEnvelopeBridge.emitPcmChunk(
                    samples = samples,
                    offset = pos,
                    count = res,
                    playbackHeadFrames = runCatching { track.playbackHeadPosition }.getOrDefault(0),
                    sampleRateHz = track.sampleRate
                )
                writtenTotal += res
                pos += res
            }
            return writtenTotal
        }

        private fun waitForDrainSafely(track: AudioTrack, totalFramesWritten: Long) {
            val sr = track.sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ)
            val maxWaitMs = ((totalFramesWritten * 1000L) / sr) + 1200L
            val deadline = elapsedMsClock() + maxWaitMs
            while (!stopped.get() &&
                playbackGeneration.get() == sessionGen &&
                elapsedMsClock() < deadline
            ) {
                val head = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(totalFramesWritten)
                if (head >= totalFramesWritten) break
                val remainingFrames = totalFramesWritten - head
                val sleepMs = ((remainingFrames * 1000L) / sr).coerceIn(10L, 45L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        private fun dispatchCompletion(natural: Boolean, underruns: Int) {
            if (completedDispatched.compareAndSet(false, true)) {
                if (natural) {
                    pipelineTracer?.markPlaybackCompleted(underruns)
                }
                runCatching { onCompleted(natural) }
                doneLatch.countDown()
            }
        }
    }

    internal fun trimChunkEdges(samples: FloatArray, sampleRateHz: Int): FloatArray {
        if (samples.isEmpty()) return samples
        val cleaned = PcmAudioUtils.removeDcOffsetIfNeeded(samples)
        var firstSpeech = 0
        while (firstSpeech < cleaned.size && abs(cleaned[firstSpeech]) < SPEECH_SILENCE_THRESHOLD) {
            firstSpeech++
        }
        var lastSpeech = cleaned.lastIndex
        while (lastSpeech > firstSpeech && abs(cleaned[lastSpeech]) < SPEECH_SILENCE_THRESHOLD) {
            lastSpeech--
        }
        if (firstSpeech >= lastSpeech) return PcmAudioUtils.applyRaisedCosineEdgeFades(cleaned, sampleRateHz, fadeMs = 10)
        val leadPad = (sampleRateHz * 18) / 1000
        val tailPad = (sampleRateHz * 28) / 1000
        val start = (firstSpeech - leadPad).coerceAtLeast(0)
        val end = (lastSpeech + tailPad).coerceAtMost(cleaned.lastIndex)
        val sliced = cleaned.copyOfRange(start, end + 1)
        return PcmAudioUtils.applyRaisedCosineEdgeFades(sliced, sampleRateHz, fadeMs = 10)
    }

    private fun applySimplePaceStretchIfNeeded(samples: FloatArray, pace: Float): FloatArray {
        val ratio = pace.coerceIn(0.85f, 1.18f)
        if (abs(ratio - 1.0f) < 0.03f || samples.size < 400) return samples
        // Pitch-preserving WSOLA time-scale preserves ANGELIC fundamental frequency F0 across speed settings.
        return CadenceAudioTimeScaler.applyPitchPreservingRate(
            samples = samples,
            sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
            targetRate = ratio
        )
    }

    private fun readWav24kMono(file: File): FloatArray? = runCatching {
        val bytes = file.readBytes()
        if (bytes.size < 44) return null
        val sr = ((bytes[24].toInt() and 0xFF)) or
            ((bytes[25].toInt() and 0xFF) shl 8) or
            ((bytes[26].toInt() and 0xFF) shl 16) or
            ((bytes[27].toInt() and 0xFF) shl 24)
        var pos = 12
        var dataOffset = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val sz = ((bytes[pos + 4].toInt() and 0xFF)) or
                ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 6].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 7].toInt() and 0xFF) shl 24)
            if (id == "data") {
                dataOffset = pos + 8
                dataSize = sz.coerceAtMost(bytes.size - dataOffset)
                break
            }
            pos += 8 + sz
        }
        if (dataOffset < 0 || dataSize <= 0) return null
        val count = dataSize / 2
        val out = FloatArray(count)
        for (i in 0 until count) {
            val lo = bytes[dataOffset + i * 2].toInt() and 0xFF
            val hi = bytes[dataOffset + i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            out[i] = sample / 32768.0f
        }
        if (sr != DEFAULT_SAMPLE_RATE_HZ && sr > 0) {
            PcmAudioUtils.resampleLinear(out, sr, DEFAULT_SAMPLE_RATE_HZ)
        } else {
            out
        }
    }.getOrNull()

    companion object {
        private const val TAG = "OmniVoiceTtsEngine"
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000
        private const val INITIAL_PREFILL_MS = 45
        private const val TAIL_CUSHION_MS = 45
        private const val SPEECH_SILENCE_THRESHOLD = 0.008f
        private const val MAX_CLAUSE_QUEUE = 32
        private const val MAX_PCM_QUEUE = 12
        private const val MIN_PREWARM_RAM_MB = 950L
        private const val LOW_RAM_PREFER_Q4_MB = 950L
        private const val FOREGROUND_IDLE_UNLOAD_MS = 180_000L
        private const val BACKGROUND_IDLE_UNLOAD_MS = 15_000L
    }
}
