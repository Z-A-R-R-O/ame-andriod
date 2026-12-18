package com.opendroid.ai.core.voice

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Genuine on-device keyword spotter backed by k2-fsa Sherpa-ONNX (Zipformer INT8 transducer).
 * Runs completely offline with zero network calls or audio persistence.
 */
class SherpaOnnxWakeEngine(
    private val context: Context,
    private val elapsedRealtimeNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() }
) : KeywordSpotterEngine {

    private val lock = Any()
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var initializedConfig: WakeEngineConfig? = null

    @Volatile
    override var isInitialized: Boolean = false
        private set

    @Volatile
    override var initDurationMs: Long = 0L
        private set

    override fun initialize(config: WakeEngineConfig): Result<Unit> = synchronized(lock) {
        if (isInitialized && initializedConfig == config && spotter != null && stream != null) {
            return Result.success(Unit)
        }
        releaseLocked()

        val tStartNs = elapsedRealtimeNanos()
        val assetManager = context.assets
        val integrity = WakeModelIntegrityValidator.validateFromAssets(assetManager)
        if (integrity is ModelIntegrityResult.Invalid) {
            return Result.failure(IllegalStateException(integrity.reason))
        }
        val validTokens = (integrity as ModelIntegrityResult.Valid).validTokens

        val keywordLines = WakeKeywordCatalog.buildKeywordLines(config)
        val invalidTokens = WakeKeywordCatalog.validateKeywordTokens(keywordLines, validTokens)
        if (invalidTokens.isNotEmpty()) {
            return Result.failure(
                IllegalArgumentException("Unsupported wake phoneme tokens: ${invalidTokens.joinToString()}")
            )
        }
        if (keywordLines.isEmpty()) {
            return Result.failure(IllegalArgumentException("No wake keywords configured"))
        }

        return try {
            val baseDir = WakeModelSpec.ASSET_DIR
            val transducer = OnlineTransducerModelConfig(
                encoder = "$baseDir/${WakeModelSpec.ENCODER_ASSET}",
                decoder = "$baseDir/${WakeModelSpec.DECODER_ASSET}",
                joiner = "$baseDir/${WakeModelSpec.JOINER_ASSET}"
            )
            val modelConfig = OnlineModelConfig(
                transducer = transducer,
                tokens = "$baseDir/${WakeModelSpec.TOKENS_ASSET}",
                numThreads = config.numThreads.coerceIn(1, 2),
                debug = false,
                provider = "cpu",
                modelType = "zipformer2"
            )
            val kwsConfig = KeywordSpotterConfig(
                featConfig = FeatureConfig(
                    sampleRate = WakeModelSpec.SAMPLE_RATE_HZ,
                    featureDim = WakeModelSpec.FEATURE_DIM,
                    dither = 0.0f
                ),
                modelConfig = modelConfig,
                maxActivePaths = 4,
                keywordsFile = "$baseDir/${WakeModelSpec.KEYWORDS_ASSET}",
                keywordsScore = config.sensitivity.keywordsScore,
                keywordsThreshold = config.sensitivity.keywordsThreshold,
                numTrailingBlanks = 1
            )

            val createdSpotter = KeywordSpotter(assetManager, kwsConfig)
            val activeKeywords = keywordLines.joinToString("\n")
            val createdStream = createdSpotter.createStream(activeKeywords)

            spotter = createdSpotter
            stream = createdStream
            initializedConfig = config
            isInitialized = true
            initDurationMs = ((elapsedRealtimeNanos() - tStartNs) / 1_000_000L).coerceAtLeast(0L)
            Result.success(Unit)
        } catch (t: Throwable) {
            releaseLocked()
            Result.failure(IllegalStateException("Failed to initialize Sherpa-ONNX wake engine: ${t.message}", t))
        }
    }

    override fun acceptAudioChunk(
        samples: FloatArray,
        sampleCount: Int,
        sampleRateHz: Int
    ): String? = synchronized(lock) {
        val activeSpotter = spotter ?: return null
        val activeStream = stream ?: return null
        val count = sampleCount.coerceIn(0, samples.size)
        if (count == 0) return null

        val chunk = if (count == samples.size) samples else samples.copyOf(count)
        activeStream.acceptWaveform(chunk, sampleRateHz)
        while (activeSpotter.isReady(activeStream)) {
            activeSpotter.decode(activeStream)
            val result = activeSpotter.getResult(activeStream)
            val matched = result.keyword.trim()
            if (matched.isNotEmpty()) {
                activeSpotter.reset(activeStream)
                return matched
            }
        }
        return null
    }

    /**
     * Flushes the transducer decoder lookahead by appending trailing silence at the end of
     * prerecorded evaluation clips. Production streaming uses continuous microphone frames.
     */
    fun flushTrailingSilence(silenceSamples: Int = 9600): String? = synchronized(lock) {
        val zeros = FloatArray(silenceSamples)
        return acceptAudioChunk(zeros, zeros.size, WakeModelSpec.SAMPLE_RATE_HZ)
    }

    override fun resetStream() {
        synchronized(lock) {
            val activeSpotter = spotter ?: return
            val activeStream = stream ?: return
            runCatching { activeSpotter.reset(activeStream) }
        }
    }

    override fun release() = synchronized(lock) {
        releaseLocked()
    }

    private fun releaseLocked() {
        isInitialized = false
        initializedConfig = null
        stream?.let { s -> runCatching { s.release() } }
        stream = null
        spotter?.let { sp -> runCatching { sp.release() } }
        spotter = null
    }
}
