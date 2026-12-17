package com.opendroid.ai.core.voice

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

enum class TtsModelArchitecture {
    KOKORO_82M,
    OMNIVOICE_GGUF
}

/**
 * Definitive signature voice profile for Project ALIVE: Ame White (`af_heart`, GPU Kokoro-82M).
 */
enum class KokoroVoiceProfile(
    val id: String,
    val speakerKey: String,
    val speakerId: Int,
    val displayName: String,
    val subtitle: String,
    val architecture: TtsModelArchitecture = TtsModelArchitecture.KOKORO_82M
) {
    AME_WHITE(
        id = "ame_white",
        speakerKey = "af_heart",
        speakerId = 3,
        displayName = "AME White",
        subtitle = "af_heart · Warm, soft & charming definitive Ameila voice"
    );

    companion object {
        val DEFAULT: KokoroVoiceProfile = AME_WHITE

        fun fromId(id: String?): KokoroVoiceProfile =
            entries.firstOrNull { it.id == id?.trim() } ?: DEFAULT
    }
}

sealed interface VoiceModelAvailability {
    data object NotInstalled : VoiceModelAvailability
    data class Installed(val modelDir: File, val totalBytes: Long) : VoiceModelAvailability
    data class Corrupted(val reason: String) : VoiceModelAvailability
}

