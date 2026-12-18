package com.opendroid.ai.core.voice

import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * Hardware-accelerated offline Kokoro-82M neural TTS backed by Google MediaPipe Tasks Audio
 * (`litert-community/Kokoro-82M`).
 *
 * Preserves Ame White (`af_heart`, default 0.96x) while executing the ISTFTNet vocoder on GPU
 * via OpenCL (`Delegate.GPU`) on Android 9+ (API 28+) with persistent kernel caching,
 * lazy loading, idle unloading, chunk-edge dead-silence trimming, pre-buffered AudioTrack
 * playback, and immediate barge-in cancellation.
 */
class MediaPipeKokoroTtsEngine(
    private val context: Context,
    private val voiceModelManager: VoiceModelManager,
    private val pipelineTracer: VoicePipelineTracer? = null
) : OfflineKokoroTtsPort {

    enum class ActiveBackend {
        NONE,
        GPU_FP16,
        CPU_XNNPACK
    }

    private val engineLock = Any()
    private val streamLock = Any()

    private val idleUnloadScheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AmeLiteRtIdleUnload").apply { isDaemon = true }
    }
    private val synthExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AmeLiteRtSynth").apply { isDaemon = true }
    }

    @Volatile
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private var bridge: NativeKokoroBridge? = null
    private var loadedBackend: ActiveBackend = ActiveBackend.NONE
    private var loadedModelPath: String? = null
    private var loadedSpeakingRate: Float = KokoroModelSpec.DEFAULT_SPEED

    @Volatile
    private var loadDurationMsInternal: Long = 0L

    @Volatile
    private var gpuInitFailedOnDevice: Boolean = false

    @Volatile
    private var cachedSampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ

    @Volatile
    private var activeSession: LiteRtStreamSession? = null

    private val playbackGeneration = AtomicLong(0L)
    private val isSynthesizing = AtomicBoolean(false)
    private val pausedByFocus = AtomicBoolean(false)
    private val pauseLock = java.lang.Object()

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var isBackgrounded: Boolean = false

    @Volatile
    private var warmUpQueuedOrActive: Boolean = false

    /** Adaptive start jitter buffer (ms); benchmarked across 0..950 ms on Galaxy S24. */
    @Volatile
    internal var startJitterBufferMs: Int = DEFAULT_START_JITTER_MS

    override val isLoaded: Boolean
        get() = bridge != null

    override val lastLoadDurationMs: Long
        get() = loadDurationMsInternal

    override val sampleRateHz: Int
        get() = cachedSampleRateHz

    val currentBackend: ActiveBackend
        get() = loadedBackend

    val isGpuFailed: Boolean
        get() = gpuInitFailedOnDevice

    override fun isModelAvailable(): Boolean =
        isBackendAvailable(preferGpu = true) || isBackendAvailable(preferGpu = false)

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean =
        architecture == TtsModelArchitecture.KOKORO_82M && isModelAvailable()

    fun isBackendAvailable(preferGpu: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return if (preferGpu) {
            !gpuInitFailedOnDevice &&
                voiceModelManager.validateLiteRtGpuInstalled() is VoiceModelAvailability.Installed
        } else {
            voiceModelManager.validateLiteRtCpuInstalled() is VoiceModelAvailability.Installed
        }
    }

    override fun warmUp(architecture: TtsModelArchitecture) {
        if (architecture != TtsModelArchitecture.KOKORO_82M) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (bridge != null || warmUpQueuedOrActive) return
        val useGpu = isBackendAvailable(preferGpu = true)
        if (useGpu || isBackendAvailable(preferGpu = false)) {
            warmUpQueuedOrActive = true
            isBackgrounded = false
            synthExecutor.execute {
                try {
                    if (bridge == null) {
                        ensureLoaded(
                            preferGpu = useGpu,
                            speakingRate = loadedSpeakingRate
                        )
                    }
                } finally {
                    warmUpQueuedOrActive = false
                }
            }
        }
    }

    fun ensureLoaded(
        preferGpu: Boolean = true,
        speakingRate: Float = KokoroModelSpec.DEFAULT_SPEED
    ): Result<ActiveBackend> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return Result.failure(UnsupportedOperationException("MediaPipe TTS requires Android 9+ (API 28+)"))
        }
        val clampedRate = speakingRate.coerceIn(0.65f, 1.6f)
        synchronized(engineLock) {
            isBackgrounded = false
        cancelIdleUnloadTimerLocked()
            val gpuAvailable = preferGpu && !gpuInitFailedOnDevice &&
                voiceModelManager.validateLiteRtGpuInstalled() is VoiceModelAvailability.Installed
            val cpuAvailable =
                voiceModelManager.validateLiteRtCpuInstalled() is VoiceModelAvailability.Installed

            val targetBackend = when {
                gpuAvailable -> ActiveBackend.GPU_FP16
                cpuAvailable -> ActiveBackend.CPU_XNNPACK
                else -> return Result.failure(IllegalStateException("No LiteRT Kokoro model installed"))
            }
            val modelFile = when (targetBackend) {
                ActiveBackend.GPU_FP16 -> File(
                    voiceModelManager.liteRtDirectory(),
                    LiteRtKokoroModelSpec.GPU_FILE_NAME
                )
                ActiveBackend.CPU_XNNPACK -> File(
                    voiceModelManager.liteRtDirectory(),
                    LiteRtKokoroModelSpec.CPU_FILE_NAME
                )
                ActiveBackend.NONE -> error("Unreachable")
            }

            if (bridge != null &&
                loadedBackend == targetBackend &&
                loadedModelPath == modelFile.absolutePath &&
                abs(loadedSpeakingRate - clampedRate) <= 0.01f
            ) {
                pipelineTracer?.markTtsInit(cold = false, durationMs = 0L)
                return Result.success(targetBackend)
            }

            releaseEngineLocked()
            val t0 = SystemClock.elapsedRealtime()
            val useGpu = targetBackend == ActiveBackend.GPU_FP16
            val cacheDir = File(
                context.cacheDir,
                if (useGpu) GPU_CACHE_DIR_NAME else CPU_CACHE_DIR_NAME
            ).apply { mkdirs() }

            return try {
                val created = Api28Bridge(
                    modelPath = modelFile.absolutePath,
                    useGpu = useGpu,
                    defaultVoiceId = KokoroVoiceProfile.AME_WHITE.speakerKey,
                    speakingRate = clampedRate,
                    cacheDirPath = cacheDir.absolutePath
                )
                bridge = created
                loadedBackend = targetBackend
                loadedModelPath = modelFile.absolutePath
                loadedSpeakingRate = clampedRate
                cachedSampleRateHz = created.sampleRateHz.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE_HZ
                val loadMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                loadDurationMsInternal = loadMs
                pipelineTracer?.markTtsInit(cold = true, durationMs = loadMs)
                Log.i(TAG, "Loaded LiteRT Kokoro backend=$targetBackend loadMs=$loadMs rate=$clampedRate")
                Result.success(targetBackend)
            } catch (t: Throwable) {
                releaseEngineLocked()
                if (useGpu) {
                    gpuInitFailedOnDevice = true
                    Log.w(TAG, "LiteRT GPU delegate unavailable on this device; disabling GPU route", t)
                    if (cpuAvailable) {
                        return ensureLoaded(preferGpu = false, speakingRate = clampedRate)
                    }
                }
                Result.failure(t)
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
        if (profile.architecture != TtsModelArchitecture.KOKORO_82M) return null
        if (!isModelAvailable()) return null
        return openSessionInternal(
            voiceKey = profile.speakerKey,
            speed = speed,
            preferGpu = true,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
    }

    fun openSessionForBackend(
        profile: KokoroVoiceProfile,
        speed: Float,
        preferGpu: Boolean,
        onPlaybackStarted: (() -> Unit)? = null,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        if (profile.architecture != TtsModelArchitecture.KOKORO_82M) return null
        if (!isBackendAvailable(preferGpu)) return null
        return openSessionInternal(
            voiceKey = profile.speakerKey,
            speed = speed,
            preferGpu = preferGpu,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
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

    internal fun synthesizePcmForBenchmark(
        text: String,
        profile: KokoroVoiceProfile = KokoroVoiceProfile.AME_WHITE,
        speakingRate: Float = KokoroModelSpec.DEFAULT_SPEED,
        preferGpu: Boolean = true
    ): Result<KokoroSynthesisBenchmarkResult> = synchronized(engineLock) {
        val loaded = ensureLoaded(preferGpu = preferGpu, speakingRate = speakingRate)
        if (loaded.isFailure) return Result.failure(loaded.exceptionOrNull()!!)
        val engine = bridge ?: return Result.failure(IllegalStateException("LiteRT Kokoro bridge unavailable"))
        val t0 = SystemClock.elapsedRealtime()
        val chunks = ArrayList<FloatArray>()
        var totalSamples = 0
        var sr = cachedSampleRateHz
        val cleaned = SpokenTextPreparer.applyKokoroCustomPronunciations(text).trim()
        engine.synthesizeStream(cleaned, profile.speakerKey) { raw, chunkSr ->
            if (chunkSr > 0) sr = chunkSr
            val trimmed = trimChunkEdges(raw, sr)
            if (trimmed.isNotEmpty()) {
                chunks.add(trimmed)
                totalSamples += trimmed.size
            }
            true
        }
        val synthMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        val merged = FloatArray(totalSamples)
        var offset = 0
        var peak = 0f
        for (c in chunks) {
            System.arraycopy(c, 0, merged, offset, c.size)
            offset += c.size
            for (s in c) {
                val a = abs(s)
                if (a > peak) peak = a
            }
        }
        val audioMs = if (sr > 0) (totalSamples * 1000L) / sr else 0L
        val rtf = if (audioMs > 0L) synthMs.toFloat() / audioMs.toFloat() else 0f
        Result.success(
            KokoroSynthesisBenchmarkResult(
                loadMs = loadDurationMsInternal,
                synthesisMs = synthMs,
                sampleRateHz = sr,
                sampleCount = totalSamples,
                audioDurationMs = audioMs,
                realTimeFactor = rtf,
                peakAmplitude = peak,
                samples = merged
            )
        )
    }

    private fun openSessionInternal(
        voiceKey: String,
        speed: Float,
        preferGpu: Boolean,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        val gen = playbackGeneration.incrementAndGet()
        synchronized(streamLock) {
            activeSession?.signalStopWithoutCallback()
            activeSession = null
            val currentBridge = bridge
            try {
                currentBridge?.cancel()
            } catch (_: Throwable) {
            }
            releaseTrackLocked()
        }
        isBackgrounded = false
        cancelIdleUnloadTimerLocked()

        val loadRes = ensureLoaded(preferGpu = preferGpu, speakingRate = speed)
        if (loadRes.isFailure) return null

        val session = LiteRtStreamSession(
            sessionGen = gen,
            voiceKey = voiceKey,
            preferGpu = preferGpu,
            speakingRate = speed,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
        synchronized(streamLock) {
            if (playbackGeneration.get() != gen) {
                session.signalStopWithoutCallback()
                return null
            }
            activeSession = session
            session.startThreads()
        }
        return session
    }

    override fun pausePlayback(): Boolean {
        val hasSession = synchronized(streamLock) { activeSession != null || activeTrack != null }
        if (!hasSession) return false
        pausedByFocus.set(true)
        synchronized(streamLock) {
            activeTrack?.let { tr ->
                runCatching {
                    if (tr.playState == AudioTrack.PLAYSTATE_PLAYING) tr.pause()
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
                    if (hasSession && tr.state == AudioTrack.STATE_INITIALIZED) tr.play()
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
        playbackGeneration.incrementAndGet()
        pausedByFocus.set(false)
        synchronized(pauseLock) { pauseLock.notifyAll() }
        synchronized(streamLock) {
            activeSession?.signalStopWithoutCallback()
            activeSession = null
            runCatching { bridge?.cancel() }
            releaseTrackLocked()
        }
        scheduleIdleUnloadTimerLocked()
    }

    override fun unload() {
        stop()
        synchronized(engineLock) {
            isBackgrounded = false
        cancelIdleUnloadTimerLocked()
            releaseEngineLocked()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                isBackgrounded = true
                if (bridge != null && !isSynthesizing.get() && activeSession == null) {
                    scheduleIdleUnloadTimerLocked(BACKGROUND_IDLE_UNLOAD_MS)
                }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                isBackgrounded = true
                if (bridge != null && !isSynthesizing.get() && activeSession == null) {
                    synthExecutor.execute {
                        if (!isSynthesizing.get() && activeSession == null) {
                            synchronized(engineLock) {
                                if (!isSynthesizing.get() && activeSession == null) {
                                    isBackgrounded = false
        cancelIdleUnloadTimerLocked()
                                    releaseEngineLocked()
                                }
                            }
                        }
                    }
                }
            }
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
                        releaseEngineLocked()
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

    private fun releaseEngineLocked() {
        runCatching { bridge?.close() }
        bridge = null
        loadedBackend = ActiveBackend.NONE
        loadedModelPath = null
        loadDurationMsInternal = 0L
    }

    private sealed interface ClauseItem {
        data class Text(val text: String, val cadenceRate: Float = 1.0f) : ClauseItem
        data class PrecomputedPcm(val samples: FloatArray, val sampleRateHz: Int) : ClauseItem
        data class Silence(val durationMs: Int) : ClauseItem
        data object Finish : ClauseItem
    }

    private sealed interface PcmItem {
        data class Chunk(
            val samples: FloatArray,
            val sampleRateHz: Int,
            val isCachedReaction: Boolean = false,
            val clauseText: String? = null
        ) : PcmItem
        data object EndOfStream : PcmItem
    }

    private inner class LiteRtStreamSession(
        private val sessionGen: Long,
        private val voiceKey: String,
        private val preferGpu: Boolean,
        private val speakingRate: Float,
        private val onPlaybackStarted: (() -> Unit)?,
        private val onCompleted: (completedNaturally: Boolean) -> Unit
    ) : KokoroStreamSession {

        private val clauseQueue = ArrayBlockingQueue<ClauseItem>(MAX_CLAUSE_QUEUE)
        private val pcmQueue = ArrayBlockingQueue<PcmItem>(MAX_PCM_QUEUE)
        private val stopped = AtomicBoolean(false)
        private val finishedPushing = AtomicBoolean(false)
        private val completedDispatched = AtomicBoolean(false)
        private val doneLatch = CountDownLatch(1)

        private var producerThread: Thread? = null
        private var consumerThread: Thread? = null
        @Volatile private var clauseAudioStartListener: ((String) -> Unit)? = null

        override fun setOnClauseAudioStartListener(listener: ((clauseText: String) -> Unit)?) {
            clauseAudioStartListener = listener
        }

        fun startThreads() {
            val producer = Thread({ runProducer() }, "AmeLiteRtProd-$sessionGen").apply { isDaemon = true }
            val consumer = Thread({ runConsumer() }, "AmeLiteRtPlay-$sessionGen").apply { isDaemon = true }
            producerThread = producer
            consumerThread = consumer
            producer.start()
            consumer.start()
        }

        override fun enqueueClause(text: String) {
            enqueueClause(text, cadenceRate = 1.0f)
        }

        override fun enqueueClause(text: String, cadenceRate: Float) {
            if (stopped.get() || finishedPushing.get()) return
            val cleaned = SpokenTextPreparer.applyKokoroCustomPronunciations(text).trim()
            if (cleaned.isBlank()) return
            pipelineTracer?.markClauseQueued()
            while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                if (clauseQueue.offer(ClauseItem.Text(cleaned, cadenceRate), 50, TimeUnit.MILLISECONDS)) {
                    break
                }
            }
        }

        override fun enqueuePrecomputedPcm(samples: FloatArray, sampleRateHz: Int) {
            if (samples.isEmpty() || stopped.get() || finishedPushing.get()) return
            pipelineTracer?.markClauseQueued()
            while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                if (clauseQueue.offer(ClauseItem.PrecomputedPcm(samples, sampleRateHz), 50, TimeUnit.MILLISECONDS)) {
                    break
                }
            }
        }

        override fun enqueueSilenceMs(durationMs: Int) {
            val clamped = durationMs.coerceIn(20, 600)
            if (stopped.get() || finishedPushing.get()) return
            while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                if (clauseQueue.offer(ClauseItem.Silence(clamped), 50, TimeUnit.MILLISECONDS)) {
                    break
                }
            }
        }

        override fun finish() {
            if (finishedPushing.compareAndSet(false, true)) {
                while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                    if (clauseQueue.offer(ClauseItem.Finish, 50, TimeUnit.MILLISECONDS)) {
                        break
                    }
                }
            }
        }

        override fun abort() {
            val t0 = SystemClock.elapsedRealtimeNanos()
            if (playbackGeneration.get() == sessionGen) {
                playbackGeneration.incrementAndGet()
            }
            signalStopInternal(dispatchCallback = true)
            val stopMs = ((SystemClock.elapsedRealtimeNanos() - t0).coerceAtLeast(0L)) / 1_000_000L
            pipelineTracer?.recordCancellationMs(stopMs)
        }

        fun signalStopWithoutCallback() {
            signalStopInternal(dispatchCallback = false)
        }

        private fun signalStopInternal(dispatchCallback: Boolean) {
            stopped.set(true)
            runCatching { bridge?.cancel() }
            clauseQueue.clear()
            clauseQueue.offer(ClauseItem.Finish)
            pcmQueue.clear()
            pcmQueue.offer(PcmItem.EndOfStream)
            synchronized(streamLock) {
                if (activeSession === this) {
                    releaseTrackLocked()
                    activeSession = null
                }
            }
            producerThread?.interrupt()
            consumerThread?.interrupt()
            if (dispatchCallback) {
                dispatchCompletion(natural = false, underruns = 0)
            } else {
                completedDispatched.set(true)
                doneLatch.countDown()
            }
        }

        override fun awaitCompletion(timeoutMs: Long): Boolean =
            doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

        private fun runProducer() {
            isSynthesizing.set(true)
            try {
                while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                    val item = try {
                        clauseQueue.take()
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (item is ClauseItem.Finish) break
                    if (item is ClauseItem.PrecomputedPcm) {
                        val targetRate = DEFAULT_SAMPLE_RATE_HZ
                        val resampled = PcmAudioUtils.resampleLinear(item.samples, item.sampleRateHz, targetRate)
                        val faded = PcmAudioUtils.applyRaisedCosineEdgeFades(resampled, targetRate, fadeMs = 12)
                        if (faded.isNotEmpty()) {
                            enqueuePcmSafely(PcmItem.Chunk(faded, targetRate, isCachedReaction = true))
                        }
                        continue
                    }
                    if (item is ClauseItem.Silence) {
                        val targetRate = DEFAULT_SAMPLE_RATE_HZ
                        val frames = ((targetRate.toLong() * item.durationMs) / 1000L).toInt().coerceAtLeast(1)
                        enqueuePcmSafely(PcmItem.Chunk(FloatArray(frames), targetRate, isCachedReaction = true))
                        continue
                    }
                    val firstItem = item as ClauseItem.Text
                    var text = firstItem.text
                    val clauseRate = firstItem.cadenceRate
                    while (text.length < COALESCE_MIN_CHARS && clauseQueue.peek() is ClauseItem.Text) {
                        val next = clauseQueue.poll() as? ClauseItem.Text ?: break
                        text = "$text ${next.text}"
                    }
                    synthesizeClauseStreaming(text, clauseRate)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "LiteRT producer error", t)
            } finally {
                isSynthesizing.set(false)
                enqueuePcmSafely(PcmItem.EndOfStream)
            }
        }

        private fun synthesizeClauseStreaming(clauseText: String, cadenceRate: Float = 1.0f) {
            val res = ensureLoaded(preferGpu = preferGpu, speakingRate = speakingRate)
            if (res.isFailure) return
            val engine = bridge ?: return

            pipelineTracer?.markTtsSynthStart()
            var labelSent = false
            engine.synthesizeStream(clauseText, voiceKey) { rawSamples, sampleRateHz ->
                if (stopped.get() || playbackGeneration.get() != sessionGen) {
                    return@synthesizeStream false
                }
                val trimmed = trimChunkEdges(rawSamples, sampleRateHz)
                if (trimmed.isNotEmpty()) {
                    pipelineTracer?.markFirstGeneratedAudio()
                    val paced = CadenceAudioTimeScaler.applyPitchPreservingRate(
                        samples = trimmed,
                        sampleRateHz = sampleRateHz,
                        targetRate = cadenceRate
                    )
                    val label = if (!labelSent) {
                        labelSent = true
                        clauseText
                    } else {
                        null
                    }
                    enqueuePcmSafely(PcmItem.Chunk(paced, sampleRateHz, isCachedReaction = false, clauseText = label))
                }
                true
            }
        }

        private fun enqueuePcmSafely(packet: PcmItem) {
            while (!stopped.get() && playbackGeneration.get() == sessionGen) {
                if (pcmQueue.offer(packet, 50, TimeUnit.MILLISECONDS)) return
            }
            if (packet is PcmItem.EndOfStream) {
                pcmQueue.clear()
                pcmQueue.offer(packet)
            }
        }

        private fun runConsumer() {
            var track: AudioTrack? = null
            var trackStarted = false
            var totalFramesWritten = 0L
            var chunkIndex = 0
            val stagedChunks = ArrayList<PcmItem.Chunk>()
            var stagedSamples = 0
            var streamEnded = false

            fun startAndDrainStaged(sr: Int): Boolean {
                if (stagedChunks.isEmpty()) return false
                val targetTrack = track ?: buildAudioTrack(sr)?.also { track = it } ?: return false
                val firstChunk = stagedChunks.first()
                val prefillMax = minOf(firstChunk.samples.size, (sr * PREBUFFER_MS) / 1000)
                val writtenInit = targetTrack.write(firstChunk.samples, 0, prefillMax, AudioTrack.WRITE_BLOCKING)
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
                if (firstChunk.isCachedReaction) {
                    pipelineTracer?.markCachedReactionPlaybackStart()
                } else {
                    pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                }
                onPlaybackStarted?.invoke()
                firstChunk.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                if (prefillMax < firstChunk.samples.size) {
                    totalFramesWritten += writeRemainingSafely(
                        track = targetTrack,
                        samples = firstChunk.samples,
                        offset = prefillMax
                    )
                }
                for (i in 1 until stagedChunks.size) {
                    if (stopped.get() || playbackGeneration.get() != sessionGen) break
                    if (!stagedChunks[i].isCachedReaction) {
                        pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                    }
                    stagedChunks[i].clauseText?.let { clauseAudioStartListener?.invoke(it) }
                    totalFramesWritten += writeRemainingSafely(
                        track = targetTrack,
                        samples = stagedChunks[i].samples,
                        offset = 0
                    )
                }
                stagedChunks.clear()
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
                        if (!trackStarted && stagedChunks.isNotEmpty()) {
                            startAndDrainStaged(stagedChunks.first().sampleRateHz)
                        }
                        break
                    }

                    val chunk = packet as PcmItem.Chunk
                    if (chunk.samples.isEmpty()) continue
                    if (stopped.get() || playbackGeneration.get() != sessionGen) break

                    chunkIndex++
                    if (!chunk.isCachedReaction) {
                        pipelineTracer?.markFirstGeneratedAudio()
                    }

                    if (!trackStarted) {
                        stagedChunks.add(chunk)
                        stagedSamples += chunk.samples.size
                        val minStartSamples = (chunk.sampleRateHz.toLong() * startJitterBufferMs.coerceAtLeast(0)) / 1000L
                        if (stagedSamples >= minStartSamples || !isSynthesizing.get()) {
                            if (!startAndDrainStaged(chunk.sampleRateHz)) break
                        }
                    } else {
                        if (!chunk.isCachedReaction) {
                            pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                        }
                        chunk.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                        val activeOut = track ?: break
                        totalFramesWritten += writeRemainingSafely(
                            track = activeOut,
                            samples = chunk.samples,
                            offset = 0
                        )
                    }
                }

                val natural = !stopped.get() && playbackGeneration.get() == sessionGen && streamEnded
                val activeOut = track
                if (natural && trackStarted && activeOut != null && totalFramesWritten > 0L) {
                    val speechFramesWritten = totalFramesWritten
                    // Write quiet tail cushion so AudioFlinger never reports lookahead underrun on final frame drain.
                    val cushionFrames = (activeOut.sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ) * TAIL_CUSHION_MS) / 1000
                    writeRemainingSafely(activeOut, FloatArray(cushionFrames), 0)
                    waitForDrainSafely(activeOut, speechFramesWritten)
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

        private fun waitForDrainSafely(track: AudioTrack, totalFramesWritten: Long) {
            val sr = track.sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ)
            val maxWaitMs = ((totalFramesWritten * 1000L) / sr) + 1200L
            val deadline = SystemClock.elapsedRealtime() + maxWaitMs
            while (!stopped.get() &&
                playbackGeneration.get() == sessionGen &&
                SystemClock.elapsedRealtime() < deadline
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
                if (underruns > 0) {
                    Log.w(TAG, "LiteRT AudioTrack reported $underruns underruns")
                }
                runCatching { onCompleted(natural) }
                doneLatch.countDown()
            }
        }
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack? = runCatching {
        val sr = sampleRate.coerceAtLeast(DEFAULT_SAMPLE_RATE_HZ)
        val minBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(sr / 10 * 4)
        val targetBuf = maxOf(minBuf * 4, sr * 4) // 1.0s stream buffer absorbs chunk jitter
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

    /**
     * Trims LiteRT Kokoro's long ~300-450ms leading/trailing zero-padding to natural conversational
     * breath boundaries with a soft cosine fade so chunks join smoothly without audible pauses or clicks.
     */
    internal fun trimChunkEdges(
        samples: FloatArray,
        sampleRateHz: Int
    ): FloatArray {
        if (samples.isEmpty()) return samples
        var firstSpeech = 0
        while (firstSpeech < samples.size && abs(samples[firstSpeech]) < SILENCE_THRESHOLD) {
            firstSpeech++
        }
        if (firstSpeech >= samples.size) return FloatArray(0)

        var lastSpeech = samples.size - 1
        while (lastSpeech > firstSpeech && abs(samples[lastSpeech]) < SILENCE_THRESHOLD) {
            lastSpeech--
        }

        val leadSamples = (sampleRateHz * LEAD_KEEP_MS) / 1000
        val tailSamples = (sampleRateHz * TAIL_KEEP_MS) / 1000
        val start = (firstSpeech - leadSamples).coerceAtLeast(0)
        val end = (lastSpeech + tailSamples + 1).coerceAtMost(samples.size)
        val out = samples.copyOfRange(start, end)
        val fadeSamples = minOf((sampleRateHz * EDGE_FADE_MS) / 1000, out.size / 4)
        if (fadeSamples > 2) {
            for (i in 0 until fadeSamples) {
                val gain = (0.5 * (1.0 - cos(PI * i / fadeSamples))).toFloat()
                out[i] *= gain
                val tailIdx = out.size - 1 - i
                out[tailIdx] *= gain
            }
        }
        return out
    }

    private interface NativeKokoroBridge : AutoCloseable {
        val sampleRateHz: Int
        fun synthesizeStream(
            text: String,
            voiceId: String,
            onChunk: (FloatArray, Int) -> Boolean
        )
        fun cancel()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private class Api28Bridge(
        modelPath: String,
        useGpu: Boolean,
        defaultVoiceId: String,
        speakingRate: Float,
        cacheDirPath: String
    ) : NativeKokoroBridge {
        private val tts: TextToSpeech

        override val sampleRateHz: Int

        init {
            val delegate = if (useGpu) Delegate.GPU else Delegate.CPU
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelPath)
                .setDelegate(delegate)
                .build()
            val options = TextToSpeechOptions(
                baseOptions = baseOptions,
                defaultVoiceId = defaultVoiceId,
                defaultLocale = "en-US",
                speakingRate = speakingRate,
                cacheDir = cacheDirPath
            )
            tts = TextToSpeech.create(options)
            sampleRateHz = runCatching {
                tts.listVoices().firstOrNull()?.sampleRateHz ?: DEFAULT_SAMPLE_RATE_HZ
            }.getOrDefault(DEFAULT_SAMPLE_RATE_HZ)
        }

        override fun synthesizeStream(
            text: String,
            voiceId: String,
            onChunk: (FloatArray, Int) -> Boolean
        ) {
            val resolvedLocale = when {
                voiceId.startsWith("bf_", ignoreCase = true) ||
                    voiceId.startsWith("bm_", ignoreCase = true) -> "en-GB"
                else -> "en-US"
            }
            runBlocking {
                tts.synthesizeStream(
                    text = text,
                    options = SynthesisOptions(voiceId = voiceId, locale = resolvedLocale)
                ).collect { chunk ->
                    if (!onChunk(chunk.samples, chunk.sampleRateHz)) {
                        tts.cancel()
                    }
                }
            }
        }

        override fun cancel() {
            tts.cancel()
        }

        override fun close() {
            tts.close()
        }
    }

    companion object {
        private const val TAG = "MediaPipeKokoroTts"
        private const val DEFAULT_SAMPLE_RATE_HZ = 24_000
        private const val FOREGROUND_IDLE_UNLOAD_MS = 300_000L
        private const val BACKGROUND_IDLE_UNLOAD_MS = 45_000L
        private const val COALESCE_MIN_CHARS = 28
        private const val GPU_CACHE_DIR_NAME = "kokoro_litert_gpu_cache"
        private const val CPU_CACHE_DIR_NAME = "kokoro_litert_cpu_cache"
        private const val MAX_CLAUSE_QUEUE = 64
        private const val MAX_PCM_QUEUE = 32
        private const val PREBUFFER_MS = 100
        private const val DEFAULT_START_JITTER_MS = 250
        private const val TAIL_CUSHION_MS = 80
        private const val SILENCE_THRESHOLD = 0.008f
        private const val LEAD_KEEP_MS = 25
        private const val TAIL_KEEP_MS = 70
        private const val EDGE_FADE_MS = 8
    }
}
