package com.opendroid.ai.core.voice

import kotlinx.serialization.Serializable

/**
 * Supported wake phrase modes evaluated independently because standalone "Ame"
 * carries a higher risk of false activations than "Hey Ame".
 */
@Serializable
enum class WakePhraseMode(val label: String, val summary: String) {
    HEY_AME(
        label = "Hey AME / Hey Ameila / Hey Amy",
        summary = "Responds to \"Hey Ameila\", \"Hey AME\", and \"Hey Amy\" with low false activations."
    ),
    AME_ONLY(
        label = "Ameila / AME / Amy only",
        summary = "Short single-word triggers (Ameila, AME, or Amy); strict acoustic check active."
    ),
    BOTH(
        label = "All 6 Phrases (Recommended for Always Alive)",
        summary = "Responds to Ameila, Hey Ameila, Ame, Hey Ame, Amy, and Hey Amy."
    )
}

/**
 * Configurable pronunciation profiles for "Ame" / "Ameila" mapped onto validated CMU ARPAbet tokens
 * in sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.
 */
@Serializable
enum class WakePronunciation(val displayName: String, val phoneticHint: String) {
    AH_MEH("Ah-meh · Ameila (Default)", "/ɑːmɛ/ · /əˈmeɪlə/"),
    AH_MAY("Ah-may", "/ɑːmeɪ/ · /əˈmeɪlə/"),
    AY_MEE("Ay-mee", "/eɪmiː/ · /əˈmeɪlə/"),
    CUSTOM("Custom phonemes", "Space-separated tokens from tokens.txt")
}

/**
 * Sensitivity presets calibrated against sherpa-onnx KWS Zipformer offline sweeps.
 */
@Serializable
enum class WakeSensitivity(
    val label: String,
    val keywordsScore: Float,
    val keywordsThreshold: Float
) {
    CONSERVATIVE("Conservative", keywordsScore = 1.65f, keywordsThreshold = 0.16f),
    BALANCED("Balanced", keywordsScore = 2.05f, keywordsThreshold = 0.09f),
    SENSITIVE("Sensitive", keywordsScore = 2.35f, keywordsThreshold = 0.06f)
}

/**
 * Effective wake configuration passed to the local wake-word engine.
 */
data class WakeEngineConfig(
    val phraseMode: WakePhraseMode = WakePhraseMode.BOTH,
    val pronunciation: WakePronunciation = WakePronunciation.AH_MEH,
    val customPhonemes: String = "",
    val sensitivity: WakeSensitivity = WakeSensitivity.BALANCED,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val numThreads: Int = DEFAULT_NUM_THREADS,
    val preRollDurationMs: Long = DEFAULT_PRE_ROLL_MS
) {
    val preRollSamples: Int
        get() = ((preRollDurationMs.coerceIn(800L, 2_000L) * WakeModelSpec.SAMPLE_RATE_HZ) / 1000L).toInt()

    companion object {
        const val DEFAULT_COOLDOWN_MS = 2000L
        const val DEFAULT_NUM_THREADS = 2
        const val DEFAULT_PRE_ROLL_MS = 800L
    }
}

/**
 * False-trigger and runtime health counters without storing any recorded audio or conversation text.
 */
data class WakeDiagnostics(
    val engineName: String = "sherpa-onnx-kws-zipformer-zh-en-3M",
    val modelVersion: String = WakeModelSpec.MODEL_VERSION,
    val modelReady: Boolean = false,
    val initTimeMs: Long = 0L,
    val framesProcessed: Long = 0L,
    val lastFrameInferenceMs: Double = 0.0,
    val peakFrameInferenceMs: Double = 0.0,
    val detectionsCount: Long = 0L,
    val suppressedDuplicateCount: Long = 0L,
    val lastDetectedPhrase: String? = null,
    val lastSuppressedReason: String? = null,
    val lastError: String? = null,
    val bufferedSamples: Int = 0,
    val lastWakeRms: Float = 0f,
    val lastWakeSnrRatio: Float = 0f
)

/**
 * Pinned model metadata, SHA-256 checksums, and required audio parameters for the bundled
 * Apache-2.0 INT8 model (`sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20`).
 */
object WakeModelSpec {
    const val MODEL_VERSION = "zh-en-3M-2025-12-20-int8"
    const val ASSET_DIR = "wake/zh-en-3m"
    const val SOURCE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.tar.bz2"
    const val LICENSE_SPDX = "Apache-2.0"

    const val SAMPLE_RATE_HZ = 16000
    const val FEATURE_DIM = 80
    const val CHUNK_SAMPLES = 1600 // 100 ms per frame at 16 kHz
    const val RING_BUFFER_CAPACITY_SAMPLES = 32000 // Bounded 2.0 s volatile RAM pre-roll buffer

    const val ENCODER_ASSET = "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER_ASSET = "decoder-epoch-13-avg-2-chunk-16-left-64.onnx"
    const val JOINER_ASSET = "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS_ASSET = "tokens.txt"
    const val KEYWORDS_ASSET = "keywords.txt"

