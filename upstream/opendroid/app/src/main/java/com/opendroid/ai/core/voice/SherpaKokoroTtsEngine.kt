package com.opendroid.ai.core.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * Shared PCM helpers for inline ALIVE expression playback on 24 kHz AudioTrack sessions.
 */
internal object PcmAudioUtils {
    fun removeDcOffsetIfNeeded(
        samples: FloatArray,
        threshold: Float = 0.0015f
    ): FloatArray {
        if (samples.isEmpty()) return samples
        var sum = 0.0
        for (s in samples) sum += s.toDouble()
        val mean = sum / samples.size.toDouble()
        if (kotlin.math.abs(mean) <= threshold.toDouble()) return samples
        val dc = mean.toFloat()
        return FloatArray(samples.size) { idx ->
            (samples[idx] - dc).coerceIn(-1.0f, 1.0f)
        }
    }

    fun applyRaisedCosineEdgeFades(
        samples: FloatArray,
        sampleRateHz: Int,
        fadeMs: Int = 12
    ): FloatArray {
        if (samples.isEmpty() || sampleRateHz <= 0) return samples
        val fadeSamples = ((sampleRateHz * fadeMs) / 1000).coerceAtMost(samples.size / 3)
        if (fadeSamples <= 1) return samples
        val out = samples.copyOf()
        for (i in 0 until fadeSamples) {
            val gain = 0.5f * (1f - cos((PI * (i + 1)) / fadeSamples).toFloat())
            out[i] *= gain
            val tailIdx = out.size - 1 - i
            out[tailIdx] *= gain
        }
        return out
    }

    fun resampleLinear(
        samples: FloatArray,
        fromRateHz: Int,
        toRateHz: Int
    ): FloatArray {
        if (samples.isEmpty() || fromRateHz <= 0 || toRateHz <= 0 || fromRateHz == toRateHz) {
            return samples
        }
        val ratio = fromRateHz.toDouble() / toRateHz.toDouble()
        val outLen = ((samples.size.toDouble() / ratio).toInt()).coerceAtLeast(1)
        val out = FloatArray(outLen)
        val maxIdx = samples.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, maxIdx)
            val idx1 = (idx0 + 1).coerceAtMost(maxIdx)
            val frac = (srcPos - idx0).toFloat()
            out[i] = samples[idx0] * (1f - frac) + samples[idx1] * frac
        }
        return out
    }
}

/**
 * Incremental clause-streaming handle backed by a single persistent [AudioTrack] and
 * serialized Kokoro synthesis queue so sentence N+1 synthesizes while sentence N plays.
 */
interface KokoroStreamSession {
    fun enqueueClause(text: String)
    fun enqueueClause(text: String, cadenceRate: Float) {
        enqueueClause(text)
    }
    /** Schedules precomputed 24 kHz mono PCM (approved ALIVE vocalizations) inline on the same AudioTrack. */
    fun enqueuePrecomputedPcm(samples: FloatArray, sampleRateHz: Int = 24_000) {}
    /** Schedules a clean silent pause on the same continuous AudioTrack without tearing down playback. */
    fun enqueueSilenceMs(durationMs: Int) {}
    /** Optional genuine playback-sink callback fired when audio for [clauseText] starts writing to AudioTrack. */
    fun setOnClauseAudioStartListener(listener: ((clauseText: String) -> Unit)?) {}
    fun finish()
    fun abort()
    fun awaitCompletion(timeoutMs: Long = 120_000L): Boolean
}

/**
 * Abstraction for offline neural TTS synthesis and streaming chunk playback so unit tests
 * and higher-level routing can exercise cancellation and lazy loading deterministically.
 */
