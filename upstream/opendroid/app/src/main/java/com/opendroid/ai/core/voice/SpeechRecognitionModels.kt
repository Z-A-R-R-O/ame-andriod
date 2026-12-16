package com.opendroid.ai.core.voice

import kotlinx.serialization.Serializable

/**
 * User-configurable speech recognition routing policy.
 */
@Serializable
enum class SpeechProviderMode(val label: String, val summary: String) {
    AUTO(
        label = "Auto",
        summary = "Prefers downloaded offline Whisper when installed, otherwise falls back to System."
    ),
    LOCAL(
        label = "Local (Offline)",
        summary = "Processes speech strictly on-device; never sends audio to remote servers."
    ),
    SYSTEM(
        label = "System",
        summary = "Uses Android's built-in SpeechRecognizer service."
    ),
    CLOUD(
        label = "Cloud (Explicit Consent)",
        summary = "Uses configured remote Whisper-compatible API only when authorized."
    )
}

/**
 * User-selectable accuracy vs. responsiveness trade-off for offline speech recognition.
 */
@Serializable
enum class SpeechRecognitionQualityProfile(
    val label: String,
    val summary: String,
    val endpointSilenceSeconds: Float,
    val whisperThreads: Int
) {
    FAST(
        label = "Fast",
        summary = "Snappiest response (~420 ms endpointing, 4 CPU threads).",
        endpointSilenceSeconds = 0.42f,
        whisperThreads = 4
    ),
    BALANCED(
        label = "Balanced",
        summary = "Natural pause tolerance (~550 ms endpointing, 4 CPU threads).",
        endpointSilenceSeconds = 0.55f,
        whisperThreads = 4
    ),
    ACCURATE(
        label = "Accurate",
        summary = "Generous thinking pause (~780 ms endpointing, 6 threads for multilingual speech).",
        endpointSilenceSeconds = 0.78f,
        whisperThreads = 6
    )
}

/**
 * Identifies the concrete speech recognition backend executing a session.
 */
enum class ActiveSpeechBackend(val label: String) {
    NONE("Idle"),
    LOCAL_WHISPER("Local Offline (Whisper INT8)"),
    CLOUD_WHISPER("Cloud Whisper API"),
    ANDROID_SYSTEM("Android System SpeechRecognizer")
}

/**
 * Priority supported languages for Ame speech recognition plus open-ended custom codes.
 */
@Serializable
enum class SpeechLanguage(val code: String, val displayName: String) {
    AUTO("", "Auto-detect"),
    ENGLISH("en", "English"),
    TAMIL("ta", "Tamil (தமிழ்)"),
    HINDI("hi", "Hindi (हिन्दी)"),
    TAGALOG("tl", "Filipino / Tagalog");

    companion object {
        fun fromCodeOrNull(code: String): SpeechLanguage? =
            entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }

        fun displayNameFor(code: String): String {
            val trimmed = code.trim()
            if (trimmed.isEmpty()) return AUTO.displayName
            return fromCodeOrNull(trimmed)?.displayName ?: trimmed.uppercase()
        }
    }
}

/**
 * Voice output provider routing options.
 */
@Serializable
enum class VoiceOutputProvider(val label: String) {
    AUTO("Auto (Ame White Offline)"),
    KOKORO_NEURAL("Ame White (Kokoro Neural)"),
    LOCAL_ANDROID("Device Offline TTS Fallback"),
    ELEVENLABS("ElevenLabs Cloud Voice")
}

/**
 * Pinned metadata for downloadable offline ASR models kept outside the base APK.
 */
