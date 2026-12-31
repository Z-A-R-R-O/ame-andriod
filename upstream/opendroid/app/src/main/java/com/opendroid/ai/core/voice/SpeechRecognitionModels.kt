package com.opendroid.ai.core.voice

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Listening lifecycle policy controlling when microphone capture ends.
 * - [FLOW]: User-controlled continuous listening (pause 1-10s+; only Done/Cancel stops).
 * - [NATURAL]: Adaptive conversational end-of-turn detection respecting natural pauses.
 * - [PRECISION]: Push-to-talk hold-to-record (release finalizes; cancel discards).
 */
@Serializable
enum class ListeningPolicy(val label: String) {
    FLOW("Flow (Continuous)"),
    NATURAL("Natural (Adaptive)"),
    PRECISION("Precision (Hold)")
}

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
        summary = "Snappiest response (~300 ms endpointing, 4 CPU threads).",
        endpointSilenceSeconds = 0.30f,
        whisperThreads = 4
    ),
    BALANCED(
        label = "Balanced",
        summary = "Natural pause tolerance (~420 ms endpointing, 4 CPU threads).",
        endpointSilenceSeconds = 0.42f,
        whisperThreads = 4
    ),
    ACCURATE(
        label = "Accurate",
        summary = "Generous thinking pause (~650 ms endpointing, 6 threads for multilingual speech).",
        endpointSilenceSeconds = 0.65f,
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
    TANGLISH("ta-en", "Tanglish (Tamil + English)"),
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
 * Production Project AETHER II supports OmniVoice Adaptive (Vulkan GPU) with seamless fallback
 * to Ame White (LiteRT GPU FP16 / Sherpa CPU), Android device multilingual TTS, and optional cloud.
 */
@Serializable(with = VoiceOutputProviderSerializer::class)
enum class VoiceOutputProvider(val label: String) {
    AUTO("Automatic (Adaptive Voice)"),
    OMNIVOICE_ADAPTIVE("OmniVoice Adaptive (Expressive)"),
    KOKORO_NEURAL("AME White (Kokoro GPU)"),
    LOCAL_ANDROID("Device Offline TTS Fallback"),
    ELEVENLABS("ElevenLabs Cloud Voice")
}

/**
 * Safe settings migration serializer: maps removed experimental providers (`KITTEN_FAST`,
 * `SUPERTONIC_NEURAL`, `POCKET_NEURAL`, `CHATTERBOX_TURBO`) cleanly back to `AUTO`.
 */
object VoiceOutputProviderSerializer : KSerializer<VoiceOutputProvider> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("VoiceOutputProvider", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: VoiceOutputProvider) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): VoiceOutputProvider {
        val raw = runCatching { decoder.decodeString() }.getOrDefault("AUTO")
        return when (raw) {
            "AUTO" -> VoiceOutputProvider.AUTO
            "OMNIVOICE_ADAPTIVE" -> VoiceOutputProvider.OMNIVOICE_ADAPTIVE
            "KOKORO_NEURAL" -> VoiceOutputProvider.KOKORO_NEURAL
            "LOCAL_ANDROID" -> VoiceOutputProvider.LOCAL_ANDROID
            "ELEVENLABS" -> VoiceOutputProvider.ELEVENLABS
            else -> VoiceOutputProvider.AUTO
        }
    }
}

/**
 * Execution backend selection for Ame White (Kokoro-82M) synthesis.
 * AUTO prefers LiteRT-LM OpenCL GPU on Android 9+ when staged, with automatic fallback
 * to LiteRT CPU or Sherpa-ONNX Kokoro CPU (preserving full rollback safety).
 */
@Serializable
enum class KokoroBackendMode(val label: String, val subtitle: String) {
    AUTO("Auto (GPU First)", "Uses LiteRT GPU FP16 when installed, with automatic CPU fallback"),
    LITERT_GPU("LiteRT GPU FP16", "OpenCL hardware-accelerated Kokoro-82M with persistent kernel cache"),
    LITERT_CPU("LiteRT CPU", "LiteRT Kokoro-82M XNNPACK CPU fallback"),
    SHERPA_CPU("Sherpa CPU (Rollback)", "Original Sherpa-ONNX Kokoro-82M INT8 CPU backend")
}

