package com.opendroid.ai.core.voice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.RunOptions
import ai.onnxruntime.OrtSession.SessionOptions
import ai.onnxruntime.TensorInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class ChatterboxQuantization(val label: String, val suffix: String) {
    Q4("Q4 (4-bit)", "_q4"),
    Q4F16("Q4F16 (4-bit/FP16)", "_q4f16"),
    Q8("Q8 (8-bit)", "_quantized"),
    FP16("FP16 (16-bit)", "_fp16")
}

enum class ChatterboxExecutionMode(val label: String) {
    CPU_DEFAULT("ARM64 CPU"),
    CPU_XNNPACK("ARM64 CPU + XNNPACK"),
    NNAPI_HYBRID("NNAPI / Hybrid")
}

data class ChatterboxGenerationTelemetry(
    val quantization: ChatterboxQuantization,
    val executionMode: ChatterboxExecutionMode,
    val speakerKey: String,
    val loadMs: Long,
    val encodePromptMs: Long,
    val lmTotalMs: Long,
    val speechTokenCount: Int,
    val msPerToken: Float,
    val decoderMs: Long,
    val totalSynthMs: Long,
    val audioDurationMs: Long,
    val rtf: Float,
    val firstAudioMs: Long,
    val usedWatermarker: Boolean
)

/**
 * Native Android ONNX Runtime engine for **Chatterbox Turbo** (ResembleAI, MIT).
 *
 * Architecture & Optimizations:
 * - Supports precomputed speaker conditioning (`t3_cond.f32`, `dec_prompt_token.i32`,
 *   `dec_spk_emb.f32`, `dec_spk_feat.f32`) to skip loading the 220 MB speech_encoder at runtime,
 *   AND supports `speech_encoder*.onnx` when precomputing new authorized reference voices.
 * - Zero-copy native `OnnxTensor` KV-cache recycling across autoregressive GPT-2 LM steps.
 * - Dynamic inspection of `OnnxJavaType` (`FLOAT` vs `FLOAT16`) supporting Q4, Q4F16, Q8, FP16.
 * - Repetition-penalty processor (`1.2f`), temperature + top-p sampling or deterministic greedy,
 *   and bounded generation safety limits.
 * - Persistent sessions with adaptive foreground (300s) / background (45s) idle unload.
 * - Clause-level pipelining into a single persistent 24 kHz [AudioTrack]: sentence N+1 synthesizes
 *   while sentence N plays. (Honesty note: S3Gen `conditional_decoder` operates per complete
 *   clause, not token-by-token sub-clause streaming.)
 * - Immediate cancellation via `OrtSession.RunOptions.setTerminate(true)` + `AudioTrack.stop()`.
 */
