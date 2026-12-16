package com.opendroid.ai.core.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Abstraction for offline neural TTS synthesis and streaming chunk playback so unit tests
 * and higher-level routing can exercise cancellation and lazy loading deterministically.
 */
interface OfflineKokoroTtsPort {
    val isLoaded: Boolean
    val lastLoadDurationMs: Long
    val sampleRateHz: Int
    fun isModelAvailable(): Boolean
    fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean
    fun stop()
    fun unload()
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
 * Genuine on-device Kokoro-82M INT8 neural TTS engine running via our existing
 * Sherpa-ONNX 2.0.4 runtime (`OfflineTts`).
 *
 * - Lazy loads the ONNX graph on first speech request rather than at app startup.
 * - Splits text into natural conversational sentences and streams generated audio blocks
 *   straight into `AudioTrack` via `generateWithCallback` for low-latency first audio.
 * - Checks generation tokens inside every synthesis callback for instant cancellation
 *   and Emergency Stop compliance.
 */
class SherpaKokoroTtsEngine(
    private val voiceModelManager: VoiceModelManager
) : OfflineKokoroTtsPort {

    private val engineLock = Any()
    private val trackLock = Any()
    private val generation = AtomicLong(0L)
    private val activePlayback = AtomicBoolean(false)

    @Volatile private var offlineTts: OfflineTts? = null
    @Volatile private var loadedModelDirPath: String? = null
    @Volatile private var cachedSampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    @Volatile private var loadDurationMsInternal: Long = 0L
    private var activeTrack: AudioTrack? = null

    override val isLoaded: Boolean
        get() = offlineTts != null

    override val lastLoadDurationMs: Long
        get() = loadDurationMsInternal

    override val sampleRateHz: Int
        get() = cachedSampleRateHz

    override fun isModelAvailable(): Boolean =
        voiceModelManager.validateInstalled() is VoiceModelAvailability.Installed

    fun ensureLoaded(): Result<Unit> {
        synchronized(engineLock) {
            val availability = voiceModelManager.validateInstalled()
            if (availability !is VoiceModelAvailability.Installed) {
                return Result.failure(IllegalStateException("Kokoro voice model is not installed ($availability)"))
            }
            val dir = availability.modelDir
            if (offlineTts != null && loadedModelDirPath == dir.absolutePath) {
                return Result.success(Unit)
            }
            releaseTtsLocked()

            val t0 = SystemClock.elapsedRealtime()
            return try {
                val lexiconFiles = listOf("lexicon-us-en.txt", "lexicon-gb-en.txt")
                    .map { File(dir, it) }
                    .filter { it.exists() }
                    .joinToString(",") { it.absolutePath }

                val kokoroConfig = OfflineTtsKokoroModelConfig(
                    model = File(dir, "model.int8.onnx").absolutePath,
                    voices = File(dir, "voices.bin").absolutePath,
                    tokens = File(dir, "tokens.txt").absolutePath,
                    dataDir = File(dir, "espeak-ng-data").absolutePath,
                    lexicon = lexiconFiles,
                    lang = "en",
                    dictDir = "",
                    lengthScale = 1.0f
                )
                val modelConfig = OfflineTtsModelConfig(
                    kokoro = kokoroConfig,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                val config = OfflineTtsConfig(
                    model = modelConfig,
                    ruleFsts = "",
                    ruleFars = "",
                    maxNumSentences = 2,
                    silenceScale = 0.25f
                )
                val created = OfflineTts(assetManager = null, config = config)
                offlineTts = created
                loadedModelDirPath = dir.absolutePath
                cachedSampleRateHz = created.sampleRate().takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE_HZ
                loadDurationMsInternal = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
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
        speed: Float = KokoroModelSpec.DEFAULT_SPEED
    ): Result<KokoroSynthesisBenchmarkResult> {
        val loaded = ensureLoaded()
        if (loaded.isFailure) return Result.failure(loaded.exceptionOrNull()!!)
        val engine = offlineTts ?: return Result.failure(IllegalStateException("OfflineTts unavailable"))

        val t0 = SystemClock.elapsedRealtime()
        val generated = engine.generate(text, speakerId, speed.coerceIn(0.6f, 1.5f))
        val synthMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        val samples = generated.samples
        val sr = generated.sampleRate.takeIf { it > 0 } ?: cachedSampleRateHz
        var peak = 0f
        for (s in samples) {
            val abs = kotlin.math.abs(s)
            if (abs > peak) peak = abs
        }
        val audioDurationMs = if (sr > 0) (samples.size * 1000L) / sr else 0L
        val rtf = if (audioDurationMs > 0L) synthMs.toFloat() / audioDurationMs.toFloat() else 0f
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

    override fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val sentences = splitIntoSpokenSentences(text)
        if (sentences.isEmpty()) {
            onCompleted(true)
            return true
        }
        if (ensureLoaded().isFailure) return false
        val engine = offlineTts ?: return false

        val myGen = generation.incrementAndGet()
        activePlayback.set(true)
        var completedNaturally = true
        var track: AudioTrack? = null

        try {
            val sr = cachedSampleRateHz
            val minBufferBytes = AudioTrack.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(4096)
            val bufferBytes = maxOf(minBufferBytes * 2, sr / 4 * 4) // ~250ms float headroom

            val builtTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            synchronized(trackLock) {
                if (generation.get() != myGen) {
                    builtTrack.release()
                    completedNaturally = false
                    return true
                }
                releaseTrackLocked()
                activeTrack = builtTrack
                builtTrack.play()
                track = builtTrack
            }

            val clampedSpeed = speed.coerceIn(0.65f, 1.5f)
            val pauseSamples = FloatArray((sr * 0.14f).toInt())

            for ((index, sentence) in sentences.withIndex()) {
                if (generation.get() != myGen) {
                    completedNaturally = false
                    break
                }
                engine.generateWithCallback(sentence, speakerId, clampedSpeed) { chunk ->
                    if (generation.get() != myGen || chunk.isEmpty()) {
                        if (generation.get() != myGen) 0 else 1
                    } else {
                        writeFloatPcmSafely(track, chunk, myGen)
                        if (generation.get() == myGen) 1 else 0
                    }
                }
                if (generation.get() == myGen && index < sentences.lastIndex && pauseSamples.isNotEmpty()) {
                    writeFloatPcmSafely(track, pauseSamples, myGen)
                }
            }
            return true
        } catch (_: Throwable) {
            completedNaturally = false
            return false
        } finally {
            activePlayback.set(false)
            synchronized(trackLock) {
                if (activeTrack === track) {
                    releaseTrackLocked()
                }
            }
            onCompleted(completedNaturally && generation.get() == myGen)
        }
    }

    override fun stop() {
        generation.incrementAndGet()
        activePlayback.set(false)
        synchronized(trackLock) {
            releaseTrackLocked()
        }
    }

    override fun unload() {
        stop()
        synchronized(engineLock) {
            releaseTtsLocked()
        }
    }

    private fun writeFloatPcmSafely(track: AudioTrack?, samples: FloatArray, activeGen: Long) {
        if (track == null || samples.isEmpty() || generation.get() != activeGen) return
        var offset = 0
        while (offset < samples.size && generation.get() == activeGen) {
            val count = min(4096, samples.size - offset)
            val written = runCatching {
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(-1)
            if (written <= 0) break
            offset += written
        }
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
        loadedModelDirPath = null
        loadDurationMsInternal = 0L
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000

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