interface OfflineKokoroTtsPort {
    val isLoaded: Boolean
    val lastLoadDurationMs: Long
    val sampleRateHz: Int
    fun isModelAvailable(): Boolean
    fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean = isModelAvailable()
    fun warmUp(architecture: TtsModelArchitecture = TtsModelArchitecture.KOKORO_82M) {}
    fun warmUpSmart(outputProvider: VoiceOutputProvider = VoiceOutputProvider.AUTO) { warmUp() }
    fun openStreamingSession(
        speakerId: Int,
        speed: Float,
        onPlaybackStarted: (() -> Unit)? = null,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = null
    fun openStreamingSessionForProfile(
        profile: KokoroVoiceProfile,
        speed: Float,
        onPlaybackStarted: (() -> Unit)? = null,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = openStreamingSession(profile.speakerId, speed, onPlaybackStarted, onCompleted)
    fun openOmniVoiceTurnSession(
        identityId: String,
        speed: Float,
        explicitMode: OmniVoiceGenerationMode? = null,
        preferLowLatency: Boolean = false,
        onPlaybackStarted: (() -> Unit)? = null,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = null
    fun isOmniVoiceReadyForTurn(config: com.opendroid.ai.data.models.LLMConfig? = null): Boolean = false
    fun omniVoiceDiagnostics(): String = ""
    fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean
    fun speakStreamingForProfile(
        text: String,
        profile: KokoroVoiceProfile,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean = speakStreaming(text, profile.speakerId, speed, onCompleted)
    fun pausePlayback(): Boolean = false
    fun resumePlayback(): Boolean = false
    fun setTransientDucking(ducked: Boolean) {}
    fun stop()
    fun unload()
    fun onTrimMemory(level: Int) {}
}

data class KokoroSynthesisBenchmarkResult(
    val loadMs: Long,
    val synthesisMs: Long,
    val sampleRateHz: Int,
    val sampleCount: Int,
    val audioDurationMs: Long,
    val realTimeFactor: Float,
    val peakAmplitude: Float,
    val samples: FloatArray
)

/**
 * Genuine on-device Kokoro-82M INT8 neural TTS engine running via Sherpa-ONNX 2.0.4 (`OfflineTts`).
 *
 * Operation WHITE II optimizations (benchmarked on Galaxy S24 SM-S921B):
 * - Uses 4 CPU threads (best measured S24 throughput vs 1, 2, 6, 8, XNNPACK, and NNAPI).
 * - Decouples Sherpa native synthesis from [AudioTrack.write] via a bounded PCM queue +
 *   dedicated audio playback thread with 120 ms initial pre-buffer, preventing callback stalls.
 * - Maintains one persistent [AudioTrack] per conversational reply with trimmed edge silence,
 *   gentle 3 ms cross-fade joins, and 90s idle warm-residency so turn 2+ avoids 3s cold reloads.
 */
class SherpaKokoroTtsEngine(
    private val voiceModelManager: VoiceModelManager,
    private val idleUnloadMs: Long = DEFAULT_IDLE_UNLOAD_MS,
    private val pipelineTracer: VoicePipelineTracer? = null
) : OfflineKokoroTtsPort {

    private val engineLock = Any()
    private val trackLock = Any()
    private val generation = AtomicLong(0L)
    private val activePlayback = AtomicBoolean(false)
    private val synthExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AmeKokoroSynth").apply { isDaemon = true }
    }
    private val idleHandler: Handler? = runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
    private val idleUnloadRunnable = Runnable {
        if (!activePlayback.get() && activeSession == null && !isSynthesizing.get()) {
            synchronized(engineLock) {
                if (!activePlayback.get() && activeSession == null && !isSynthesizing.get()) {
                    releaseTtsLocked()
                }
            }
        }
    }

    @Volatile private var offlineTts: OfflineTts? = null
    @Volatile private var loadedModelDirPath: String? = null
    @Volatile private var loadedArchitecture: TtsModelArchitecture? = null
    @Volatile private var cachedSampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    @Volatile private var loadDurationMsInternal: Long = 0L
    @Volatile private var activeSession: ActiveKokoroStreamSession? = null
    private val isSynthesizing = AtomicBoolean(false)
    private var activeTrack: AudioTrack? = null

    @Volatile
    var lastUnderrunCount: Int = 0
        private set

    override val isLoaded: Boolean
        get() = offlineTts != null

    override val lastLoadDurationMs: Long
        get() = loadDurationMsInternal

    override val sampleRateHz: Int
        get() = cachedSampleRateHz

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean =
        architecture == TtsModelArchitecture.KOKORO_82M &&
            voiceModelManager.validateInstalled() is VoiceModelAvailability.Installed

    override fun isModelAvailable(): Boolean =
        isArchitectureAvailable(TtsModelArchitecture.KOKORO_82M)

    override fun warmUp(architecture: TtsModelArchitecture) {
        if (isArchitectureAvailable(architecture)) {
            synthExecutor.execute { ensureLoaded(architecture) }
        }
    }

    fun ensureLoaded(architecture: TtsModelArchitecture = TtsModelArchitecture.KOKORO_82M): Result<Unit> {
        cancelIdleUnloadTimer()
        synchronized(engineLock) {
            if (architecture != TtsModelArchitecture.KOKORO_82M) {
                return Result.failure(IllegalArgumentException("Unsupported production architecture: ${architecture.name}"))
            }
            val availability = voiceModelManager.validateInstalled()
            if (availability !is VoiceModelAvailability.Installed) {
                return Result.failure(IllegalStateException("${architecture.name} voice model is not installed ($availability)"))
            }
            val dir = availability.modelDir
            if (offlineTts != null &&
                loadedArchitecture == architecture &&
                loadedModelDirPath == dir.absolutePath
            ) {
                pipelineTracer?.markTtsInit(cold = false, durationMs = 0L)
                return Result.success(Unit)
            }
            releaseTtsLocked()

            val t0 = SystemClock.elapsedRealtime()
            return try {
                val lexiconFiles = voiceModelManager.resolveLexiconPaths(dir)

                val modelConfig = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath,
                        voices = File(dir, "voices.bin").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = File(dir, "espeak-ng-data").absolutePath,
                        lexicon = lexiconFiles,
                        lang = "en",
                        dictDir = "",
                        lengthScale = 1.0f
                    ),
                    numThreads = optimalThreadCount(),
                    debug = false,
                    provider = "cpu"
                )
                val config = OfflineTtsConfig(
                    model = modelConfig,
                    ruleFsts = "",
                    ruleFars = "",
                    maxNumSentences = 1,
                    silenceScale = DEFAULT_SILENCE_SCALE
                )
                val created = OfflineTts(assetManager = null, config = config)
                offlineTts = created
                loadedArchitecture = architecture
                loadedModelDirPath = dir.absolutePath
                cachedSampleRateHz = created.sampleRate().takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE_HZ
                val loadMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                loadDurationMsInternal = loadMs
                pipelineTracer?.markTtsInit(cold = true, durationMs = loadMs)
                Result.success(Unit)
            } catch (t: Throwable) {
                releaseTtsLocked()
                Result.failure(t)
            }
        }
    }

    /**
     * Synthesizes [text] into PCM float samples cleanly without opening speaker output;
     * useful for unit/hardware benchmarks and telemetry.
     */
    fun synthesizePcm(
        text: String,
        speakerId: Int = KokoroVoiceProfile.AME_WHITE.speakerId,
        speed: Float = KokoroModelSpec.DEFAULT_SPEED,
        architecture: TtsModelArchitecture = KokoroVoiceProfile.entries
            .firstOrNull { it.speakerId == speakerId }?.architecture ?: TtsModelArchitecture.KOKORO_82M
    ): Result<KokoroSynthesisBenchmarkResult> {
        isSynthesizing.set(true)
        try {
            synchronized(engineLock) {
                val loaded = ensureLoaded(architecture)
                if (loaded.isFailure) return Result.failure(loaded.exceptionOrNull()!!)
                val engine = offlineTts ?: return Result.failure(IllegalStateException("OfflineTts unavailable"))

                val t0 = SystemClock.elapsedRealtime()
                val genConfig = GenerationConfig(
                    silenceScale = DEFAULT_SILENCE_SCALE,
                    speed = speed.coerceIn(0.6f, 1.5f),
                    sid = speakerId
                )
                val generated = engine.generateWithConfig(text, genConfig)
                val synthMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                val samples = generated.samples
                val sr = generated.sampleRate.takeIf { it > 0 } ?: cachedSampleRateHz
                var peak = 0f
                for (s in samples) {
                    val a = abs(s)
                    if (a > peak) peak = a
                }
                val audioDurationMs = if (sr > 0) (samples.size * 1000L) / sr else 0L
                val rtf = if (audioDurationMs > 0L) synthMs.toFloat() / audioDurationMs.toFloat() else 0f
                scheduleIdleUnloadTimer()
                return Result.success(
                    KokoroSynthesisBenchmarkResult(
                        loadMs = loadDurationMsInternal,
                        synthesisMs = synthMs,
                        sampleRateHz = sr,
                        sampleCount = samples.size,
                        audioDurationMs = audioDurationMs,
                        realTimeFactor = rtf,
                        peakAmplitude = peak,
                        samples = samples
                    )
                )
            }
        } finally {
            isSynthesizing.set(false)
        }
    }

    override fun openStreamingSession(
        speakerId: Int,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = openStreamingSessionInternal(
        architecture = KokoroVoiceProfile.entries
            .firstOrNull { it.speakerId == speakerId }?.architecture ?: TtsModelArchitecture.KOKORO_82M,
        speakerId = speakerId,
        speed = speed,
        onPlaybackStarted = onPlaybackStarted,
        onCompleted = onCompleted
    )

    override fun openStreamingSessionForProfile(
        profile: KokoroVoiceProfile,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? = openStreamingSessionInternal(
        architecture = profile.architecture,
        speakerId = profile.speakerId,
        speed = speed,
        onPlaybackStarted = onPlaybackStarted,
        onCompleted = onCompleted
    )

    private fun openStreamingSessionInternal(
        architecture: TtsModelArchitecture,
        speakerId: Int,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        if (!isArchitectureAvailable(architecture)) return null
        val myGen = generation.incrementAndGet()
        activeSession?.abort()
        cancelIdleUnloadTimer()

        val sr = if (loadedArchitecture == architecture && cachedSampleRateHz > 0) {
            cachedSampleRateHz
        } else {
            DEFAULT_SAMPLE_RATE_HZ
        }
        val builtTrack = buildAudioTrack(sr) ?: return null

        synchronized(trackLock) {
            if (generation.get() != myGen) {
                builtTrack.release()
                return null
            }
            releaseTrackLocked()
            activeTrack = builtTrack
        }

        val session = ActiveKokoroStreamSession(
            myGen = myGen,
            architecture = architecture,
            sampleRate = sr,
            speakerId = speakerId,
            clampedSpeed = speed.coerceIn(0.65f, 1.5f),
            track = builtTrack,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
        activeSession = session
        activePlayback.set(true)
        session.startThreads()
        return session
    }

    override fun speakStreamingForProfile(
        text: String,
        profile: KokoroVoiceProfile,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean = speakStreamingInternal(text, profile.architecture, profile.speakerId, speed, onCompleted)

    override fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean = speakStreamingInternal(
        text = text,
        architecture = KokoroVoiceProfile.entries
            .firstOrNull { it.speakerId == speakerId }?.architecture ?: TtsModelArchitecture.KOKORO_82M,
        speakerId = speakerId,
        speed = speed,
        onCompleted = onCompleted
    )

    private fun speakStreamingInternal(
        text: String,
        architecture: TtsModelArchitecture,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val sentences = splitIntoSpokenSentences(text)
        if (sentences.isEmpty()) {
            onCompleted(true)
            return true
        }
        if (ensureLoaded(architecture).isFailure) return false

        val session = openStreamingSessionInternal(
            architecture = architecture,
            speakerId = speakerId,
            speed = speed,
            onPlaybackStarted = null,
            onCompleted = onCompleted
        ) ?: return false

        for (sentence in sentences) {
            session.enqueueClause(sentence)
        }
        session.finish()
        return session.awaitCompletion(timeoutMs = 180_000L)
    }

    override fun stop() {
        generation.incrementAndGet()
        activePlayback.set(false)
        activeSession?.signalStopWithoutCallback()
        activeSession = null
        synchronized(trackLock) {
            releaseTrackLocked()
        }
        scheduleIdleUnloadTimer()
    }

    override fun unload() {
        stop()
        cancelIdleUnloadTimer()
        synchronized(engineLock) {
            releaseTtsLocked()
        }
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack? = runCatching {
        val minBufferBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(4096)
        // ~1.0s PCM float headroom absorbs multi-clause decode jitter without long initial delay.
        val bufferBytes = maxOf(minBufferBytes * 2, sampleRate * 4)

        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }.getOrNull()

    private fun cancelIdleUnloadTimer() {
        idleHandler?.removeCallbacks(idleUnloadRunnable)
    }

    private fun scheduleIdleUnloadTimer() {
        if (idleUnloadMs <= 0L) return
        idleHandler?.removeCallbacks(idleUnloadRunnable)
        idleHandler?.postDelayed(idleUnloadRunnable, idleUnloadMs)
    }

    private fun releaseTrackLocked() {
        activeTrack?.let { t ->
            runCatching {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    t.pause()
                    t.flush()
                }
                t.release()
            }
        }
        activeTrack = null
    }

    private fun releaseTtsLocked() {
        runCatching { offlineTts?.release() }
        offlineTts = null
        loadedArchitecture = null
        loadedModelDirPath = null
        loadDurationMsInternal = 0L
    }

    private sealed interface ClauseMessage {
        data class Text(val text: String, val cadenceRate: Float = 1.0f) : ClauseMessage
        data class PrecomputedPcm(val samples: FloatArray, val sampleRateHz: Int) : ClauseMessage
        data class Silence(val durationMs: Int) : ClauseMessage
        data object EndOfStream : ClauseMessage
    }

    private sealed interface PcmPacket {
        data class Samples(
            val pcm: FloatArray,
            val isClauseTail: Boolean,
            val isCachedReaction: Boolean = false,
            val clauseText: String? = null
        ) : PcmPacket
        data object EndOfStream : PcmPacket
    }

    private inner class ActiveKokoroStreamSession(
        private val myGen: Long,
        private val architecture: TtsModelArchitecture,
        private val sampleRate: Int,
        private val speakerId: Int,
        private val clampedSpeed: Float,
        private val track: AudioTrack,
        private val onPlaybackStarted: (() -> Unit)?,
        private val onCompleted: (completedNaturally: Boolean) -> Unit
    ) : KokoroStreamSession {

        private val clauseQueue = ArrayBlockingQueue<ClauseMessage>(64)
        private val pcmQueue = ArrayBlockingQueue<PcmPacket>(32)
        private val doneLatch = CountDownLatch(1)
        private val finishedFlag = AtomicBoolean(false)
        private val completedDispatched = AtomicBoolean(false)
        private val producerFailed = AtomicBoolean(false)
        private val activeClauses = AtomicInteger(0)
        @Volatile private var clauseAudioStartListener: ((String) -> Unit)? = null

        override fun setOnClauseAudioStartListener(listener: ((clauseText: String) -> Unit)?) {
            clauseAudioStartListener = listener
        }

        fun startThreads() {
            // Producer: serialized Kokoro native synthesis decoupled from AudioTrack writes.
            synthExecutor.execute { runProducer() }
            // Consumer: pre-buffers ~120ms PCM and feeds persistent AudioTrack smoothly.
            Thread({ runConsumer() }, "AmeKokoroPlayback-$myGen").apply {
                isDaemon = true
                start()
            }
        }

        override fun enqueueClause(text: String) {
            enqueueClause(text, cadenceRate = 1.0f)
        }

        override fun enqueueClause(text: String, cadenceRate: Float) {
            val cleaned = text.trim()
            if (cleaned.isEmpty() || finishedFlag.get() || generation.get() != myGen) return
            pipelineTracer?.markClauseQueued()
            activeClauses.incrementAndGet()
            while (generation.get() == myGen && !finishedFlag.get()) {
                if (clauseQueue.offer(ClauseMessage.Text(cleaned, cadenceRate), 50, TimeUnit.MILLISECONDS)) {
                    return
                }
            }
        }

        override fun enqueuePrecomputedPcm(samples: FloatArray, sampleRateHz: Int) {
            if (samples.isEmpty() || finishedFlag.get() || generation.get() != myGen) return
            pipelineTracer?.markClauseQueued()
            activeClauses.incrementAndGet()
            while (generation.get() == myGen && !finishedFlag.get()) {
                if (clauseQueue.offer(ClauseMessage.PrecomputedPcm(samples, sampleRateHz), 50, TimeUnit.MILLISECONDS)) {
                    return
                }
            }
        }

        override fun enqueueSilenceMs(durationMs: Int) {
            val clamped = durationMs.coerceIn(20, 600)
            if (finishedFlag.get() || generation.get() != myGen) return
            while (generation.get() == myGen && !finishedFlag.get()) {
                if (clauseQueue.offer(ClauseMessage.Silence(clamped), 50, TimeUnit.MILLISECONDS)) {
                    return
                }
            }
        }

        override fun finish() {
            if (finishedFlag.compareAndSet(false, true)) {
                clauseQueue.offer(ClauseMessage.EndOfStream)
            }
        }

        override fun abort() {
            val t0 = SystemClock.elapsedRealtimeNanos()
            signalStopWithoutCallback()
            dispatchCompletion(natural = false, underruns = 0)
            val stopMs = ((SystemClock.elapsedRealtimeNanos() - t0).coerceAtLeast(0L)) / 1_000_000L
            pipelineTracer?.recordCancellationMs(stopMs)
        }

        fun signalStopWithoutCallback() {
            finishedFlag.set(true)
            clauseQueue.clear()
            clauseQueue.offer(ClauseMessage.EndOfStream)
            pcmQueue.clear()
            pcmQueue.offer(PcmPacket.EndOfStream)
            doneLatch.countDown()
        }

        override fun awaitCompletion(timeoutMs: Long): Boolean {
            return runCatching { doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        }

        private fun runProducer() {
            isSynthesizing.set(true)
            try {
                if (generation.get() != myGen) return
                synchronized(engineLock) {
                    if (generation.get() != myGen) return
                    if (ensureLoaded(architecture).isFailure) {
                        producerFailed.set(true)
                        return
                    }
                    val engine = offlineTts
                    if (engine == null) {
                        producerFailed.set(true)
                        return
                    }

                    val genConfig = GenerationConfig(
                        silenceScale = DEFAULT_SILENCE_SCALE,
                        speed = clampedSpeed,
                        sid = speakerId
                    )
                    var firstChunkEmitted = false
                    var clauseIndex = 0

                    while (generation.get() == myGen) {
                        val msg = clauseQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                        if (msg === ClauseMessage.EndOfStream) break
                        if (msg is ClauseMessage.PrecomputedPcm) {
                            val resampled = PcmAudioUtils.resampleLinear(msg.samples, msg.sampleRateHz, sampleRate)
                            val faded = PcmAudioUtils.applyRaisedCosineEdgeFades(resampled, sampleRate, fadeMs = 12)
                            if (faded.isNotEmpty()) {
                                enqueuePcmSafely(PcmPacket.Samples(faded, isClauseTail = true, isCachedReaction = true))
                            }
                            clauseIndex += 1
                            continue
                        }
                        if (msg is ClauseMessage.Silence) {
                            val frames = ((sampleRate.toLong() * msg.durationMs) / 1000L).toInt().coerceAtLeast(1)
                            enqueuePcmSafely(PcmPacket.Samples(FloatArray(frames), isClauseTail = false, isCachedReaction = true))
                            continue
                        }
                        val textMsg = msg as ClauseMessage.Text
                        val text = textMsg.text
                        val clauseSpeed = (clampedSpeed * textMsg.cadenceRate).coerceIn(0.75f, 1.35f)
                        val clauseGenConfig = if (kotlin.math.abs(clauseSpeed - clampedSpeed) >= 0.02f) {
                            GenerationConfig(
                                silenceScale = DEFAULT_SILENCE_SCALE,
                                speed = clauseSpeed,
                                sid = speakerId
                            )
                        } else {
                            genConfig
                        }
                        var pendingChunk: FloatArray? = null
                        var clauseLabelAssigned = false
                        pipelineTracer?.markTtsSynthStart()

                        engine.generateWithConfigAndCallback(text, clauseGenConfig) { chunk ->
                            if (generation.get() != myGen) {
                                0
                            } else if (chunk.isEmpty()) {
                                1
                            } else {
                                if (!firstChunkEmitted) {
                                    firstChunkEmitted = true
                                    pipelineTracer?.markFirstGeneratedAudio()
                                }
                                val copy = chunk.copyOf()
                                // Hold one chunk so we can trim trailing silence cleanly at clause boundary.
                                val prev = pendingChunk
                                if (prev != null) {
                                    val label = if (!clauseLabelAssigned) {
                                        clauseLabelAssigned = true
                                        text
                                    } else {
                                        null
                                    }
                                    enqueuePcmSafely(PcmPacket.Samples(prev, isClauseTail = false, isCachedReaction = false, clauseText = label))
                                }
                                pendingChunk = copy
                                if (generation.get() == myGen) 1 else 0
                            }
                        }

                        val tail = pendingChunk
                        if (tail != null && generation.get() == myGen) {
                            val processed = trimAndSmoothClauseJoin(
                                samples = tail,
                                sampleRate = sampleRate,
                                prependPauseMs = if (clauseIndex > 0) INTER_CLAUSE_PAUSE_MS else 0
                            )
                            if (processed.isNotEmpty()) {
                                val label = if (!clauseLabelAssigned) text else null
                                enqueuePcmSafely(PcmPacket.Samples(processed, isClauseTail = true, isCachedReaction = false, clauseText = label))
                            }
                        }
                        clauseIndex += 1
                    }
                }
            } catch (_: Throwable) {
                producerFailed.set(true)
            } finally {
                isSynthesizing.set(false)
                // Signal end of audio stream unconditionally so consumer never hangs.
                while (!pcmQueue.offer(PcmPacket.EndOfStream, 50, TimeUnit.MILLISECONDS)) {
                    if (generation.get() != myGen) {
                        pcmQueue.clear()
                        pcmQueue.offer(PcmPacket.EndOfStream)
                        break
                    }
                }
            }
        }

        private fun enqueuePcmSafely(packet: PcmPacket) {
            while (generation.get() == myGen) {
                if (pcmQueue.offer(packet, 50, TimeUnit.MILLISECONDS)) return
            }
        }

        private fun runConsumer() {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            var completedNaturally = true
            var underrunsAtEnd = 0
            try {
                val targetPreBufferSamples = (sampleRate * PREBUFFER_MS) / 1000
                val preBuffer = ArrayList<PcmPacket.Samples>()
                var preBufferSamples = 0
                var startedTrack = false
                var baselineUnderruns = 0
                var totalFramesWritten = 0L

                while (generation.get() == myGen) {
                    val packet = pcmQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (packet === PcmPacket.EndOfStream) {
                        if (!startedTrack && preBuffer.isNotEmpty() && generation.get() == myGen) {
                            val firstIsCached = preBuffer.first().isCachedReaction
                            startedTrack = startTrackIfStillValid(firstIsCached)
                            if (startedTrack) {
                                baselineUnderruns = runCatching { track.underrunCount }.getOrDefault(0)
                                for (pkt in preBuffer) {
                                    if (!pkt.isCachedReaction) {
                                        pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                                    }
                                    pkt.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                                    totalFramesWritten += writeFloatPcmSafely(track, pkt.pcm, myGen)
                                }
                            }
                            preBuffer.clear()
                        }
                        break
                    }
                    val samplePkt = packet as PcmPacket.Samples
                    if (!startedTrack) {
                        preBuffer += samplePkt
                        preBufferSamples += samplePkt.pcm.size
                        if (preBufferSamples >= targetPreBufferSamples) {
                            val firstIsCached = preBuffer.first().isCachedReaction
                            startedTrack = startTrackIfStillValid(firstIsCached)
                            if (startedTrack) {
                                baselineUnderruns = runCatching { track.underrunCount }.getOrDefault(0)
                                for (pkt in preBuffer) {
                                    if (!pkt.isCachedReaction) {
                                        pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                                    }
                                    pkt.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                                    totalFramesWritten += writeFloatPcmSafely(track, pkt.pcm, myGen)
                                }
                            }
                            preBuffer.clear()
                        }
                    } else {
                        if (!samplePkt.isCachedReaction) {
                            pipelineTracer?.markMeaningfulSpeechPlaybackStart()
                        }
                        samplePkt.clauseText?.let { clauseAudioStartListener?.invoke(it) }
                        totalFramesWritten += writeFloatPcmSafely(track, samplePkt.pcm, myGen)
                    }
                }

                // Wait briefly for hardware buffer to finish draining cleanly if still active.
                if (startedTrack && generation.get() == myGen && totalFramesWritten > 0L) {
                    waitForDrainSafely(totalFramesWritten)
                    underrunsAtEnd = (runCatching { track.underrunCount }.getOrDefault(baselineUnderruns) - baselineUnderruns)
                        .coerceAtLeast(0)
                    lastUnderrunCount = underrunsAtEnd
                }
                completedNaturally = generation.get() == myGen && !producerFailed.get()
            } catch (_: Throwable) {
                completedNaturally = false
            } finally {
                activePlayback.set(false)
                if (activeSession === this) activeSession = null
                synchronized(trackLock) {
                    if (activeTrack === track) {
                        releaseTrackLocked()
                    }
                }
                if (completedNaturally) {
                    pipelineTracer?.markPlaybackCompleted(underrunsAtEnd)
                }
                scheduleIdleUnloadTimer()
                dispatchCompletion(completedNaturally, underrunsAtEnd)
            }
        }

        private fun startTrackIfStillValid(firstIsCached: Boolean = false): Boolean {
            synchronized(trackLock) {
                if (generation.get() != myGen || activeTrack !== track) return false
                track.play()
            }
            if (firstIsCached) {
                pipelineTracer?.markCachedReactionPlaybackStart()
            } else {
                pipelineTracer?.markMeaningfulSpeechPlaybackStart()
            }
            onPlaybackStarted?.invoke()
            return true
        }

        private fun waitForDrainSafely(totalFramesWritten: Long) {
            val pollDeadline = SystemClock.elapsedRealtime() + 2500L
            while (generation.get() == myGen && SystemClock.elapsedRealtime() < pollDeadline) {
                val head = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(totalFramesWritten)
                if (head >= totalFramesWritten - (sampleRate / 40)) {
                    break
                }
                Thread.sleep(20)
            }
        }

        private fun dispatchCompletion(natural: Boolean, underruns: Int) {
            if (completedDispatched.compareAndSet(false, true)) {
                doneLatch.countDown()
                onCompleted(natural && generation.get() == myGen)
            }
        }
    }

    private fun writeFloatPcmSafely(track: AudioTrack?, samples: FloatArray, activeGen: Long): Long {
        if (track == null || samples.isEmpty() || generation.get() != activeGen) return 0L
        var offset = 0
        while (offset < samples.size && generation.get() == activeGen) {
            val count = min(4096, samples.size - offset)
            val written = runCatching {
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(-1)
            if (written <= 0) break
            com.opendroid.ai.core.lovq.LovqOutputEnvelopeBridge.emitPcmChunk(
                samples = samples,
                offset = offset,
                count = written,
                playbackHeadFrames = runCatching { track.playbackHeadPosition }.getOrDefault(0),
                sampleRateHz = track.sampleRate
            )
            offset += written
        }
        return offset.toLong()
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000
        const val DEFAULT_SILENCE_SCALE = 0.08f
        const val DEFAULT_IDLE_UNLOAD_MS = 90_000L
        private const val PREBUFFER_MS = 75
        private const val INTER_CLAUSE_PAUSE_MS = 22
        private const val MAX_KOKORO_THREADS = 4

        /**
         * S24 benchmark showed 4 CPU threads outperform 1, 2, 6, 8 threads, XNNPACK, and NNAPI
         * due to Cortex-X4/A720 scheduling vs little-core contention.
         */
        fun optimalThreadCount(): Int =
            Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_KOKORO_THREADS)

        /**
         * Trims excessive trailing model silence (preserving gentle 3ms decay ramp) and prepends
         * a brief conversational inter-clause cushion cleanly without audible clicks.
         */
        fun trimAndSmoothClauseJoin(
            samples: FloatArray,
            sampleRate: Int,
            prependPauseMs: Int = 0
        ): FloatArray {
            if (samples.isEmpty()) return samples
            val threshold = 0.0025f
            val tailMargin = (sampleRate * 0.020f).toInt()
            val fadeSamples = (sampleRate * 0.003f).toInt().coerceAtLeast(1)

            var end = samples.size - 1
            while (end > 0 && abs(samples[end]) < threshold) {
                end--
            }
            val trimmedEnd = min(samples.size, end + tailMargin)
            if (trimmedEnd <= 0) return FloatArray(0)

            val padSamples = if (prependPauseMs > 0) (sampleRate * prependPauseMs) / 1000 else 0
            val out = FloatArray(padSamples + trimmedEnd)
            System.arraycopy(samples, 0, out, padSamples, trimmedEnd)

            // Smooth fade-in and fade-out at clause edges to prevent PCM discontinuity clicks.
            val fadeInCount = min(fadeSamples, trimmedEnd)
            for (i in 0 until fadeInCount) {
                out[padSamples + i] *= (i.toFloat() / fadeInCount.toFloat())
            }
            val fadeOutCount = min(fadeSamples, trimmedEnd)
            for (i in 0 until fadeOutCount) {
                val idx = out.size - 1 - i
                out[idx] *= (i.toFloat() / fadeOutCount.toFloat())
            }
            return out
        }

        /**
         * Splits conversational text into compact spoken clauses/sentences so first audio chunk
         * begins promptly while preserving natural punctuation cadence.
         */
        fun splitIntoSpokenSentences(text: String): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()
            val rawParts = trimmed.split(Regex("""(?<=[.!?])\s+|\n+"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (rawParts.isEmpty()) return listOf(trimmed)

            // Coalesce ultra-short fragments (< 14 chars) with the next sentence for smoother prosody.
            val merged = mutableListOf<String>()
            var buffer = ""
            for (part in rawParts) {
                buffer = if (buffer.isEmpty()) part else "$buffer $part"
                if (buffer.length >= 14) {
                    merged += buffer
                    buffer = ""
                }
            }
            if (buffer.isNotEmpty()) {
                if (merged.isNotEmpty()) {
                    merged[merged.lastIndex] = "${merged.last()} $buffer"
                } else {
                    merged += buffer
                }
            }
            return merged
        }
    }
}