    data class ExpectedFile(
        val fileName: String,
        val expectedBytes: Long,
        val expectedSha256: String
    )

    val REQUIRED_MODEL_FILES: List<ExpectedFile> = listOf(
        ExpectedFile(
            fileName = ENCODER_ASSET,
            expectedBytes = 4599656L,
            expectedSha256 = "408bbd740838c42d5bf6d1c5b80b3c88b616c7860b92d980328b5b068c76ae48"
        ),
        ExpectedFile(
            fileName = DECODER_ASSET,
            expectedBytes = 759829L,
            expectedSha256 = "63a22dd60f40fff082ac3e09afa507f6787da36df76ded2fbe145fa233e22c21"
        ),
        ExpectedFile(
            fileName = JOINER_ASSET,
            expectedBytes = 86629L,
            expectedSha256 = "190d4067b4cc20b72a42a1916e69d92052000fb7051a427ebb1bc72a69207dc1"
        ),
        ExpectedFile(
            fileName = TOKENS_ASSET,
            expectedBytes = 1928L,
            expectedSha256 = "2d3f32311f9b692b964da3c90e830258d3e78e013cb0c992dbfb15cd5a1a71b0"
        )
    )
}

/**
 * Generates validated phoneme rules for "Ame" and "Hey Ame" using tokens supported by [tokens.txt].
 */
object WakeKeywordCatalog {

    private val AH_MEH_PHONEMES = listOf(
        "AA1 M EH0",
        "AA1 M EH1",
        "AA1 M EH2",
        "AA0 M EH1",
        "AH1 M EH0",
        "AH1 M EH1",
        "AA1 M AH0",
        "AA1 M EY1",
        "EY1 M EH1",
        "AE1 M EH1"
    )

    private val AH_MAY_PHONEMES = listOf(
        "AA1 M EY0",
        "AA1 M EY1",
        "AA0 M EY1"
    )

    private val AY_MEE_PHONEMES = listOf(
        "EY1 M IY0",
        "EY1 M IY1"
    )

    private val HEY_PREFIXES = listOf("HH EY1", "HH EY0")

    // Connected-speech variants for "Hey Ame" when speakers elide hiatus between "Hey" and "Ame".
    private val HEY_AME_CONNECTED = listOf(
        "HH EY1 M EH1",
        "HH EY1 AH0 M EH1",
        "HH EY1 M EY1",
        "HH EY1 EY1 M EH1",
        "HH EY1 AA1 M EY1"
    )

    // Calibrated phonemes for "Amy" (/ˈeɪmi/) and "Hey Amy" using validated tokens.txt symbols.
    private val AMY_PHONEMES = listOf(
        "EY1 M IY0",
        "EY1 M IY1",
        "AA1 M IY0"
    )

    private val HEY_AMY_PHONEMES = listOf(
        "HH EY1 EY1 M IY0",
        "HH EY1 EY1 M IY1",
        "HH EY0 EY1 M IY0",
        "HH EY1 M IY0",
        "HH EY1 M IY1",
        "HH EY0 M IY1"
    )

    // Acoustically qualified /əˈmeɪlə/, /əˈmiːlə/ + elongated "Ameilaa" (/əˈmeɪlɑː/) sequences in zh-en-3m.
    private val AMEILA_PHONEMES = listOf(
        "AH0 M EY1 L AH0",
        "AA0 M EY1 L AH0",
        "EY1 M EY1 L AH0",
        "AH0 M IY1 L AH0",
        "AA0 M IY1 L AH0",
        "EY1 M IY1 L AH0",
        "AH0 M IY1 L AA0",
        "AH0 M EY1 L AA1",
        "AA0 M EY1 L AA1",
        "AH1 M EY1 L AA0",
        "AA1 M EH1 L AH0"
    )

    private val HEY_AMEILA_PHONEMES = listOf(
        "HH EY1 AH0 M EY1 L AH0",
        "HH EY0 AH0 M EY1 L AH0",
        "HH EY1 AA0 M EY1 L AH0",
        "HH EY1 M EY1 L AH0",
        "HH EY0 M EY1 L AH0",
        "HH EY1 AH0 M IY1 L AH0",
        "HH EY1 AA0 M IY1 L AH0",
        "HH EY1 M IY1 L AH0",
        "HH EY1 M IY1 L AA0",
        "HH EY1 AH0 M EH1 L AH0",
        "HH EY1 AA0 M EH1 L AH0",
        "HH EY1 AH0 M EY1 L AA1",
        "HH EY1 AA0 M EY1 L AA1",
        "HH EY1 M EY1 L AA1"
    )