class ChatterboxTurboTtsEngine(
    private val voiceModelManager: VoiceModelManager,
    var pipelineTracer: VoicePipelineTracer? = null
) : OfflineKokoroTtsPort {

    private data class PrecomputedSpeakerCond(
        val speakerKey: String,
        val condRows: Int,
        val t3CondFloats: FloatArray, // [1, condRows, 1024]
        val promptTokens: LongArray,  // [1, P]
        val spkEmb: FloatArray,       // [1, 192]
        val featRows: Int,
        val spkFeat: FloatArray       // [1, featRows, 80]
    )

    private data class LoadedSessions(
        val modelDir: File,
        val quantization: ChatterboxQuantization,
        val executionMode: ChatterboxExecutionMode,
        val threadCount: Int,
        val env: OrtEnvironment,
        val tokenizer: Gpt2BpeTokenizer,
        val embedSession: OrtSession,
        val lmSession: OrtSession,
        val decoderSession: OrtSession,
        val encoderSession: OrtSession?,
        val kvNames: List<String>,
        val kvIsFp16: Boolean,
        val embedInputIsFp16: Boolean,
        val lmInputIsFp16: Boolean,
        val decoderInputFp16Map: Map<String, Boolean>,
        val decoderOutName: String
    ) {
        fun close() {
            runCatching { embedSession.close() }
            runCatching { lmSession.close() }
            runCatching { decoderSession.close() }
            runCatching { encoderSession?.close() }
        }
    }

    private val engineLock = Any()
    private val trackLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicLong(0L)
    private val activePlayback = AtomicBoolean(false)
    private val isSynthesizing = AtomicBoolean(false)
    private val synthExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AmeChatterboxSynth").apply { isDaemon = true }
    }

    @Volatile private var loaded: LoadedSessions? = null
    @Volatile private var activeRunOptions: RunOptions? = null
    @Volatile private var loadDurationMsInternal: Long = 0L
    @Volatile private var lastTelemetryInternal: ChatterboxGenerationTelemetry? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeSession: ActiveChatterboxSession? = null
    @Volatile private var idleUnloadMs: Long = FOREGROUND_IDLE_UNLOAD_MS
    private val speakerCache = HashMap<String, PrecomputedSpeakerCond>()

    private val idleUnloadRunnable = Runnable {
        if (!activePlayback.get() && !isSynthesizing.get()) {
            unload()
        }
    }

    var preferredQuantization: ChatterboxQuantization = ChatterboxQuantization.Q4F16
    var preferredExecutionMode: ChatterboxExecutionMode = ChatterboxExecutionMode.CPU_XNNPACK
    var preferQ4DecoderWithF16Lm: Boolean = false
    var numThreads: Int = 4
    var deterministicGreedy: Boolean = true
    var samplingTemperature: Float = DEFAULT_TEMPERATURE
    var samplingTopP: Float = DEFAULT_TOP_P
    var repetitionPenalty: Float = DEFAULT_REPETITION_PENALTY

    val lastTelemetry: ChatterboxGenerationTelemetry?
        get() = lastTelemetryInternal

    override val isLoaded: Boolean
        get() = loaded != null

    override val lastLoadDurationMs: Long
        get() = loadDurationMsInternal

    override val sampleRateHz: Int
        get() = SAMPLE_RATE_HZ

    override fun isModelAvailable(): Boolean = isArchitectureAvailable(TtsModelArchitecture.CHATTERBOX_TURBO)

    override fun isArchitectureAvailable(architecture: TtsModelArchitecture): Boolean =
        architecture == TtsModelArchitecture.CHATTERBOX_TURBO &&
            voiceModelManager.validateChatterboxInstalled() is VoiceModelAvailability.Installed

    override fun warmUp(architecture: TtsModelArchitecture) {
        if (isArchitectureAvailable(architecture)) {
            synthExecutor.execute { ensureLoaded() }
        }
    }

    fun ensureLoaded(
        quantizationOverride: ChatterboxQuantization? = null,
        executionModeOverride: ChatterboxExecutionMode? = null,
        threadOverride: Int? = null
    ): Result<ChatterboxQuantization> {
        cancelIdleUnloadTimer()
        synchronized(engineLock) {
            val availability = voiceModelManager.validateChatterboxInstalled()
            if (availability !is VoiceModelAvailability.Installed) {
                return Result.failure(IllegalStateException("Chatterbox Turbo model is not installed ($availability)"))
            }
            val dir = availability.modelDir
            val targetQuant = resolveAvailableQuantization(dir, quantizationOverride ?: preferredQuantization)
                ?: return Result.failure(IllegalStateException("No complete Chatterbox Turbo ONNX quantization found in ${dir.absolutePath}"))
            val targetExec = executionModeOverride ?: preferredExecutionMode
            val targetThreads = (threadOverride ?: numThreads).coerceIn(1, 8)

            val existing = loaded
            if (existing != null &&
                existing.modelDir == dir &&
                existing.quantization == targetQuant &&
                existing.executionMode == targetExec &&
                existing.threadCount == targetThreads
            ) {
                pipelineTracer?.markTtsInit(cold = false, durationMs = 0L)
                return Result.success(targetQuant)
            }

            releaseLoadedLocked()
            val t0 = SystemClock.elapsedRealtime()
            return try {
                val env = OrtEnvironment.getEnvironment()
                val tokenizerFile = File(dir, "tokenizer.json")
                if (!tokenizerFile.exists()) {
                    throw IllegalStateException("Missing tokenizer.json in ${dir.absolutePath}")
                }
                val tokenizer = Gpt2BpeTokenizer.fromFile(tokenizerFile)

                val suf = targetQuant.suffix
                val decSuf = if (preferQ4DecoderWithF16Lm &&
                    targetQuant == ChatterboxQuantization.Q4F16 &&
                    File(dir, "conditional_decoder_q4.onnx").exists()
                ) {
                    ChatterboxQuantization.Q4.suffix
                } else {
                    suf
                }
                val embedFile = File(dir, "embed_tokens$suf.onnx")
                val lmFile = File(dir, "language_model$suf.onnx")
                val decFile = File(dir, "conditional_decoder$decSuf.onnx")
                val encFile = File(dir, "speech_encoder_q4.onnx").takeIf { it.exists() }
                    ?: File(dir, "speech_encoder$suf.onnx").takeIf { it.exists() }

                val embedSess = env.createSession(embedFile.absolutePath, buildSessionOptions(targetThreads, ChatterboxExecutionMode.CPU_DEFAULT))
                val lmSess = try {
                    env.createSession(lmFile.absolutePath, buildSessionOptions(targetThreads, targetExec))
                } catch (t: Throwable) {
                    if (targetExec != ChatterboxExecutionMode.CPU_DEFAULT) {
                        Log.w(TAG, "Execution mode $targetExec failed on LM (${t.message}); falling back to CPU", t)
                        env.createSession(lmFile.absolutePath, buildSessionOptions(targetThreads, ChatterboxExecutionMode.CPU_DEFAULT))
                    } else {
                        throw t
                    }
                }
                val decSess = try {
                    env.createSession(decFile.absolutePath, buildSessionOptions(targetThreads, targetExec))
                } catch (t: Throwable) {
                    if (targetExec != ChatterboxExecutionMode.CPU_DEFAULT) {
                        Log.w(TAG, "Execution mode $targetExec failed on decoder (${t.message}); falling back to CPU", t)
                        env.createSession(decFile.absolutePath, buildSessionOptions(targetThreads, ChatterboxExecutionMode.CPU_DEFAULT))
                    } else {
                        throw t
                    }
                }
                val encSess = encFile?.let {
                    runCatching {
                        env.createSession(it.absolutePath, buildSessionOptions(targetThreads, ChatterboxExecutionMode.CPU_DEFAULT))
                    }.getOrNull()
                }

                val lmInputs = lmSess.inputInfo
                val kvNames = lmInputs.keys
                    .filter { it.startsWith("past_key_values.") }
                    .sortedWith(compareBy<String>(
                        { it.removePrefix("past_key_values.").substringBefore('.').toIntOrNull() ?: 0 },
                        { if (it.endsWith(".key")) 0 else 1 }
                    ))
                val kvFirstType = kvNames.firstOrNull()?.let { (lmInputs[it]?.info as? TensorInfo)?.type }
                val kvIsFp16 = kvFirstType == OnnxJavaType.FLOAT16

                val lmEmbedType = (lmInputs["inputs_embeds"]?.info as? TensorInfo)?.type
                val lmInputIsFp16 = lmEmbedType == OnnxJavaType.FLOAT16

                val embedOutType = (embedSess.outputInfo.values.firstOrNull()?.info as? TensorInfo)?.type
                val embedIsFp16 = embedOutType == OnnxJavaType.FLOAT16

                val decInputs = decSess.inputInfo
                val decFp16Map = HashMap<String, Boolean>()
                for ((k, v) in decInputs) {
                    decFp16Map[k] = (v.info as? TensorInfo)?.type == OnnxJavaType.FLOAT16
                }
                val decOutName = decSess.outputNames.firstOrNull() ?: "waveform"

                loaded = LoadedSessions(
                    modelDir = dir,
                    quantization = targetQuant,
                    executionMode = targetExec,
                    threadCount = targetThreads,
                    env = env,
                    tokenizer = tokenizer,
                    embedSession = embedSess,
                    lmSession = lmSess,
                    decoderSession = decSess,
                    encoderSession = encSess,
                    kvNames = kvNames,
                    kvIsFp16 = kvIsFp16,
                    embedInputIsFp16 = embedIsFp16,
                    lmInputIsFp16 = lmInputIsFp16,
                    decoderInputFp16Map = decFp16Map,
                    decoderOutName = decOutName
                )
                val loadMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                loadDurationMsInternal = loadMs
                pipelineTracer?.markTtsInit(cold = true, durationMs = loadMs)
                Log.i(TAG, "Loaded Chatterbox Turbo quant=$targetQuant exec=$targetExec threads=$targetThreads loadMs=$loadMs kvFp16=$kvIsFp16")
                Result.success(targetQuant)
            } catch (t: Throwable) {
                releaseLoadedLocked()
                Result.failure(t)
            }
        }
    }

    /**
     * Synthesizes a single clause into 24 kHz mono PCM using ONNX Runtime KV-cached decoding.
     * Can also be invoked by hardware benchmarks with explicit quantization/execution overrides.
     */
    fun synthesizePcm(
        text: String,
        speakerKey: String = KokoroVoiceProfile.CHATTERBOX_C3.speakerKey,
        speed: Float = 1.0f,
        quantization: ChatterboxQuantization? = null,
        executionMode: ChatterboxExecutionMode? = null,
        threadCount: Int? = null
    ): Result<KokoroSynthesisBenchmarkResult> {
        val myGen = generation.get()
        isSynthesizing.set(true)
        try {
            synchronized(engineLock) {
                val loadedRes = ensureLoaded(quantization, executionMode, threadCount)
                if (loadedRes.isFailure) return Result.failure(loadedRes.exceptionOrNull()!!)
                val sess = loaded ?: return Result.failure(IllegalStateException("Chatterbox sessions unavailable"))
                val speakerCond = loadOrComputeSpeakerCond(sess, speakerKey)
                    ?: return Result.failure(IllegalStateException("Speaker conditioning missing for '$speakerKey' in ${sess.modelDir.absolutePath}"))

                val tTotal0 = SystemClock.elapsedRealtime()
                val textTokens = prepareTextTokensWithEot(sess.tokenizer, text.trim())
                if (textTokens.size <= 2) {
                    return Result.failure(IllegalArgumentException("Empty token sequence for text"))
                }

                val runOpts = RunOptions()
                activeRunOptions = runOpts
                try {
                    val pcm = runInferenceClauseLocked(
                        sess = sess,
                        speakerCond = speakerCond,
                        textTokens = textTokens,
                        runOpts = runOpts,
                        checkGeneration = myGen,
                        rawTextLength = text.length
                    )
                    val trimmedPcm = trimSilenceEdges(pcm, SAMPLE_RATE_HZ)
                    val synthMs = (SystemClock.elapsedRealtime() - tTotal0).coerceAtLeast(1L)
                    var peak = 0f
                    for (s in trimmedPcm) {
                        val a = abs(s)
                        if (a > peak) peak = a
                    }
                    val durMs = (trimmedPcm.size * 1000L) / SAMPLE_RATE_HZ
                    val rtf = if (durMs > 0L) synthMs.toFloat() / durMs.toFloat() else 0f
                    scheduleIdleUnloadTimer()
                    return Result.success(
                        KokoroSynthesisBenchmarkResult(
                            loadMs = loadDurationMsInternal,
                            synthesisMs = synthMs,
                            sampleRateHz = SAMPLE_RATE_HZ,
                            sampleCount = trimmedPcm.size,
                            audioDurationMs = durMs,
                            realTimeFactor = rtf,
                            peakAmplitude = peak,
                            samples = trimmedPcm
                        )
                    )
                } finally {
                    activeRunOptions = null
                    runCatching { runOpts.close() }
                }
            }
        } catch (t: Throwable) {
            return Result.failure(t)
        } finally {
            isSynthesizing.set(false)
        }
    }

    /**
     * Generates and caches Chatterbox speaker conditioning (`t3_cond.f32`, `dec_prompt_token.i32`,
     * `dec_spk_emb.f32`, `dec_spk_feat.f32`) from an authorized 24 kHz mono WAV reference if
     * `speech_encoder*.onnx` is staged on device.
     */
    fun generateAndSaveSpeakerConditioning(
        speakerKey: String,
        referenceAudio24k: FloatArray
    ): Result<File> {
        synchronized(engineLock) {
            val loadedRes = ensureLoaded()
            if (loadedRes.isFailure) return Result.failure(loadedRes.exceptionOrNull()!!)
            val sess = loaded ?: return Result.failure(IllegalStateException("Chatterbox unavailable"))
            val encoder = sess.encoderSession
                ?: return Result.failure(IllegalStateException("speech_encoder_q4.onnx is not present in ${sess.modelDir.absolutePath}"))

            val maxSamples = min(referenceAudio24k.size, SAMPLE_RATE_HZ * 12)
            val clipped = referenceAudio24k.copyOf(maxSamples)
            val env = sess.env
            val inputName = encoder.inputNames.firstOrNull() ?: "audio_values"
            val audioTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(clipped), longArrayOf(1L, clipped.size.toLong()))
            try {
                encoder.run(mapOf(inputName to audioTensor)).use { result ->
                    var condEmb: OnnxTensor? = null
                    var promptToken: OnnxTensor? = null
                    var spkEmb: OnnxTensor? = null
                    var spkFeat: OnnxTensor? = null
                    for (entry in result) {
                        val t = entry.value as? OnnxTensor ?: continue
                        val tInfo = t.info ?: continue
                        val shape = tInfo.shape
                        val lastDim = shape.lastOrNull() ?: 0L
                        when {
                            tInfo.type == OnnxJavaType.INT64 || tInfo.type == OnnxJavaType.INT32 -> promptToken = t
                            shape.size == 3 && lastDim == HIDDEN_DIM.toLong() -> condEmb = t
                            shape.size == 2 && lastDim == 192L -> spkEmb = t
                            shape.size == 3 && lastDim == 80L -> spkFeat = t
                        }
                    }
                    val cEmb = condEmb ?: (result[0] as OnnxTensor)
                    val pTok = promptToken ?: (result[1] as OnnxTensor)
                    val sEmb = spkEmb ?: (result[2] as OnnxTensor)
                    val sFeat = spkFeat ?: (result[3] as OnnxTensor)

                    val condShape = (cEmb.info as TensorInfo).shape
                    val featShape = (sFeat.info as TensorInfo).shape
                    val condRows = condShape.getOrElse(1) { 151L }.toInt()
                    val featRows = featShape.getOrElse(1) { 213L }.toInt()

                    val condFloats = extractTensorAsFloatArray(cEmb)
                    val spkEmbFloats = extractTensorAsFloatArray(sEmb)
                    val spkFeatFloats = extractTensorAsFloatArray(sFeat)
                    val promptInts = extractPromptTokensAsInt32(pTok)

                    val speakerDir = File(sess.modelDir, "speakers/$speakerKey").apply { mkdirs() }
                    writeLittleEndianFloats(File(speakerDir, "t3_cond.f32"), condFloats)
                    writeLittleEndianInts(File(speakerDir, "dec_prompt_token.i32"), promptInts)
                    writeLittleEndianFloats(File(speakerDir, "dec_spk_emb.f32"), spkEmbFloats)
                    writeLittleEndianFloats(File(speakerDir, "dec_spk_feat.f32"), spkFeatFloats)

                    speakerCache[speakerKey] = PrecomputedSpeakerCond(
                        speakerKey = speakerKey,
                        condRows = condRows,
                        t3CondFloats = condFloats,
                        promptTokens = LongArray(promptInts.size) { promptInts[it].toLong() },
                        spkEmb = spkEmbFloats,
                        featRows = featRows,
                        spkFeat = spkFeatFloats
                    )
                    return Result.success(speakerDir)
                }
            } finally {
                runCatching { audioTensor.close() }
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
            ?: KokoroVoiceProfile.CHATTERBOX_C3
        return openStreamingSessionForProfile(profile, speed, onPlaybackStarted, onCompleted)
    }

    override fun openStreamingSessionForProfile(
        profile: KokoroVoiceProfile,
        speed: Float,
        onPlaybackStarted: (() -> Unit)?,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): KokoroStreamSession? {
        if (profile.architecture != TtsModelArchitecture.CHATTERBOX_TURBO) return null
        if (!isModelAvailable()) return null

        val myGen = generation.incrementAndGet()
        activeSession?.abort()
        cancelIdleUnloadTimer()

        val builtTrack = buildAudioTrack(SAMPLE_RATE_HZ) ?: return null
        synchronized(trackLock) {
            if (generation.get() != myGen) {
                builtTrack.release()
                return null
            }
            releaseTrackLocked()
            activeTrack = builtTrack
        }

        val session = ActiveChatterboxSession(
            myGen = myGen,
            speakerKey = profile.speakerKey,
            track = builtTrack,
            onPlaybackStarted = onPlaybackStarted,
            onCompleted = onCompleted
        )
        activeSession = session
        activePlayback.set(true)
        session.startThreads()
        return session
    }

    override fun speakStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onCompleted: (completedNaturally: Boolean) -> Unit
    ): Boolean {
        val profile = KokoroVoiceProfile.entries.firstOrNull { it.speakerId == speakerId }
            ?: KokoroVoiceProfile.CHATTERBOX_C3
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

    override fun stop() {
        val nextGen = generation.incrementAndGet()
        runCatching { activeRunOptions?.setTerminate(true) }
        val current = activeSession
        activeSession = null
        current?.signalStopWithoutCallback()
        synchronized(trackLock) {
            releaseTrackLocked()
        }
        activePlayback.set(false)
        if (generation.get() == nextGen) {
            scheduleIdleUnloadTimer()
        }
    }

    override fun unload() {
        stop()
        synchronized(engineLock) {
            releaseLoadedLocked()
            speakerCache.clear()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        val isUiHidden = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        idleUnloadMs = if (isUiHidden) BACKGROUND_IDLE_UNLOAD_MS else FOREGROUND_IDLE_UNLOAD_MS
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            !activePlayback.get() && !isSynthesizing.get()
        ) {
            unload()
        }
    }

    private fun runInferenceClauseLocked(
        sess: LoadedSessions,
        speakerCond: PrecomputedSpeakerCond,
        textTokens: LongArray,
        runOpts: RunOptions,
        checkGeneration: Long,
        rawTextLength: Int
    ): FloatArray {
        val env = sess.env
        val tPrompt0 = SystemClock.elapsedRealtime()
        val textIdsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(textTokens), longArrayOf(1L, textTokens.size.toLong()))
        val textEmbedFloats: FloatArray = try {
            sess.embedSession.run(mapOf("input_ids" to textIdsTensor)).use { res ->
                extractTensorAsFloatArray(res[0] as OnnxTensor)
            }
        } finally {
            runCatching { textIdsTensor.close() }
        }

        val condRows = speakerCond.condRows
        val totalSeqLen = condRows + textTokens.size
        val mergedFloats = FloatArray(totalSeqLen * HIDDEN_DIM)
        System.arraycopy(speakerCond.t3CondFloats, 0, mergedFloats, 0, speakerCond.t3CondFloats.size)
        System.arraycopy(textEmbedFloats, 0, mergedFloats, speakerCond.t3CondFloats.size, textEmbedFloats.size)
        val promptPrepMs = (SystemClock.elapsedRealtime() - tPrompt0).coerceAtLeast(0L)

        // Maintain native OrtSession.Result handles between LM steps to keep KV-cache zero-copy.
        var stepInputsEmbed: OnnxTensor = createFloatOrFp16Tensor(
            env, mergedFloats, longArrayOf(1L, totalSeqLen.toLong(), HIDDEN_DIM.toLong()), sess.lmInputIsFp16
        )
        var kvResultHolder: OrtSession.Result? = null
        val pastTensors = HashMap<String, OnnxTensor>(sess.kvNames.size)
        for (kv in sess.kvNames) {
            pastTensors[kv] = createEmptyKvTensor(env, sess.kvIsFp16)
        }
        val maskBuf = LongArray(totalSeqLen + MAX_NEW_TOKENS_HARD_CAP)
        var maskLen = totalSeqLen
        for (i in 0 until maskLen) maskBuf[i] = 1L

        val generatedSpeechTokens = ArrayList<Long>(256)
        val rng = Random(SystemClock.elapsedRealtime())
        val maxSteps = minOf(MAX_NEW_TOKENS_HARD_CAP, maxOf(72, rawTextLength * 5 + 32))
        val tLm0 = SystemClock.elapsedRealtime()

        try {
            var posStart = 0L
            for (step in 0 until maxSteps) {
                if (generation.get() != checkGeneration) break
                val attnArr = maskBuf.copyOf(maskLen)
                val attnTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(attnArr), longArrayOf(1L, maskLen.toLong()))
                val posLen = if (step == 0) totalSeqLen else 1
                val posArr = LongArray(posLen) { idx -> if (step == 0) idx.toLong() else posStart }
                val posTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(posArr), longArrayOf(1L, posLen.toLong()))

                val feed = HashMap<String, OnnxTensor>(4 + sess.kvNames.size)
                feed["inputs_embeds"] = stepInputsEmbed
                feed["attention_mask"] = attnTensor
                feed["position_ids"] = posTensor
                for ((k, v) in pastTensors) {
                    feed[k] = v
                }

                val stepRes = try {
                    sess.lmSession.run(feed, runOpts)
                } finally {
                    runCatching { attnTensor.close() }
                    runCatching { posTensor.close() }
                    runCatching { stepInputsEmbed.close() }
                }

                val prevResultToClose = kvResultHolder
                if (prevResultToClose == null) {
                    for (t in pastTensors.values) runCatching { t.close() }
                } else {
                    runCatching { prevResultToClose.close() }
                }
                kvResultHolder = stepRes

                val logitsTensor = stepRes[0] as OnnxTensor
                val rawLogits = extractLastStepLogits(logitsTensor)
                applyRepetitionPenalty(rawLogits, generatedSpeechTokens, repetitionPenalty)
                // Suppress premature STOP token during first few acoustic frames
                if (step < MIN_SPEECH_TOKENS) {
                    rawLogits[STOP_SPEECH_TOKEN] = -1e9f
                }

                val nextToken = if (deterministicGreedy || samplingTemperature <= 0.05f) {
                    argmaxLogits(rawLogits)
                } else {
                    sampleTopP(rawLogits, samplingTemperature, samplingTopP, rng)
                }
                if (nextToken == STOP_SPEECH_TOKEN) {
                    break
                }
                generatedSpeechTokens.add(nextToken.toLong())

                // Rebind present_key_values -> past_key_values directly in native ORT memory
                for (j in sess.kvNames.indices) {
                    pastTensors[sess.kvNames[j]] = stepRes[j + 1] as OnnxTensor
                }

                // Embed single generated speech token for step + 1
                val singleIdTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(nextToken.toLong())), longArrayOf(1L, 1L))
                val nextEmbedFloats = try {
                    sess.embedSession.run(mapOf("input_ids" to singleIdTensor)).use { er ->
                        extractTensorAsFloatArray(er[0] as OnnxTensor)
                    }
                } finally {
                    runCatching { singleIdTensor.close() }
                }
                stepInputsEmbed = createFloatOrFp16Tensor(
                    env, nextEmbedFloats, longArrayOf(1L, 1L, HIDDEN_DIM.toLong()), sess.lmInputIsFp16
                )
                posStart = totalSeqLen.toLong() + step.toLong()
                maskBuf[maskLen] = 1L
                maskLen += 1
            }
        } finally {
            runCatching { stepInputsEmbed.close() }
            val lastRes = kvResultHolder
            if (lastRes == null) {
                for (t in pastTensors.values) runCatching { t.close() }
            } else {
                runCatching { lastRes.close() }
            }
        }

        val lmMs = (SystemClock.elapsedRealtime() - tLm0).coerceAtLeast(1L)
        if (generation.get() != checkGeneration || generatedSpeechTokens.isEmpty()) {
            return FloatArray(0)
        }

        // Decode audio via S3Gen conditional_decoder
        val tDec0 = SystemClock.elapsedRealtime()
        val combinedTokens = LongArray(speakerCond.promptTokens.size + generatedSpeechTokens.size + TRAILING_SILENCE_TOKENS)
        System.arraycopy(speakerCond.promptTokens, 0, combinedTokens, 0, speakerCond.promptTokens.size)
        for (i in generatedSpeechTokens.indices) {
            combinedTokens[speakerCond.promptTokens.size + i] = generatedSpeechTokens[i]
        }
        val silenceOffset = speakerCond.promptTokens.size + generatedSpeechTokens.size
        for (k in 0 until TRAILING_SILENCE_TOKENS) {
            combinedTokens[silenceOffset + k] = SILENCE_TOKEN.toLong()
        }

        val tokTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(combinedTokens), longArrayOf(1L, combinedTokens.size.toLong()))
        val embTensor = createFloatOrFp16Tensor(
            env, speakerCond.spkEmb, longArrayOf(1L, speakerCond.spkEmb.size.toLong()),
            sess.decoderInputFp16Map["speaker_embeddings"] == true
        )
        val featTensor = createFloatOrFp16Tensor(
            env, speakerCond.spkFeat, longArrayOf(1L, speakerCond.featRows.toLong(), MEL_BINS.toLong()),
            sess.decoderInputFp16Map["speaker_features"] == true
        )

        val rawWav = try {
            sess.decoderSession.run(
                mapOf(
                    "speech_tokens" to tokTensor,
                    "speaker_embeddings" to embTensor,
                    "speaker_features" to featTensor
                ),
                runOpts
            ).use { decRes ->
                extractTensorAsFloatArray(decRes.get(0) as OnnxTensor)
            }
        } finally {
            runCatching { tokTensor.close() }
            runCatching { embTensor.close() }
            runCatching { featTensor.close() }
        }
        val decMs = (SystemClock.elapsedRealtime() - tDec0).coerceAtLeast(1L)

        // Note: ResembleAI/chatterbox-turbo-ONNX `conditional_decoder` already removes prompt_token
        // internally before outputting `waveform` (verified on S24: durMs matched (tok+3)*40ms, NOT
        // (prompt+tok+3)*40ms, and ResembleAI's reference script uses raw wav with zero prefix slice).
        val generatedWav = rawWav

        val totalMs = promptPrepMs + lmMs + decMs
        val durMs = (generatedWav.size * 1000L) / SAMPLE_RATE_HZ
        val rtf = if (durMs > 0L) totalMs.toFloat() / durMs.toFloat() else 0f
        val tokCount = generatedSpeechTokens.size.coerceAtLeast(1)
        lastTelemetryInternal = ChatterboxGenerationTelemetry(
            quantization = sess.quantization,
            executionMode = sess.executionMode,
            speakerKey = speakerCond.speakerKey,
            loadMs = loadDurationMsInternal,
            encodePromptMs = promptPrepMs,
            lmTotalMs = lmMs,
            speechTokenCount = generatedSpeechTokens.size,
            msPerToken = lmMs.toFloat() / tokCount.toFloat(),
            decoderMs = decMs,
            totalSynthMs = totalMs,
            audioDurationMs = durMs,
            rtf = rtf,
            firstAudioMs = -1L,
            usedWatermarker = false // Honesty: PyTorch PerTh neural watermarker unsupported in ONNX-only mobile runtime
        )
        return generatedWav
    }

    private fun loadOrComputeSpeakerCond(
        sess: LoadedSessions,
        speakerKey: String
    ): PrecomputedSpeakerCond? {
        speakerCache[speakerKey]?.let { return it }
        val baseDir = sess.modelDir
        val subDir = File(baseDir, "speakers/$speakerKey")
        val targetDir = when {
            File(subDir, "t3_cond.f32").exists() -> subDir
            File(baseDir, "t3_cond.f32").exists() -> baseDir
            else -> null
        }

        if (targetDir != null) {
            val t3File = File(targetDir, "t3_cond.f32")
            val tokFile = File(targetDir, "dec_prompt_token.i32")
            val embFile = File(targetDir, "dec_spk_emb.f32")
            val featFile = File(targetDir, "dec_spk_feat.f32")
            if (t3File.exists() && tokFile.exists() && embFile.exists() && featFile.exists()) {
                val t3Floats = readLittleEndianFloats(t3File)
                val promptInts = readLittleEndianInts(tokFile)
                val embFloats = readLittleEndianFloats(embFile)
                val featFloats = readLittleEndianFloats(featFile)
                val condRows = (t3Floats.size / HIDDEN_DIM).coerceAtLeast(1)
                val featRows = (featFloats.size / MEL_BINS).coerceAtLeast(1)
                val cond = PrecomputedSpeakerCond(
                    speakerKey = speakerKey,
                    condRows = condRows,
                    t3CondFloats = t3Floats,
                    promptTokens = LongArray(promptInts.size) { promptInts[it].toLong() },
                    spkEmb = embFloats,
                    featRows = featRows,
                    spkFeat = featFloats
                )
                speakerCache[speakerKey] = cond
                return cond
            }
        }

        // Optional fallback: if raw reference WAV + speech_encoder exist, compute once and cache on disk!
        val refWavFile = listOf(
            File(subDir, "reference.wav"),
            File(baseDir, "${speakerKey}_reference.wav"),
            File(baseDir, "reference.wav")
        ).firstOrNull { it.exists() && it.length() > 44L }
        if (refWavFile != null && sess.encoderSession != null) {
            val samples = readWav24kMono(refWavFile)
            if (samples.isNotEmpty() && generateAndSaveSpeakerConditioning(speakerKey, samples).isSuccess) {
                return speakerCache[speakerKey]
            }
        }
        return null
    }

    private inner class ActiveChatterboxSession(
        private val myGen: Long,
        private val speakerKey: String,
        private val track: AudioTrack,
        private val onPlaybackStarted: (() -> Unit)?,
        private val onCompleted: (completedNaturally: Boolean) -> Unit
    ) : KokoroStreamSession {

        private val clauseQueue = ArrayBlockingQueue<String>(32)
        private val pcmQueue = ArrayBlockingQueue<FloatArray>(16)
        private val doneLatch = CountDownLatch(1)
        private val finishedFlag = AtomicBoolean(false)
        private val abortedFlag = AtomicBoolean(false)
        private val completedDispatched = AtomicBoolean(false)
        private val producerFailed = AtomicBoolean(false)

        fun startThreads() {
            synthExecutor.execute { runProducer() }
            Thread({ runConsumer() }, "AmeChatterboxPlay-$myGen").apply {
                isDaemon = true
                start()
            }
        }

        override fun enqueueClause(text: String) {
            val cleaned = text.trim()
            if (cleaned.isEmpty() || finishedFlag.get() || abortedFlag.get() || generation.get() != myGen) return
            pipelineTracer?.markClauseQueued()
            while (generation.get() == myGen && !finishedFlag.get() && !abortedFlag.get()) {
                if (clauseQueue.offer(cleaned, 50, TimeUnit.MILLISECONDS)) return
            }
        }

        override fun finish() {
            if (finishedFlag.compareAndSet(false, true)) {
                clauseQueue.offer(END_CLAUSE_SENTINEL)
            }
        }

        override fun abort() {
            stop()
            dispatchCompletion(natural = false)
        }

        fun signalStopWithoutCallback() {
            abortedFlag.set(true)
            finishedFlag.set(true)
            clauseQueue.clear()
            clauseQueue.offer(END_CLAUSE_SENTINEL)
            pcmQueue.clear()
            pcmQueue.offer(FloatArray(0))
            doneLatch.countDown()
        }

        override fun awaitCompletion(timeoutMs: Long): Boolean =
            runCatching { doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)

        private fun runProducer() {
            isSynthesizing.set(true)
            try {
                while (generation.get() == myGen && !abortedFlag.get()) {
                    val clause = clauseQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (clause == END_CLAUSE_SENTINEL) break
                    val res = synthesizePcm(text = clause, speakerKey = speakerKey)
                    if (res.isFailure) {
                        producerFailed.set(true)
                        break
                    }
                    val samples = res.getOrNull()?.samples ?: FloatArray(0)
                    if (samples.isNotEmpty() && generation.get() == myGen && !abortedFlag.get()) {
                        pipelineTracer?.markFirstGeneratedAudio()
                        while (generation.get() == myGen && !abortedFlag.get()) {
                            if (pcmQueue.offer(samples, 50, TimeUnit.MILLISECONDS)) break
                        }
                    }
                }
            } catch (_: Throwable) {
                producerFailed.set(true)
            } finally {
                isSynthesizing.set(false)
                while (!pcmQueue.offer(FloatArray(0), 50, TimeUnit.MILLISECONDS)) {
                    if (generation.get() != myGen || abortedFlag.get()) {
                        pcmQueue.clear()
                        pcmQueue.offer(FloatArray(0))
                        break
                    }
                }
            }
        }

        private fun runConsumer() {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            var completedNatural = false
            var totalFrames = 0L
            var startedTrack = false
            var baselineUnderruns = 0
            try {
                while (generation.get() == myGen && !abortedFlag.get()) {
                    val pcm = pcmQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (pcm.isEmpty()) break
                    if (!startedTrack) {
                        synchronized(trackLock) {
                            if (generation.get() != myGen || activeTrack !== track) return@synchronized
                            track.play()
                            startedTrack = true
                        }
                        if (!startedTrack) break
                        baselineUnderruns = runCatching { track.underrunCount }.getOrDefault(0)
                        pipelineTracer?.markAudioTrackStart()
                        onPlaybackStarted?.invoke()
                    }
                    var offset = 0
                    while (offset < pcm.size && generation.get() == myGen && !abortedFlag.get()) {
                        val toWrite = min(4096, pcm.size - offset)
                        val written = track.write(pcm, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                        totalFrames += written
                    }
                }
                if (startedTrack && totalFrames > 0L && generation.get() == myGen && !abortedFlag.get()) {
                    val deadline = SystemClock.elapsedRealtime() + 2500L
                    while (generation.get() == myGen && SystemClock.elapsedRealtime() < deadline) {
                        val head = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(totalFrames)
                        if (head >= totalFrames - (SAMPLE_RATE_HZ / 40)) break
                        Thread.sleep(20)
                    }
                    val underruns = (runCatching { track.underrunCount }.getOrDefault(baselineUnderruns) - baselineUnderruns).coerceAtLeast(0)
                    pipelineTracer?.markPlaybackCompleted(underruns)
                }
                completedNatural = generation.get() == myGen && !abortedFlag.get() && !producerFailed.get()
            } catch (_: Throwable) {
                completedNatural = false
            } finally {
                activePlayback.set(false)
                if (activeSession === this) activeSession = null
                synchronized(trackLock) {
                    if (activeTrack === track) releaseTrackLocked()
                }
                scheduleIdleUnloadTimer()
                dispatchCompletion(completedNatural)
            }
        }

        private fun dispatchCompletion(natural: Boolean) {
            if (completedDispatched.compareAndSet(false, true)) {
                doneLatch.countDown()
                onCompleted(natural && generation.get() == myGen)
            }
        }
    }

    private fun buildSessionOptions(threads: Int, mode: ChatterboxExecutionMode): SessionOptions {
        val opts = SessionOptions()
        opts.setOptimizationLevel(SessionOptions.OptLevel.ALL_OPT)
        opts.setInterOpNumThreads(1)
        opts.setCPUArenaAllocator(true)
        opts.setMemoryPatternOptimization(true)
        when (mode) {
            ChatterboxExecutionMode.CPU_XNNPACK -> {
                // Per ONNX Runtime docs, disable ORT intra-op spinning when delegating to XNNPACK's
                // dedicated pthreadpool so the two threadpools do not contend for big/mid cores.
                opts.setIntraOpNumThreads(1)
                runCatching {
                    opts.addConfigEntry("session.intra_op.allow_spinning", "0")
                    opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                }
            }
            ChatterboxExecutionMode.NNAPI_HYBRID -> {
                opts.setIntraOpNumThreads(threads)
                runCatching { opts.addNnapi() }
            }
            ChatterboxExecutionMode.CPU_DEFAULT -> {
                opts.setIntraOpNumThreads(threads)
            }
        }
        return opts
    }

    private fun resolveAvailableQuantization(
        dir: File,
        preferred: ChatterboxQuantization
    ): ChatterboxQuantization? {
        val candidates = listOf(preferred) + ChatterboxQuantization.entries.filter { it != preferred }
        return candidates.firstOrNull { q ->
            val suf = q.suffix
            File(dir, "embed_tokens$suf.onnx").exists() &&
                File(dir, "language_model$suf.onnx").exists() &&
                File(dir, "conditional_decoder$suf.onnx").exists()
        }
    }

    private fun buildAudioTrack(sr: Int): AudioTrack? = runCatching {
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            .coerceAtLeast(sr / 10 * 4)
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

    private fun releaseTrackLocked() {
        val tr = activeTrack ?: return
        activeTrack = null
        runCatching { tr.pause() }
        runCatching { tr.flush() }
        runCatching { tr.stop() }
        runCatching { tr.release() }
    }

    private fun releaseLoadedLocked() {
        loaded?.close()
        loaded = null
    }

    private fun cancelIdleUnloadTimer() {
        mainHandler.removeCallbacks(idleUnloadRunnable)
    }

    private fun scheduleIdleUnloadTimer() {
        cancelIdleUnloadTimer()
        mainHandler.postDelayed(idleUnloadRunnable, idleUnloadMs)
    }

    private fun createFloatOrFp16Tensor(
        env: OrtEnvironment,
        floats: FloatArray,
        shape: LongArray,
        asFp16: Boolean
    ): OnnxTensor = if (asFp16) {
        val shorts = ShortArray(floats.size) { floatToFloat16Bits(floats[it]) }
        OnnxTensor.createTensor(env, ShortBuffer.wrap(shorts), shape, OnnxJavaType.FLOAT16)
    } else {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), shape)
    }

    private fun createEmptyKvTensor(env: OrtEnvironment, asFp16: Boolean): OnnxTensor {
        val shape = longArrayOf(1L, NUM_KV_HEADS.toLong(), 0L, HEAD_DIM.toLong())
        return if (asFp16) {
            OnnxTensor.createTensor(env, ShortBuffer.allocate(0), shape, OnnxJavaType.FLOAT16)
        } else {
            OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
        }
    }

    private fun extractTensorAsFloatArray(tensor: OnnxTensor): FloatArray {
        val info = tensor.info as TensorInfo
        val count = info.numElements.toInt().coerceAtLeast(0)
        return when (info.type) {
            OnnxJavaType.FLOAT16 -> {
                val sb = tensor.shortBuffer
                sb.rewind()
                FloatArray(count) { float16BitsToFloat(sb.get()) }
            }
            else -> {
                val fb = tensor.floatBuffer
                fb.rewind()
                FloatArray(count).also { fb.get(it) }
            }
        }
    }

    private fun extractLastStepLogits(tensor: OnnxTensor): FloatArray {
        val info = tensor.info as TensorInfo
        val shape = info.shape
        val seqLen = shape.getOrElse(1) { 1L }.toInt().coerceAtLeast(1)
        val vocab = shape.getOrElse(2) { SPEECH_VOCAB_SIZE.toLong() }.toInt().coerceAtLeast(1)
        val startIdx = (seqLen - 1) * vocab
        return when (info.type) {
            OnnxJavaType.FLOAT16 -> {
                val sb = tensor.shortBuffer
                sb.position(startIdx)
                FloatArray(vocab) { float16BitsToFloat(sb.get()) }
            }
            else -> {
                val fb = tensor.floatBuffer
                fb.position(startIdx)
                FloatArray(vocab).also { fb.get(it) }
            }
        }
    }

    private fun applyRepetitionPenalty(logits: FloatArray, priorTokens: List<Long>, penalty: Float) {
        if (penalty <= 1.0f || priorTokens.isEmpty()) return
        for (rawTok in priorTokens) {
            val tok = rawTok.toInt()
            if (tok in logits.indices) {
                val v = logits[tok]
                logits[tok] = if (v < 0f) v * penalty else v / penalty
            }
        }
    }

    private fun argmaxLogits(logits: FloatArray): Int {
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        for (i in logits.indices) {
            if (logits[i] > bestVal) {
                bestVal = logits[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun sampleTopP(logits: FloatArray, temp: Float, topP: Float, rng: Random): Int {
        val maxLogit = logits.maxOrNull() ?: 0f
        val probs = FloatArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp(((logits[i] - maxLogit) / temp).toDouble())
            probs[i] = e.toFloat()
            sum += e
        }
        if (sum <= 0.0) return argmaxLogits(logits)
        val inv = (1.0 / sum).toFloat()
        for (i in probs.indices) probs[i] *= inv

        // Top-p nucleus over top-64 candidates for zero GC overhead per step
        val topIndices = IntArray(min(64, probs.size)) { -1 }
        val topProbs = FloatArray(topIndices.size)
        for (i in probs.indices) {
            val p = probs[i]
            if (p <= topProbs.last()) continue
            var ins = topIndices.size - 1
            while (ins > 0 && topProbs[ins - 1] < p) {
                topProbs[ins] = topProbs[ins - 1]
                topIndices[ins] = topIndices[ins - 1]
                ins--
            }
            topProbs[ins] = p
            topIndices[ins] = i
        }
        var cum = 0f
        var cutoff = 0
        while (cutoff < topIndices.size && topIndices[cutoff] >= 0) {
            cum += topProbs[cutoff]
            cutoff++
            if (cum >= topP) break
        }
        val r = rng.nextFloat() * cum.coerceAtLeast(1e-6f)
        var acc = 0f
        for (k in 0 until cutoff) {
            acc += topProbs[k]
            if (acc >= r && topIndices[k] >= 0) return topIndices[k]
        }
        return topIndices[0].takeIf { it >= 0 } ?: argmaxLogits(logits)
    }

    private fun trimSilenceEdges(pcm: FloatArray, sr: Int): FloatArray {
        if (pcm.isEmpty()) return pcm
        var start = 0
        while (start < pcm.size && abs(pcm[start]) < SILENCE_TRIM_THRESHOLD) start++
        if (start >= pcm.size) return FloatArray(0)
        var end = pcm.size - 1
        while (end > start && abs(pcm[end]) < SILENCE_TRIM_THRESHOLD) end--
        val pad = (sr * 35) / 1000
        val s = (start - pad).coerceAtLeast(0)
        val e = (end + pad + 1).coerceAtMost(pcm.size)
        return pcm.copyOfRange(s, e)
    }

    private fun readLittleEndianFloats(file: File): FloatArray {
        val bytes = file.readBytes()
        val count = bytes.size / 4
        val bb = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { bb.float }
    }

    private fun writeLittleEndianFloats(file: File, arr: FloatArray) {
        val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in arr) bb.putFloat(v)
        file.writeBytes(bb.array())
    }

    private fun readLittleEndianInts(file: File): IntArray {
        val bytes = file.readBytes()
        val count = bytes.size / 4
        val bb = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(count) { bb.int }
    }

    private fun writeLittleEndianInts(file: File, arr: IntArray) {
        val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in arr) bb.putInt(v)
        file.writeBytes(bb.array())
    }

    private fun extractPromptTokensAsInt32(tensor: OnnxTensor): IntArray {
        val info = tensor.info as TensorInfo
        val count = info.numElements.toInt().coerceAtLeast(0)
        return when (info.type) {
            OnnxJavaType.INT64 -> {
                val lb = tensor.longBuffer
                lb.rewind()
                IntArray(count) { lb.get().toInt() }
            }
            else -> {
                val ib = tensor.intBuffer
                ib.rewind()
                IntArray(count) { ib.get() }
            }
        }
    }

    private fun readWav24kMono(file: File): FloatArray = runCatching {
        val bytes = file.readBytes()
        if (bytes.size <= 44) return FloatArray(0)
        val count = (bytes.size - 44) / 2
        val bb = ByteBuffer.wrap(bytes, 44, count * 2).order(ByteOrder.LITTLE_ENDIAN)
        FloatArray(count) { bb.short / 32768f }
    }.getOrDefault(FloatArray(0))

    companion object {
        private const val TAG = "ChatterboxTurboTts"
        const val SAMPLE_RATE_HZ = 24_000
        private const val HIDDEN_DIM = 1024
        private const val MEL_BINS = 80
        private const val NUM_KV_HEADS = 16
        private const val HEAD_DIM = 64
        private const val SPEECH_VOCAB_SIZE = 6563
        private const val STOP_SPEECH_TOKEN = 6562
        private const val SILENCE_TOKEN = 4299
        private const val SAMPLES_PER_TOKEN = 960
        private const val TRAILING_SILENCE_TOKENS = 3
        private const val MIN_SPEECH_TOKENS = 6
        private const val MAX_NEW_TOKENS_HARD_CAP = 700
        private const val DEFAULT_TEMPERATURE = 0.78f
        private const val DEFAULT_TOP_P = 0.92f
        private const val DEFAULT_REPETITION_PENALTY = 1.2f
        private const val FOREGROUND_IDLE_UNLOAD_MS = 300_000L
        private const val BACKGROUND_IDLE_UNLOAD_MS = 45_000L
        private const val SILENCE_TRIM_THRESHOLD = 0.006f
        private const val END_CLAUSE_SENTINEL = "\u0000__CHATTERBOX_END__"

        fun optimalThreadCount(): Int =
            Runtime.getRuntime().availableProcessors().coerceIn(4, 6)

        /**
         * ResembleAI/chatterbox-turbo-ONNX `tokenizer.json` uses a `TemplateProcessing` post-processor
         * appending two `<|endoftext|>` (`50256`) tokens after the encoded text sequence.
         * Inside `embed_tokens*.onnx`, tokens `[:-2]` map through `text_emb` and `[-2:]` map through
         * `speech_emb` (remapping `50256 -> 6561` START_SPEECH_TOKEN) so both ALL text tokens and two
         * speech-start conditioning vectors reach the GPT-2 LM without truncating the last two words.
         */
        fun prepareTextTokensWithEot(tokenizer: Gpt2BpeTokenizer, text: String): LongArray {
            val raw = tokenizer.encode(text)
            if (raw.isEmpty()) return raw
            if (raw.size >= 2 && raw[raw.size - 1] == EOT_TOKEN_ID && raw[raw.size - 2] == EOT_TOKEN_ID) {
                return raw
            }
            val out = LongArray(raw.size + 2)
            System.arraycopy(raw, 0, out, 0, raw.size)
            out[raw.size] = EOT_TOKEN_ID
            out[raw.size + 1] = EOT_TOKEN_ID
            return out
        }

        private const val EOT_TOKEN_ID = 50256L

        /** IEEE 754 float32 -> float16 bit conversion (safe & exact for normal weights). */
        fun floatToFloat16Bits(value: Float): Short {
            val fbits = java.lang.Float.floatToIntBits(value)
            val sign = (fbits ushr 16) and 0x8000
            var valExp = (fbits and 0x7FFFFFFF) + 0x1000
            if (valExp >= 0x47800000) {
                if ((fbits and 0x7FFFFFFF) >= 0x47800000) {
                    return (if (valExp < 0x7F800000) sign or 0x7C00 else sign or 0x7C00 or ((fbits and 0x007FFFFF) ushr 13)).toShort()
                }
                return (sign or 0x7BFF).toShort()
            }
            if (valExp >= 0x38800000) {
                return (sign or ((valExp - 0x38000000) ushr 13)).toShort()
            }
            if (valExp < 0x33000000) {
                return sign.toShort()
            }
            val shifted = (fbits and 0x7FFFFFFF) ushr 23
            return (sign or (((fbits and 0x7FFFFF or 0x800000) + (0x800000 ushr (shifted - 102))) ushr (126 - shifted))).toShort()
        }

        fun float16BitsToFloat(hbits: Short): Float {
            val h = hbits.toInt() and 0xFFFF
            var mant = h and 0x03FF
            var exp = h and 0x7C00
            if (exp == 0x7C00) {
                exp = 0x3FC00
            } else if (exp != 0) {
                exp += 0x1C000
                if (mant == 0 && exp > 0x1C400) {
                    return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or (exp shl 13) or 0x3FF)
                }
            } else if (mant != 0) {
                exp = 0x1C400
                do {
                    mant = mant shl 1
                    exp -= 0x400
                } while ((mant and 0x400) == 0)
                mant = mant and 0x3FF
            }
            return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or ((exp or mant) shl 13))
        }
    }
}