@Serializable
enum class SpeechModelId(
    val id: String,
    val displayName: String,
    val description: String,
    val licenseSpdx: String,
    val totalBytes: Long,
    val files: List<SpeechModelFileSpec>
) {
    WHISPER_BASE_INT8(
        id = "whisper-base-int8",
        displayName = "Whisper Base Multilingual (INT8)",
        description = "Recommended offline model (~153 MB). Strong English, Tagalog, Tamil & code-switching accuracy.",
        licenseSpdx = "MIT",
        totalBytes = 160_609_290L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "base-encoder.int8.onnx",
                expectedBytes = 29_120_534L,
                expectedSha256 = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "base-decoder.int8.onnx",
                expectedBytes = 130_672_026L,
                expectedSha256 = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "base-tokens.txt",
                expectedBytes = 816_730L,
                expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt"
            )
        )
    ),
    WHISPER_TINY_INT8(
        id = "whisper-tiny-int8",
        displayName = "Whisper Tiny Multilingual (INT8)",
        description = "Compact offline fallback (~99 MB). Lowest latency and storage footprint.",
        licenseSpdx = "MIT",
        totalBytes = 103_609_903L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "tiny-encoder.int8.onnx",
                expectedBytes = 12_937_772L,
                expectedSha256 = "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-encoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "tiny-decoder.int8.onnx",
                expectedBytes = 89_855_401L,
                expectedSha256 = "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-decoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "tiny-tokens.txt",
                expectedBytes = 816_730L,
                expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-tokens.txt"
            )
        )
    ),
    WHISPER_SMALL_INT8(
        id = "whisper-small-int8",
        displayName = "Whisper Small Multilingual (INT8)",
        description = "High-accuracy optional model (~358 MiB). Improved Tamil, Hindi & accented English; requires owner consent to download.",
        licenseSpdx = "MIT",
        totalBytes = 375_485_327L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "small-encoder.int8.onnx",
                expectedBytes = 112_442_483L,
                expectedSha256 = "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-encoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "small-decoder.int8.onnx",
                expectedBytes = 262_226_114L,
                expectedSha256 = "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-decoder.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "small-tokens.txt",
                expectedBytes = 816_730L,
                expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-tokens.txt"
            )
        )
    );

    val encoderFileName: String get() = files[0].fileName
    val decoderFileName: String get() = files[1].fileName
    val tokensFileName: String get() = files[2].fileName
}

@Serializable
data class SpeechModelFileSpec(
    val fileName: String,
    val expectedBytes: Long,
    val expectedSha256: String,
    val downloadUrl: String
)

/**
 * Bundled lightweight Silero VAD INT8 specification (`208 KiB` in base APK assets).
 */
object BundledVadSpec {
    const val ASSET_PATH = "vad/silero_vad.int8.onnx"
    const val EXPECTED_BYTES = 212_860L
    const val EXPECTED_SHA256 = "c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20"
    const val LICENSE_SPDX = "MIT"
    const val SAMPLE_RATE_HZ = 16000
    const val WINDOW_SIZE_SAMPLES = 512
}

/**
 * Runtime options passed cleanly on each recognition request.
 */
data class SpeechRecognitionOptions(
    val mode: SpeechProviderMode = SpeechProviderMode.AUTO,
    val languageCode: String = "",
    val selectedModelId: SpeechModelId = SpeechModelId.WHISPER_BASE_INT8,
    val qualityProfile: SpeechRecognitionQualityProfile = SpeechRecognitionQualityProfile.BALANCED,
    val customVocabulary: List<String> = listOf("Ame", "Zarro"),
    val allowCloudFallback: Boolean = false,
    val cloudEndpointUrl: String = DEFAULT_CLOUD_ENDPOINT,
    val cloudModel: String = DEFAULT_CLOUD_MODEL,
    val cloudApiKey: String = "",
    val isNetworkConnected: Boolean = true,
    val unloadModelAfterResult: Boolean = false,
    val enableNoiseSuppressor: Boolean = true
) {
    companion object {
        const val DEFAULT_CLOUD_ENDPOINT = "https://api.openai.com/v1/audio/transcriptions"
        const val DEFAULT_CLOUD_MODEL = "whisper-1"
    }
}

/**
 * Structured output produced by a speech recognition backend.
 */
data class SpeechTranscriptResult(
    val text: String,
    val detectedLanguage: String = "",
    val backendUsed: ActiveSpeechBackend,
    val inferenceMs: Long = 0L,
    val audioDurationMs: Long = 0L
)

/**
 * Observable diagnostic telemetry for active backend transparency & latency tracking.
 */
data class SpeechDiagnostics(
    val activeBackend: ActiveSpeechBackend = ActiveSpeechBackend.NONE,
    val lastDetectedLanguage: String = "",
    val lastModelLoadMs: Long = 0L,
    val lastInferenceMs: Long = 0L,
    val lastAudioDurationMs: Long = 0L,
    val lastError: String? = null
)