@Serializable
enum class SpeechModelArchitecture {
    WHISPER,
    WHISPER_GGML,
    OMNILINGUAL_CTC,
    STREAMING_ZIPFORMER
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
    val files: List<SpeechModelFileSpec>,
    val architecture: SpeechModelArchitecture = SpeechModelArchitecture.WHISPER,
    val isStreamingCompanion: Boolean = false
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
    ),
    OMNILINGUAL_300M_INT8(
        id = "omnilingual-300m-int8",
        displayName = "Omnilingual 300M CTC (INT8)",
        description = "Fast multilingual CTC (~348 MiB). ~2-5x faster than Whisper Small on S24; native Devanagari Hindi, Tamil & Tagalog.",
        licenseSpdx = "Apache-2.0",
        totalBytes = 365_438_543L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "model.int8.onnx",
                expectedBytes = 365_352_120L,
                expectedSha256 = "e7c4e54ee4c4c47829cc6667d5d00ed8ea7bef1dcfeef0fce766f77752a2726c",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12/resolve/main/model.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "tokens.txt",
                expectedBytes = 86_423L,
                expectedSha256 = "a7a044c52cb29cbe8b0dc1953e92cefd4ca16b0ed968177b6beab21f9a7d0b31",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12/resolve/main/tokens.txt"
            )
        ),
        architecture = SpeechModelArchitecture.OMNILINGUAL_CTC
    ),
    ZIPFORMER_STREAMING_EN(
        id = "zipformer-en-streaming",
        displayName = "Streaming Zipformer English (INT8)",
        description = "Real-time word-by-word English streaming companion (~70 MiB). Live partial transcripts (~116 ms first word on S24).",
        licenseSpdx = "Apache-2.0",
        totalBytes = 73_440_167L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx",
                expectedBytes = 71_083_163L,
                expectedSha256 = "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/main/encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "decoder-epoch-99-avg-1-chunk-16-left-128.onnx",
                expectedBytes = 2_092_621L,
                expectedSha256 = "7bf787f90b194b307e5a4ad6a34fadb4e748304c35f78a8d66358a05b13ee6ef",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/main/decoder-epoch-99-avg-1-chunk-16-left-128.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx",
                expectedBytes = 259_335L,
                expectedSha256 = "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/main/joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx"
            ),
            SpeechModelFileSpec(
                fileName = "tokens.txt",
                expectedBytes = 5_048L,
                expectedSha256 = "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb",
                downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/main/tokens.txt"
            )
        ),
        architecture = SpeechModelArchitecture.STREAMING_ZIPFORMER,
        isStreamingCompanion = true
    ),
    WHISPER_LARGE_V3_TURBO_Q5(
        id = "whisper-large-v3-turbo-q5",
        displayName = "Whisper Large-v3 Turbo (Q5)",
        description = "Next-gen multilingual GGML Q5_0 model (~547 MiB via whisper.cpp). Highest accuracy for English, Tamil, Hindi, Tagalog & Tanglish.",
        licenseSpdx = "MIT",
        totalBytes = 574_041_195L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "ggml-large-v3-turbo-q5_0.bin",
                expectedBytes = 574_041_195L,
                expectedSha256 = "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin"
            )
        ),
        architecture = SpeechModelArchitecture.WHISPER_GGML
    ),
    WHISPER_SMALL_Q5_1(
        id = "whisper-small-q5",
        displayName = "Whisper Small Multilingual (Q5)",
        description = "Compact multilingual GGML Q5_1 comparator (~181 MiB via whisper.cpp).",
        licenseSpdx = "MIT",
        totalBytes = 190_085_487L,
        files = listOf(
            SpeechModelFileSpec(
                fileName = "ggml-small-q5_1.bin",
                expectedBytes = 190_085_487L,
                expectedSha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
            )
        ),
        architecture = SpeechModelArchitecture.WHISPER_GGML
    );

    val encoderFileName: String get() = files.first().fileName
    val decoderFileName: String get() = files.getOrNull(1)?.fileName.orEmpty()
    val joinerFileName: String get() = files.getOrNull(2)?.fileName.orEmpty()
    val tokensFileName: String get() = files.last().fileName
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
 * Bundled lightweight GTCRN neural speech denoiser specification (~523 KiB in base APK assets).
 */
object BundledDenoiserSpec {
    const val ASSET_PATH = "enhancement/gtcrn_simple.onnx"
    const val EXPECTED_BYTES = 535_638L
    const val EXPECTED_SHA256 = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534"
    const val LICENSE_SPDX = "Apache-2.0 / MIT"
    const val SAMPLE_RATE_HZ = 16000
    const val FRAME_SHIFT_SAMPLES = 256
}