    fun buildKeywordLines(config: WakeEngineConfig): List<String> {
        val basePhonemes = when (config.pronunciation) {
            WakePronunciation.AH_MEH -> AH_MEH_PHONEMES
            WakePronunciation.AH_MAY -> AH_MAY_PHONEMES + AH_MEH_PHONEMES
            WakePronunciation.AY_MEE -> AY_MEE_PHONEMES
            WakePronunciation.CUSTOM -> {
                val trimmed = config.customPhonemes.trim()
                if (trimmed.isNotEmpty()) listOf(trimmed) else AH_MEH_PHONEMES
            }
        }
        val lines = mutableListOf<String>()
        if (config.phraseMode == WakePhraseMode.AME_ONLY || config.phraseMode == WakePhraseMode.BOTH) {
            basePhonemes.forEach { seq ->
                lines += "$seq @Ame"
            }
            if (config.pronunciation != WakePronunciation.CUSTOM) {
                AMEILA_PHONEMES.forEach { seq ->
                    lines += "$seq @Ameila"
                }
                AMY_PHONEMES.forEach { seq ->
                    lines += "$seq @Amy"
                }
            }
        }
        if (config.phraseMode == WakePhraseMode.HEY_AME || config.phraseMode == WakePhraseMode.BOTH) {
            for (prefix in HEY_PREFIXES) {
                for (seq in basePhonemes) {
                    lines += "$prefix $seq @Hey_Ame"
                }
            }
            if (config.pronunciation == WakePronunciation.AH_MEH || config.pronunciation == WakePronunciation.AH_MAY) {
                HEY_AME_CONNECTED.forEach { seq ->
                    lines += "$seq @Hey_Ame"
                }
            }
            if (config.pronunciation != WakePronunciation.CUSTOM) {
                HEY_AMEILA_PHONEMES.forEach { seq ->
                    lines += "$seq @Hey_Ameila"
                }
                HEY_AMY_PHONEMES.forEach { seq ->
                    lines += "$seq @Hey_Amy"
                }
            }
        }
        return lines.distinct()
    }

    fun formatKeywordsString(config: WakeEngineConfig): String =
        buildKeywordLines(config).joinToString(separator = "\n")

    /**
     * Validates that every phoneme token referenced by [keywordLines] exists in [validTokens].
     */
    fun validateKeywordTokens(keywordLines: List<String>, validTokens: Set<String>): List<String> {
        val invalid = mutableListOf<String>()
        for (rawLine in keywordLines) {
            val cleaned = rawLine.trim()
            if (cleaned.isEmpty()) continue
            val beforeTag = cleaned.substringBefore("@").trim()
            val parts = beforeTag.split(Regex("\\s+")).filter { it.isNotBlank() }
            for (token in parts) {
                if (token.startsWith(":") || token.startsWith("#")) continue
                if (token !in validTokens) {
                    invalid += token
                }
            }
        }
        return invalid.distinct()
    }
}

/**
 * Bounded volatile ring buffer holding at most [capacitySamples] float samples in RAM.
 * Overwrites oldest samples when full, never allocates during appends, and zeroes storage on clear.
 */
class BoundedPcmRingBuffer(val capacitySamples: Int = WakeModelSpec.RING_BUFFER_CAPACITY_SAMPLES) {
    init {
        require(capacitySamples > 0) { "capacitySamples must be positive" }
    }

    private val storage = FloatArray(capacitySamples)
    private var writeIndex = 0
    private var count = 0

    @Synchronized
    fun write(samples: FloatArray, length: Int = samples.size) {
        val n = length.coerceAtMost(samples.size).coerceAtLeast(0)
        if (n == 0) return
        val startOffset = (n - capacitySamples).coerceAtLeast(0)
        for (i in startOffset until n) {
            storage[writeIndex] = samples[i]
            writeIndex = (writeIndex + 1) % capacitySamples
            if (count < capacitySamples) {
                count += 1
            }
        }
    }

    @Synchronized
    fun size(): Int = count

    /**
     * Extracts up to [maxSamples] most recent samples chronologically into a volatile copy
     * and immediately clears internal ring storage.
     */
    @Synchronized
    fun snapshotTailAndClear(maxSamples: Int): FloatArray {
        val take = maxSamples.coerceIn(0, count)
        if (take == 0) {
            clear()
            return FloatArray(0)
        }
        val out = FloatArray(take)
        val oldestAvailable = (writeIndex - take + capacitySamples) % capacitySamples
        for (i in 0 until take) {
            out[i] = storage[(oldestAvailable + i) % capacitySamples]
        }
        clear()
        return out
    }

    @Synchronized
    fun clear() {
        storage.fill(0f)
        writeIndex = 0
        count = 0
    }
}

/**
 * Captures 16 kHz mono normalized PCM chunks for wake-word detection.
 */
interface WakeAudioCaptureSource {
    fun start(
        sampleRateHz: Int,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, sampleCount: Int) -> Unit,
        onError: (String) -> Unit
    ): Boolean

    fun parkForImmediateHandoff() {
        stop()
    }

    fun abortParkedHandoff() {}

    fun stop()
}

/**
 * Streaming offline keyword spotting engine abstraction for testability across JVM unit tests
 * and on-device Sherpa-ONNX JNI execution.
 */
interface KeywordSpotterEngine {
    val isInitialized: Boolean
    val initDurationMs: Long

    fun initialize(config: WakeEngineConfig): Result<Unit>
    fun acceptAudioChunk(samples: FloatArray, sampleCount: Int, sampleRateHz: Int): String?
    fun resetStream()
    fun release()
}