/**
 * Replaceable speech recognition backend contract integrated under [RoutedSpeechRecognitionEngine].
 */
interface SpeechRecognitionProvider {
    val backend: ActiveSpeechBackend

    fun isAvailable(options: SpeechRecognitionOptions): Boolean

    fun unavailableReason(options: SpeechRecognitionOptions): String

    fun startCapture(
        options: SpeechRecognitionOptions,
        preBufferedPcm: FloatArray?,
        onPartialResult: (String) -> Unit,
        onEndOfSpeech: () -> Unit,
        onResult: (SpeechTranscriptResult) -> Unit,
        onError: (String) -> Unit
    )

    fun stopCapture()

    fun cancel()

    fun releaseResources()
}

/**
 * Abstraction around Sherpa-ONNX Silero VAD for deterministic unit testing and real JNI streaming.
 */
interface VadPort {
    val isInitialized: Boolean
    fun configure(minSilenceDurationSec: Float = 0.55f, speechThreshold: Float = 0.42f) {}
    fun initialize(): Result<Unit>
    fun acceptWaveform(samples: FloatArray)
    fun isSpeechDetected(): Boolean
    fun flush()
    fun hasSegment(): Boolean
    fun popSegmentSamples(): FloatArray?
    fun reset()
    fun release()
}

/**
 * Abstraction around Sherpa-ONNX OfflineRecognizer (Whisper INT8) for testing and lazy JNI loading.
 */
interface OfflineWhisperDecoderPort {
    val isLoaded: Boolean
    val loadedModelId: SpeechModelId?
    val lastLoadDurationMs: Long

    fun ensureLoaded(modelId: SpeechModelId, languageCode: String, numThreads: Int): Result<Unit> =
        ensureLoaded(modelId, languageCode)
    fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit>
    fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult>
    fun unload()
}

/**
 * Applies lightweight deterministic vocabulary normalization for configured personal names and
 * application terms without hallucinating extra content or requiring retraining.
 */
object PersonalVocabularyPostProcessor {

    private val AME_MISRECOGNITIONS = Regex(
        """\b(hey[, ]+aim|hey[, ]+am\s+i|hey[, ]+i['’]?m|hey[, ]+am+e|hey[, ]+ami|ah[\s-]+meh|ah[\s-]+may|am+e|ami)\b""",
        RegexOption.IGNORE_CASE
    )
    private val BLANK_MARKERS = Regex("""^\s*(\[BLANK_AUDIO]|\(silence\)|\[Pause]|\[Music]|\.\.\.)\s*$""", RegexOption.IGNORE_CASE)
    private val LEADING_WAKE_PREFIX = Regex("""^(hey[, ]+ame|ame)[,:\s]+(?=\S)""", RegexOption.IGNORE_CASE)

    fun apply(
        rawText: String,
        customVocabulary: List<String>,
        stripLeadingWakePrefix: Boolean = false
    ): String {
        var text = rawText.trim()
        if (text.isEmpty() || BLANK_MARKERS.matches(text)) return ""

        // Normalize common English ASR mishearings of "Hey Ame" / "Ah-meh" when Ame is in vocabulary.
        if (customVocabulary.any { it.equals("Ame", ignoreCase = true) }) {
            text = AME_MISRECOGNITIONS.replace(text) { match ->
                if (match.value.lowercase().startsWith("hey")) "Hey Ame" else "Ame"
            }
        }

        // Only when triggered from wake-to-query continuity pre-roll, remove accidental leading wake bleed
        // when a substantive command follows, without altering standalone phrases or manual dictation.
        if (stripLeadingWakePrefix) {
            val stripped = LEADING_WAKE_PREFIX.replaceFirst(text, "").trim()
            if (stripped.isNotEmpty()) {
                text = stripped
            }
        }

        // Enforce exact casing for user-provided custom terms / names (case-insensitive whole word).
        for (term in customVocabulary) {
            val cleaned = term.trim()
            if (cleaned.length < 2) continue
            val wordRegex = Regex("""(?<!\p{L})${Regex.escape(cleaned)}(?!\p{L})""", RegexOption.IGNORE_CASE)
            text = wordRegex.replace(text, Regex.escapeReplacement(cleaned))
        }
        return text
    }
}