@Serializable
enum class VoiceInputSourceMode(val label: String, val summary: String) {
    AUTO(
        label = "Smart Auto",
        summary = "Uses VOICE_RECOGNITION without stacking OS NoiseSuppressor when GTCRN is active."
    ),
    VOICE_RECOGNITION_RAW(
        label = "Clean Voice Mic",
        summary = "Hardware voice-tuned mic without Android NoiseSuppressor effect."
    ),
    MIC_UNPROCESSED(
        label = "Direct Raw Mic",
        summary = "Standard raw MIC source when hardware DSP attenuates quiet or far-field speech."
    )
}

/**
 * Genuine ASR confidence tier backed strictly by measurable cross-pass or acoustic signals.
 * Uses [UNKNOWN] when the underlying engine does not report calibrated token confidence.
 */
enum class AsrConfidenceLevel {
    HIGH,
    MEDIUM,
    LOW,
    UNKNOWN
}

data class AsrConfidenceSignal(
    val level: AsrConfidenceLevel = AsrConfidenceLevel.UNKNOWN,
    val source: String = "unavailable",
    val details: String = ""
)

data class SpeechInputDiagnosticSnapshot(
    val audioSourceLabel: String = "",
    val platformNoiseSuppressorAttached: Boolean = false,
    val neuralDenoiserActive: Boolean = false,
    val rmsDb: Float = Float.NEGATIVE_INFINITY,
    val peakAmplitude: Float = 0f,
    val noiseFloorDb: Float = Float.NEGATIVE_INFINITY,
    val estimatedSnrDb: Float = 0f,
    val clippedFrames: Long = 0L,
    val vadSegmentCount: Int = 0,
    val usedSecondaryPass: Boolean = false,
    val modelIdUsed: String = "",
    val endpointReason: String = "",
    val backendDetail: String = ""
)

/**
 * Runtime options passed cleanly on each recognition request.
 */