data class VoiceDownloadProgress(
    val stageLabel: String,
    val bytesProcessed: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (bytesProcessed.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Checksum-pinned metadata for Kokoro-82M INT8 (`kokoro-int8-multi-lang-v1_0`).
 */
object KokoroModelSpec {
    const val MODEL_ID = "kokoro-int8-multi-lang-v1_0"
    const val DISPLAY_NAME = "Kokoro-82M Multilingual (INT8)"
    const val LICENSE = "Apache License 2.0"
    const val DEFAULT_SPEED = 0.96f
    const val ARCHIVE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
    const val ARCHIVE_BYTES = 132_353_410L
    const val ARCHIVE_SHA256 =
        "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653"
    const val APPROX_EXTRACTED_MB = 210L

    val CORE_FILES: Map<String, Pair<Long, String>> = mapOf(
        "model.int8.onnx" to (114_202_993L to "75635ea3b85a32d00094dcdd61a258aba87c160f7c264c304a7b3ae9d734195e"),
        "voices.bin" to (28_200_960L to "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29"),
        "tokens.txt" to (687L to "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425"),
        "lexicon-us-en.txt" to (5_956_885L to "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"),
        "lexicon-gb-en.txt" to (6_366_635L to "c4cbb37316f62210dff52718a7afcaae24f50c032cc75ab47ae67b831d1049e7")
    )
}

/**
 * Manages downloadable, SHA-256 verified offline voice weights (Kokoro-82M, Supertonic 3, & KittenTTS v0.8) under `files/voice_models/`.
 */
open class VoiceModelManager(
    private val modelsRootDir: File,
    private val okHttpClient: OkHttpClient = OkHttpClient(),
    private val freeSpaceBytesProvider: (File) -> Long = { dir ->
        dir.mkdirs()
        runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
    },
    private val onBeforeDeleteModel: (() -> Unit)? = null,
    private val appContext: Context? = null
) {

    constructor(
        context: Context,
        okHttpClient: OkHttpClient = OkHttpClient(),
        onBeforeDeleteModel: (() -> Unit)? = null
    ) : this(
        modelsRootDir = File(context.filesDir, "voice_models"),
        okHttpClient = okHttpClient,
        onBeforeDeleteModel = onBeforeDeleteModel,
        appContext = context.applicationContext
    )

    private val downloadLock = Any()
    @Volatile private var activeCall: Call? = null
    @Volatile private var downloadCancelled = false

    private val _availability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val availability: StateFlow<VoiceModelAvailability> = _availability.asStateFlow()

    private val _downloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val downloadProgress: StateFlow<VoiceDownloadProgress?> = _downloadProgress.asStateFlow()

    private val _liteRtGpuAvailability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val liteRtGpuAvailability: StateFlow<VoiceModelAvailability> = _liteRtGpuAvailability.asStateFlow()

    private val _liteRtDownloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val liteRtDownloadProgress: StateFlow<VoiceDownloadProgress?> = _liteRtDownloadProgress.asStateFlow()

    private val _omniVoiceAvailability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val omniVoiceAvailability: StateFlow<VoiceModelAvailability> = _omniVoiceAvailability.asStateFlow()

    private val _omniVoiceDownloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val omniVoiceDownloadProgress: StateFlow<VoiceDownloadProgress?> = _omniVoiceDownloadProgress.asStateFlow()

    fun modelDirectory(): File = File(modelsRootDir, KokoroModelSpec.MODEL_ID)

    fun liteRtDirectory(): File = File(modelsRootDir, LiteRtKokoroModelSpec.MODEL_ID)

    fun omniVoiceDirectory(): File = File(modelsRootDir, OmniVoiceModelSpec.MODEL_ID)

    fun voiceIdentitiesDirectory(): File = File(modelsRootDir, "identities")

    fun vkPipelineCacheFile(): File = File(modelsRootDir, "vk_cache/omnivoice_vk_pipeline.cache")

    fun refreshAvailability(): VoiceModelAvailability {
        val kokoroStatus = validateInstalled()
        _availability.value = kokoroStatus
        _liteRtGpuAvailability.value = validateLiteRtGpuInstalled()
        _omniVoiceAvailability.value = validateOmniVoiceInstalled()
        return kokoroStatus
    }

    /**
     * Safely removes obsolete experimental TTS directories left from earlier pre-ALIVE builds
     * (`chatterbox-turbo`, `pocket-tts-int8`, `supertonic-3-int8`, `kitten-nano-en-v0_8-int8`)
     * without touching Kokoro White (`kokoro-litert-lm`, `kokoro-int8-multi-lang-v1_0`), custom
     * lexicons, or any speech recognition / wake-word models.
     */
    fun cleanupObsoleteExperimentalModels(): Long {
        var reclaimed = 0L
        val obsoleteDirs = listOf(
            "chatterbox-turbo",
            "pocket-tts-int8",
            "supertonic-3-int8",
            "kitten-nano-en-v0_8-int8"
        )
        for (name in obsoleteDirs) {
            val dir = File(modelsRootDir, name)
            if (dir.exists()) {
                val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (deleteDirectory(dir)) {
                    reclaimed += bytes
                }
            }
        }
        return reclaimed
    }

    open fun validateInstalled(): VoiceModelAvailability =
        validateDirectoryFiles(
            dir = modelDirectory(),
            coreFiles = KokoroModelSpec.CORE_FILES,
            requireEspeakDir = true
        )

    /**
     * Stages `assets/tts/lexicon-ame-custom.txt` (if bundled in APK) and returns comma-joined
     * Sherpa lexicon paths (custom Ame/Zarro IPA first, then US/GB English lexicons).
     */
    fun resolveLexiconPaths(primaryDir: File): String {
        val customLex = ensureCustomLexiconFile()
        val usLex = listOf(primaryDir, modelDirectory())
            .map { File(it, "lexicon-us-en.txt") }
            .firstOrNull { it.exists() }
        val gbLex = listOf(primaryDir, modelDirectory())
            .map { File(it, "lexicon-gb-en.txt") }
            .firstOrNull { it.exists() }
        return listOfNotNull(customLex, usLex, gbLex)
            .filter { it.exists() }
            .distinctBy { it.absolutePath }
            .joinToString(",") { it.absolutePath }
    }

    fun ensureCustomLexiconFile(): File? {
        val ctx = appContext ?: return null
        val target = File(modelsRootDir, "lexicon-ame-custom.txt")
        modelsRootDir.mkdirs()
        return runCatching {
            val assetBytes = ctx.assets.open("tts/lexicon-ame-custom.txt").use { it.readBytes() }
            if (!target.exists() ||
                target.length().toInt() != assetBytes.size ||
                !target.readBytes().contentEquals(assetBytes)
            ) {
                target.writeBytes(assetBytes)
            }
            target
        }.getOrNull()
    }

    private fun validateDirectoryFiles(
        dir: File,
        coreFiles: Map<String, Pair<Long, String>>,
        requireEspeakDir: Boolean
    ): VoiceModelAvailability {
        if (!dir.exists() || !dir.isDirectory) {
            return VoiceModelAvailability.NotInstalled
        }
        if (requireEspeakDir) {
            val espeakDir = File(dir, "espeak-ng-data")
            if (!espeakDir.exists() || !espeakDir.isDirectory) {
                return VoiceModelAvailability.Corrupted("Missing espeak-ng-data directory")
            }
        }

        var totalBytes = 0L
        for ((name, spec) in coreFiles) {
            val file = File(dir, name)
            if (!file.exists() || !file.isFile) {
                return VoiceModelAvailability.Corrupted("Missing $name")
            }
            if (file.length() != spec.first) {
                return VoiceModelAvailability.Corrupted("Size mismatch on $name")
            }
            val sha = computeSha256(file)
            if (!sha.equals(spec.second, ignoreCase = true)) {
                return VoiceModelAvailability.Corrupted("Checksum mismatch on $name")
            }
            totalBytes += file.length()
        }
        return VoiceModelAvailability.Installed(dir, totalBytes)
    }

    fun downloadKokoroModel(consentConfirmed: Boolean): Result<VoiceModelAvailability.Installed> {
        if (!consentConfirmed) {
            return Result.failure(IllegalStateException("Explicit owner consent is required before downloading AME White voice weights."))
        }
        return downloadAndInstallArchive(
            modelId = KokoroModelSpec.MODEL_ID,
            displayLabel = "AME White voice",
            archiveUrl = KokoroModelSpec.ARCHIVE_URL,
            archiveBytes = KokoroModelSpec.ARCHIVE_BYTES,
            archiveSha256 = KokoroModelSpec.ARCHIVE_SHA256,
            targetDir = modelDirectory(),
            progressSink = _downloadProgress,
            validateAfter = ::validateInstalled
        )
    }

    private fun downloadAndInstallArchive(
        modelId: String,
        displayLabel: String,
        archiveUrl: String,
        archiveBytes: Long,
        archiveSha256: String,
        targetDir: File,
        progressSink: MutableStateFlow<VoiceDownloadProgress?>,
        validateAfter: () -> VoiceModelAvailability
    ): Result<VoiceModelAvailability.Installed> {
        synchronized(downloadLock) {
            downloadCancelled = false
            modelsRootDir.mkdirs()
            val minRequiredBytes = (archiveBytes * 3L)
            val freeBytes = freeSpaceBytesProvider(modelsRootDir)
            if (freeBytes < minRequiredBytes) {
                return Result.failure(
                    IllegalStateException("Not enough free storage (need ~${minRequiredBytes / (1024 * 1024)} MB free).")
                )
            }

            val tmpArchive = File(modelsRootDir, "$modelId.tar.bz2.tmp")
            val stageDir = File(modelsRootDir, "$modelId.staging")
            tmpArchive.delete()
            stageDir.deleteRecursively()

            return try {
                val request = Request.Builder().url(archiveUrl).get().build()
                val call = okHttpClient.newCall(request)
                activeCall = call
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        return Result.failure(IllegalStateException("Download failed with HTTP ${response.code}"))
                    }
                    val total = response.body.contentLength().takeIf { it > 0L } ?: archiveBytes
                    var downloaded = 0L
                    response.body.byteStream().use { input ->
                        FileOutputStream(tmpArchive).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (downloadCancelled) {
                                    return Result.failure(IllegalStateException("Download cancelled"))
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                progressSink.value = VoiceDownloadProgress(
                                    stageLabel = "Downloading $displayLabel…",
                                    bytesProcessed = downloaded,
                                    totalBytes = total
                                )
                            }
                        }
                    }
                }

                progressSink.value = VoiceDownloadProgress(
                    stageLabel = "Verifying SHA-256 checksum…",
                    bytesProcessed = archiveBytes,
                    totalBytes = archiveBytes
                )
                val archiveSha = computeSha256(tmpArchive)
                if (!archiveSha.equals(archiveSha256, ignoreCase = true)) {
                    tmpArchive.delete()
                    return Result.failure(IllegalStateException("Archive SHA-256 verification failed ($archiveSha)"))
                }

                progressSink.value = VoiceDownloadProgress(
                    stageLabel = "Extracting $displayLabel assets…",
                    bytesProcessed = archiveBytes,
                    totalBytes = archiveBytes
                )
                extractTarBz2Safely(tmpArchive, stageDir)
                tmpArchive.delete()

                val resolvedExtractedRoot = resolveExtractedModelRoot(stageDir, modelId)
                    ?: return Result.failure(IllegalStateException("Extracted archive missing $modelId directory"))

                onBeforeDeleteModel?.invoke()
                if (targetDir.exists()) targetDir.deleteRecursively()
                if (!resolvedExtractedRoot.renameTo(targetDir)) {
                    resolvedExtractedRoot.copyRecursively(targetDir, overwrite = true)
                }
                stageDir.deleteRecursively()

                val validated = validateAfter()
                refreshAvailability()
                if (validated is VoiceModelAvailability.Installed) {
                    Result.success(validated)
                } else {
                    targetDir.deleteRecursively()
                    refreshAvailability()
                    Result.failure(IllegalStateException("Extracted voice weights failed verification: $validated"))
                }
            } catch (t: Throwable) {
                tmpArchive.delete()
                stageDir.deleteRecursively()
                refreshAvailability()
                Result.failure(t)
            } finally {
                activeCall = null
                progressSink.value = null
            }
        }
    }

    private fun downloadVerifiedSingleFile(
        url: String,
        destFile: File,
        expectedBytes: Long,
        expectedSha256: String,
        progressLabel: String,
        progressSink: MutableStateFlow<VoiceDownloadProgress?>
    ): Result<File> {
        synchronized(downloadLock) {
            val tmpFile = File(destFile.parentFile ?: modelsRootDir, "${destFile.name}.tmp")
            tmpFile.delete()
            return try {
                val request = Request.Builder().url(url).get().build()
                val call = okHttpClient.newCall(request)
                activeCall = call
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        return Result.failure(IllegalStateException("${destFile.name} download failed with HTTP ${response.code}"))
                    }
                    var downloaded = 0L
                    response.body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (downloadCancelled) {
                                    return Result.failure(IllegalStateException("Download cancelled"))
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                progressSink.value = VoiceDownloadProgress(
                                    stageLabel = progressLabel,
                                    bytesProcessed = downloaded,
                                    totalBytes = expectedBytes
                                )
                            }
                        }
                    }
                }
                if (tmpFile.length() != expectedBytes) {
                    tmpFile.delete()
                    return Result.failure(IllegalStateException("${destFile.name} size mismatch (${tmpFile.length()} vs $expectedBytes)"))
                }
                val sha = computeSha256(tmpFile)
                if (!sha.equals(expectedSha256, ignoreCase = true)) {
                    tmpFile.delete()
                    return Result.failure(IllegalStateException("${destFile.name} SHA-256 checksum mismatch"))
                }
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                Result.success(destFile)
            } catch (t: Throwable) {
                tmpFile.delete()
                Result.failure(t)
            } finally {
                activeCall = null
                progressSink.value = null
            }
        }
    }

    fun cancelActiveDownload() {
        downloadCancelled = true
        activeCall?.cancel()
    }

    fun deleteModel(): Boolean = deleteDirectory(modelDirectory())

    fun deleteLiteRtModel(): Boolean = deleteDirectory(liteRtDirectory())

    fun deleteOmniVoiceModels(): Boolean = deleteDirectory(omniVoiceDirectory())

    open fun resolveOmniVoiceModelFile(preferLowMemoryQuant: Boolean = false): File? {
        val dir = omniVoiceDirectory()
        val ordered = if (preferLowMemoryQuant) {
            listOf(
                File(dir, OmniVoiceModelSpec.QUANT_Q4_FILE) to (OmniVoiceModelSpec.QUANT_Q4_BYTES to OmniVoiceModelSpec.QUANT_Q4_SHA256),
                File(dir, OmniVoiceModelSpec.QUANT_Q8_FILE) to (OmniVoiceModelSpec.QUANT_Q8_BYTES to OmniVoiceModelSpec.QUANT_Q8_SHA256)
            )
        } else {
            listOf(
                File(dir, OmniVoiceModelSpec.QUANT_Q8_FILE) to (OmniVoiceModelSpec.QUANT_Q8_BYTES to OmniVoiceModelSpec.QUANT_Q8_SHA256),
                File(dir, OmniVoiceModelSpec.QUANT_Q4_FILE) to (OmniVoiceModelSpec.QUANT_Q4_BYTES to OmniVoiceModelSpec.QUANT_Q4_SHA256)
            )
        }
        return ordered.firstOrNull { (file, spec) ->
            validateSingleFileModel(file, spec.first, spec.second) is VoiceModelAvailability.Installed
        }?.first
    }

    open fun resolveOmniVoiceTokenizerFile(): File? {
        val tok = File(omniVoiceDirectory(), OmniVoiceModelSpec.TOKENIZER_FILE)
        return tok.takeIf {
            validateSingleFileModel(
                file = it,
                expectedBytes = OmniVoiceModelSpec.TOKENIZER_BYTES,
                expectedSha256 = OmniVoiceModelSpec.TOKENIZER_SHA256
            ) is VoiceModelAvailability.Installed
        }
    }

    open fun validateOmniVoiceInstalled(preferLowMemoryQuant: Boolean = false): VoiceModelAvailability {
        val dir = omniVoiceDirectory()
        val tokFile = File(dir, OmniVoiceModelSpec.TOKENIZER_FILE)
        val tokCheck = validateSingleFileModel(
            file = tokFile,
            expectedBytes = OmniVoiceModelSpec.TOKENIZER_BYTES,
            expectedSha256 = OmniVoiceModelSpec.TOKENIZER_SHA256
        )
        val q8File = File(dir, OmniVoiceModelSpec.QUANT_Q8_FILE)
        val q4File = File(dir, OmniVoiceModelSpec.QUANT_Q4_FILE)

        val preferred = if (preferLowMemoryQuant) {
            listOf(
                q4File to (OmniVoiceModelSpec.QUANT_Q4_BYTES to OmniVoiceModelSpec.QUANT_Q4_SHA256),
                q8File to (OmniVoiceModelSpec.QUANT_Q8_BYTES to OmniVoiceModelSpec.QUANT_Q8_SHA256)
            )
        } else {
            listOf(
                q8File to (OmniVoiceModelSpec.QUANT_Q8_BYTES to OmniVoiceModelSpec.QUANT_Q8_SHA256),
                q4File to (OmniVoiceModelSpec.QUANT_Q4_BYTES to OmniVoiceModelSpec.QUANT_Q4_SHA256)
            )
        }

        val presentModel = preferred.firstOrNull { (file, _) -> file.exists() }
            ?: preferred.first()
        val modelCheck = validateSingleFileModel(
            file = presentModel.first,
            expectedBytes = presentModel.second.first,
            expectedSha256 = presentModel.second.second
        )

        if (tokCheck is VoiceModelAvailability.NotInstalled && modelCheck is VoiceModelAvailability.NotInstalled) {
            return VoiceModelAvailability.NotInstalled
        }
        if (tokCheck is VoiceModelAvailability.Corrupted) return tokCheck
        if (modelCheck is VoiceModelAvailability.Corrupted) return modelCheck
        if (tokCheck !is VoiceModelAvailability.Installed || modelCheck !is VoiceModelAvailability.Installed) {
            return VoiceModelAvailability.NotInstalled
        }
        return VoiceModelAvailability.Installed(
            modelDir = dir,
            totalBytes = tokCheck.totalBytes + modelCheck.totalBytes
        )
    }

    suspend fun downloadOmniVoiceModels(
        consentConfirmed: Boolean,
        useLowMemoryQ4: Boolean = false
    ): Result<VoiceModelAvailability.Installed> {
        if (!consentConfirmed) {
            return Result.failure(IllegalStateException("Owner download consent is required."))
        }
        downloadCancelled = false
        val destDir = omniVoiceDirectory().apply { mkdirs() }
        val tokDest = File(destDir, OmniVoiceModelSpec.TOKENIZER_FILE)
        val tokReady = validateSingleFileModel(
            tokDest,
            OmniVoiceModelSpec.TOKENIZER_BYTES,
            OmniVoiceModelSpec.TOKENIZER_SHA256
        ) is VoiceModelAvailability.Installed
        if (!tokReady) {
            val tokRes = downloadVerifiedSingleFile(
                url = OmniVoiceModelSpec.TOKENIZER_URL,
                destFile = tokDest,
                expectedBytes = OmniVoiceModelSpec.TOKENIZER_BYTES,
                expectedSha256 = OmniVoiceModelSpec.TOKENIZER_SHA256,
                progressLabel = "Downloading OmniVoice Codec Tokenizer (${OmniVoiceModelSpec.TOKENIZER_MB} MB)...",
                progressSink = _omniVoiceDownloadProgress
            )
            if (tokRes.isFailure) {
                refreshAvailability()
                return Result.failure(tokRes.exceptionOrNull()!!)
            }
        }

        val modelName = if (useLowMemoryQ4) OmniVoiceModelSpec.QUANT_Q4_FILE else OmniVoiceModelSpec.QUANT_Q8_FILE
        val modelUrl = if (useLowMemoryQ4) OmniVoiceModelSpec.QUANT_Q4_URL else OmniVoiceModelSpec.QUANT_Q8_URL
        val modelBytes = if (useLowMemoryQ4) OmniVoiceModelSpec.QUANT_Q4_BYTES else OmniVoiceModelSpec.QUANT_Q8_BYTES
        val modelSha = if (useLowMemoryQ4) OmniVoiceModelSpec.QUANT_Q4_SHA256 else OmniVoiceModelSpec.QUANT_Q8_SHA256
        val modelMb = if (useLowMemoryQ4) OmniVoiceModelSpec.QUANT_Q4_MB else OmniVoiceModelSpec.QUANT_Q8_MB
        val modelDest = File(destDir, modelName)

        val modelReady = validateSingleFileModel(modelDest, modelBytes, modelSha) is VoiceModelAvailability.Installed
        if (!modelReady) {
            val modelRes = downloadVerifiedSingleFile(
                url = modelUrl,
                destFile = modelDest,
                expectedBytes = modelBytes,
                expectedSha256 = modelSha,
                progressLabel = "Downloading OmniVoice $modelName ($modelMb MB)...",
                progressSink = _omniVoiceDownloadProgress
            )
            if (modelRes.isFailure) {
                refreshAvailability()
                return Result.failure(modelRes.exceptionOrNull()!!)
            }
        }

        refreshAvailability()
        val installed = validateOmniVoiceInstalled(preferLowMemoryQuant = useLowMemoryQ4)
        return if (installed is VoiceModelAvailability.Installed) {
            Result.success(installed)
        } else {
            Result.failure(IllegalStateException("OmniVoice integrity check failed: $installed"))
        }
    }

    open fun validateLiteRtGpuInstalled(): VoiceModelAvailability =
        validateSingleFileModel(
            file = File(liteRtDirectory(), LiteRtKokoroModelSpec.GPU_FILE_NAME),
            expectedBytes = LiteRtKokoroModelSpec.GPU_BYTES,
            expectedSha256 = LiteRtKokoroModelSpec.GPU_SHA256
        )

    open fun validateLiteRtCpuInstalled(): VoiceModelAvailability =
        validateSingleFileModel(
            file = File(liteRtDirectory(), LiteRtKokoroModelSpec.CPU_FILE_NAME),
            expectedBytes = LiteRtKokoroModelSpec.CPU_BYTES,
            expectedSha256 = LiteRtKokoroModelSpec.CPU_SHA256
        )

    private fun validateSingleFileModel(
        file: File,
        expectedBytes: Long,
        expectedSha256: String
    ): VoiceModelAvailability {
        if (!file.exists()) return VoiceModelAvailability.NotInstalled
        val actualLen = file.length()
        if (actualLen != expectedBytes) {
            return VoiceModelAvailability.Corrupted(
                "${file.name} size mismatch ($actualLen vs $expectedBytes)"
            )
        }
        val marker = File(file.parentFile, "${file.name}.sha256")
        if (!marker.exists() || marker.readText().trim().lowercase() != expectedSha256) {
            val digest = runCatching { computeSha256(file) }.getOrNull()
                ?: return VoiceModelAvailability.Corrupted("Unable to read ${file.name}")
            if (!digest.equals(expectedSha256, ignoreCase = true)) {
                return VoiceModelAvailability.Corrupted("${file.name} SHA-256 mismatch")
            }
            runCatching { marker.writeText(expectedSha256) }
        }
        return VoiceModelAvailability.Installed(file.parentFile ?: liteRtDirectory(), actualLen)
    }

    suspend fun downloadLiteRtGpuModel(consentConfirmed: Boolean): Result<VoiceModelAvailability.Installed> {
        if (!consentConfirmed) {
            return Result.failure(IllegalStateException("Owner download consent is required."))
        }
        val destDir = liteRtDirectory().apply { mkdirs() }
        val destFile = File(destDir, LiteRtKokoroModelSpec.GPU_FILE_NAME)
        val res = downloadVerifiedSingleFile(
            url = LiteRtKokoroModelSpec.GPU_URL,
            destFile = destFile,
            expectedBytes = LiteRtKokoroModelSpec.GPU_BYTES,
            expectedSha256 = LiteRtKokoroModelSpec.GPU_SHA256,
            progressLabel = "Downloading AME White GPU FP16 (${LiteRtKokoroModelSpec.GPU_MB} MB)…",
            progressSink = _liteRtDownloadProgress
        )
        if (res.isFailure) {
            refreshAvailability()
            return Result.failure(res.exceptionOrNull()!!)
        }
        runCatching {
            File(destDir, "${LiteRtKokoroModelSpec.GPU_FILE_NAME}.sha256")
                .writeText(LiteRtKokoroModelSpec.GPU_SHA256)
        }
        refreshAvailability()
        val installed = validateLiteRtGpuInstalled()
        return if (installed is VoiceModelAvailability.Installed) {
            Result.success(installed)
        } else {
            Result.failure(IllegalStateException("LiteRT GPU model integrity check failed: $installed"))
        }
    }

    private fun deleteDirectory(dir: File): Boolean {
        synchronized(downloadLock) {
            onBeforeDeleteModel?.invoke()
            val removed = !dir.exists() || dir.deleteRecursively()
            refreshAvailability()
            return removed
        }
    }

    private fun resolveExtractedModelRoot(stageDir: File, modelId: String): File? {
        if (File(stageDir, "model.int8.onnx").exists()) return stageDir
        val nested = File(stageDir, modelId)
        if (nested.exists() && File(nested, "model.int8.onnx").exists()) return nested
        return stageDir.listFiles()?.firstOrNull { it.isDirectory && File(it, "model.int8.onnx").exists() }
    }

    private fun extractTarBz2Safely(archive: File, destDir: File) {
        destDir.mkdirs()
        val canonicalRoot = destDir.canonicalFile
        FileInputStream(archive).use { fis ->
            BufferedInputStream(fis).use { bis ->
                BZip2CompressorInputStream(bis).use { bzip ->
                    TarArchiveInputStream(bzip).use { tar ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (downloadCancelled) {
                                throw IllegalStateException("Extraction cancelled")
                            }
                            val entry = tar.nextEntry ?: break
                            val outFile = File(canonicalRoot, entry.name).canonicalFile
                            if (!outFile.path.startsWith(canonicalRoot.path + File.separator) &&
                                outFile != canonicalRoot
                            ) {
                                throw SecurityException("Blocked unsafe archive entry path: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val count = tar.read(buffer)
                                        if (count <= 0) break
                                        fos.write(buffer, 0, count)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = fis.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Checksum-pinned metadata for Google's LiteRT-LM Kokoro-82M bundle (`litert-community/Kokoro-82M`).
 * Provides GPU FP16 (OpenCL Xclipse 940 / Adreno) and CPU XNNPACK variants under Apache-2.0.
 */
object LiteRtKokoroModelSpec {
    const val MODEL_ID = "kokoro-litert-lm"
    const val DISPLAY_NAME = "AME White GPU (LiteRT Kokoro-82M)"
    const val LICENSE = "Apache License 2.0"

    const val GPU_FILE_NAME = "kokoro_int8_gpu_fp16.litertlm"
    const val GPU_URL =
        "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_gpu_fp16.litertlm"
    const val GPU_BYTES = 294_750_530L
    const val GPU_MB = 281L
    const val GPU_SHA256 =
        "1ef178b127ec48c737daf17eabb4cea5f6b3ffbc510aced270fe5c267bbeac52"

    const val CPU_FILE_NAME = "kokoro_int8_fp16.litertlm"
    const val CPU_URL =
        "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_fp16.litertlm"
    const val CPU_BYTES = 294_783_298L
    const val CPU_MB = 281L
    const val CPU_SHA256 =
        "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1"
}

/**
 * Checksum-pinned metadata for OmniVoice GGUF weights (`Serveurperso/OmniVoice-GGUF` derived
 * from `k2-fsa/OmniVoice`). Kept completely outside the base APK and verified atomically via SHA-256.
 */
object OmniVoiceModelSpec {
    const val MODEL_ID = "omnivoice-gguf"
    const val DISPLAY_NAME = "OmniVoice Adaptive (Vulkan GPU GGUF)"
    const val LICENSE = "Runtime MIT / Code Apache-2.0 / Pretrained Weights CC-BY-NC"

    const val QUANT_Q8_FILE = "omnivoice-base-Q8_0.gguf"
    const val QUANT_Q8_URL =
        "https://huggingface.co/Serveurperso/OmniVoice-GGUF/resolve/main/omnivoice-base-Q8_0.gguf"
    const val QUANT_Q8_BYTES = 656_395_008L
    const val QUANT_Q8_MB = 626L
    const val QUANT_Q8_SHA256 =
        "2882d887921798aea13d45236556bdf8012842ab6f8cd2690943eead6289f298"

    const val QUANT_Q4_FILE = "omnivoice-base-Q4_K_M.gguf"
    const val QUANT_Q4_URL =
        "https://huggingface.co/Serveurperso/OmniVoice-GGUF/resolve/main/omnivoice-base-Q4_K_M.gguf"
    const val QUANT_Q4_BYTES = 407_485_216L
    const val QUANT_Q4_MB = 389L
    const val QUANT_Q4_SHA256 =
        "4836ba5affcb83c04d08b3e96b6e48ac839947ee3864188739807b68e0e159c6"

    const val TOKENIZER_FILE = "omnivoice-tokenizer-Q4_K_M.gguf"
    const val TOKENIZER_URL =
        "https://huggingface.co/Serveurperso/OmniVoice-GGUF/resolve/main/omnivoice-tokenizer-Q4_K_M.gguf"
    const val TOKENIZER_BYTES = 252_474_112L
    const val TOKENIZER_MB = 241L
    const val TOKENIZER_SHA256 =
        "988fc32bc699bce361c44e9af8383be9811960441f293eb5ab4ec6bf6386378d"
}