data class SpeechRecognitionOptions(
    val mode: SpeechProviderMode = SpeechProviderMode.AUTO,
    val languageCode: String = "",
    val selectedModelId: SpeechModelId = SpeechModelId.WHISPER_BASE_INT8,
    val qualityProfile: SpeechRecognitionQualityProfile = SpeechRecognitionQualityProfile.BALANCED,
    val customVocabulary: List<String> = listOf("Ameila", "AME", "Ame", "Zarro"),
    val personalDictionary: List<PersonalDictionaryEntry> = PersonalDictionaryDefaults.defaultEntries(),
    val learnedCorrections: List<LearnedSpeechCorrection> = emptyList(),
    val voiceInputSourceMode: VoiceInputSourceMode = VoiceInputSourceMode.AUTO,
    val allowCloudFallback: Boolean = false,
    val cloudEndpointUrl: String = DEFAULT_CLOUD_ENDPOINT,
    val cloudModel: String = DEFAULT_CLOUD_MODEL,
    val cloudApiKey: String = "",
    val isNetworkConnected: Boolean = true,
    val unloadModelAfterResult: Boolean = false,
    val enableNoiseSuppressor: Boolean = true,
    val enableNeuralNoiseSuppression: Boolean = true,
    val enableIntelligentSpeechRouting: Boolean = true,
    val listeningPolicy: ListeningPolicy = ListeningPolicy.NATURAL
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
    val audioDurationMs: Long = 0L,
    val originalRawText: String = text,
    val alternativeText: String? = null,
    val confidenceSignal: AsrConfidenceSignal? = null,
    val usedSecondaryPass: Boolean = false,
    val inputDiagnostics: SpeechInputDiagnosticSnapshot? = null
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
    val lastError: String? = null,
    val lastInputDiagnostics: SpeechInputDiagnosticSnapshot? = null,
    val lastConfidenceSignal: AsrConfidenceSignal? = null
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
    val internalSilenceMs: Int get() = 0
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

interface SpeechDenoiserPort {
    fun prepare(): Result<Unit>
    fun processFrame(pcm16k: FloatArray): FloatArray
    fun flush(): FloatArray
    fun reset()
    fun release()
}

interface StreamingPartialAsrPort {
    val isModelInstalled: Boolean
    val isLoaded: Boolean
    fun ensureLoaded(numThreads: Int = 2): Result<Unit>
    fun startStream(): Boolean
    fun acceptAudio(pcm16k: FloatArray): String?
    fun finishStream(): String
    fun resetStream()
    fun unload()
}

/**
 * Abstraction around Sherpa-ONNX OfflineRecognizer (Whisper INT8 / Omnilingual CTC INT8) for testing and lazy JNI loading.
 */
interface OfflineWhisperDecoderPort {
    val isLoaded: Boolean
    val loadedModelId: SpeechModelId?
    val lastLoadDurationMs: Long
    val activeBackendDetail: String get() = ""

    fun ensureLoaded(modelId: SpeechModelId, languageCode: String, numThreads: Int): Result<Unit> =
        ensureLoaded(modelId, languageCode)
    fun ensureLoaded(modelId: SpeechModelId, languageCode: String): Result<Unit>
    fun decode(pcm16k: FloatArray, languageCode: String): Result<SpeechTranscriptResult>
    fun decode(pcm16k: FloatArray, languageCode: String, initialPrompt: String?): Result<SpeechTranscriptResult> =
        decode(pcm16k, languageCode)
    fun abortDecode() {}
    fun unload()
}

/**
 * Applies lightweight deterministic vocabulary normalization for configured personal names and
 * application terms without hallucinating extra content or requiring retraining.
 */
object PersonalVocabularyPostProcessor {

    private val BLANK_MARKERS = Regex("""^\s*(\[BLANK_AUDIO]|\(silence\)|\[Pause]|\[Music]|\.\.\.)\s*$""", RegexOption.IGNORE_CASE)

    fun apply(
        rawText: String,
        customVocabulary: List<String>,
        stripLeadingWakePrefix: Boolean = false,
        personalDictionary: List<PersonalDictionaryEntry> = PersonalDictionaryDefaults.defaultEntries(),
        learnedCorrections: List<LearnedSpeechCorrection> = emptyList(),
        isVoiceWakeTriggered: Boolean = false
    ): String {
        val text = rawText.trim()
        if (text.isEmpty() || BLANK_MARKERS.matches(text)) return ""

        // Preserve behavior when "Ame" / "Ameila" was explicitly omitted in test/caller customVocabulary,
        // while still applying Assistant-Context-Only disambiguation ("Call Amy" / "Call Amelia" stays intact).
        val includeAssistantNames = customVocabulary.any {
            it.equals("Ame", ignoreCase = true) || it.equals("Ameila", ignoreCase = true)
        }
        val effectiveDictionary = if (includeAssistantNames) {
            personalDictionary
        } else {
            personalDictionary.filterNot {
                it.canonicalTerm.equals("Ame", ignoreCase = true) ||
                    it.canonicalTerm.equals("Ameila", ignoreCase = true)
            }
        }

        val understood = SpeechUnderstandingEngine().understand(
            SpeechUnderstandingInput(
                rawTranscript = text,
                personalDictionary = effectiveDictionary,
                learnedCorrections = learnedCorrections,
                legacyCustomVocabulary = customVocabulary,
                isVoiceWakeTriggered = isVoiceWakeTriggered,
                stripLeadingWakePrefix = stripLeadingWakePrefix
            )
        )
        return understood.normalizedTranscript
    }

    /** Normalizes uppercase streaming Zipformer transcripts into clean sentence case before vocabulary casing. */
    fun formatStreamingTranscript(
        rawText: String,
        customVocabulary: List<String>,
        stripLeadingWakePrefix: Boolean = false,
        personalDictionary: List<PersonalDictionaryEntry> = PersonalDictionaryDefaults.defaultEntries(),
        learnedCorrections: List<LearnedSpeechCorrection> = emptyList(),
        isVoiceWakeTriggered: Boolean = false
    ): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        val letters = trimmed.filter { it.isLetter() }
        val isAllCaps = letters.isNotEmpty() && letters.all { it.isUpperCase() }
        val normalized = if (isAllCaps) {
            val lower = trimmed.lowercase()
            lower.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        } else {
            trimmed
        }
        return apply(
            rawText = normalized,
            customVocabulary = customVocabulary,
            stripLeadingWakePrefix = stripLeadingWakePrefix,
            personalDictionary = personalDictionary,
            learnedCorrections = learnedCorrections,
            isVoiceWakeTriggered = isVoiceWakeTriggered
        )
    }
}
