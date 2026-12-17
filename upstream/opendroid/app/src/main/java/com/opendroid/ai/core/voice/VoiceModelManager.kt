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
import java.security.MessageDigest

enum class TtsModelArchitecture {
    KOKORO_82M,
    KITTEN_V0_8
}

/**
 * Curated offline neural TTS voice presets (Kokoro-82M v1.0 & KittenTTS Nano v0.8 INT8).
 *
 * Kokoro Speaker IDs: `af_heart` = 3 (default "Ame White"), `af_bella` = 2, `af_sky` = 10.
 * KittenTTS v0.8 Speaker IDs: `expr-voice-4-f` = 5, `expr-voice-5-f` = 7, `expr-voice-2-f` = 1.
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
        displayName = "Ame White",
        subtitle = "af_heart · Warm, soft & charming everyday voice (Default)"
    ),
    AF_BELLA(
        id = "af_bella",
        speakerKey = "af_bella",
        speakerId = 2,
        displayName = "Bella",
        subtitle = "af_bella · Calm, clear alternative voice"
    ),
    AF_SKY(
        id = "af_sky",
        speakerKey = "af_sky",
        speakerId = 10,
        displayName = "Sky",
        subtitle = "af_sky · Crisp, neutral alternative voice"
    ),
    AME_KITTEN_SPARK(
        id = "ame_kitten_spark",
        speakerKey = "expr-voice-4-f",
        speakerId = 5,
        displayName = "Ame Quick Spark",
        subtitle = "Kitten v0.8 · Warm, expressive fast voice (~0.50x RTF on S24; Apache-2.0)",
        architecture = TtsModelArchitecture.KITTEN_V0_8
    ),
    AME_KITTEN_CALM(
        id = "ame_kitten_calm",
        speakerKey = "expr-voice-5-f",
        speakerId = 7,
        displayName = "Ame Quick Calm",
        subtitle = "Kitten v0.8 · Soft, ultra-low-latency voice (~0.46x RTF on S24; Apache-2.0)",
        architecture = TtsModelArchitecture.KITTEN_V0_8
    ),
    AME_KITTEN_SOFT(
        id = "ame_kitten_soft",
        speakerKey = "expr-voice-2-f",
        speakerId = 1,
        displayName = "Ame Quick Soft",
        subtitle = "Kitten v0.8 · Gentle everyday conversational voice (Apache-2.0)",
        architecture = TtsModelArchitecture.KITTEN_V0_8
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
 * Checksum-pinned metadata for fast offline KittenTTS Nano v0.8 INT8 (~29.8 MiB archive).
 */
object KittenModelSpec {
    const val MODEL_ID = "kitten-nano-en-v0_8-int8"
    const val DISPLAY_NAME = "KittenTTS Nano v0.8 Fast (INT8)"
    const val LICENSE = "Apache License 2.0"
    const val ARCHIVE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_8-int8.tar.bz2"
    const val ARCHIVE_BYTES = 31_220_690L
    const val ARCHIVE_SHA256 =
        "6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd"
    const val APPROX_EXTRACTED_MB = 34L
    const val US_LEXICON_URL =
        "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main/lexicon-us-en.txt"
    const val US_LEXICON_BYTES = 5_956_885L
    const val US_LEXICON_SHA256 =
        "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"

    val CORE_FILES: Map<String, Pair<Long, String>> = mapOf(
        "model.int8.onnx" to (24_370_878L to "0ba1e21eda9c8bcc4a70ada7e0d27fefc9ba775aaa037547248ec71f9a3d9b7d"),
        "voices.bin" to (3_276_800L to "d520519c4a3519d44fcfcd943ed0b1e3c5da5cee0eea501d922fac1a93cd24dc"),
        "tokens.txt" to (1_064L to "934a4188addc7665dd3410256bb622169242357fbb99d840d9351209b486dabb")
    )
}

/**
 * Manages downloadable, SHA-256 verified offline voice weights (Kokoro-82M & KittenTTS v0.8) under `files/voice_models/`.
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

    private val _kittenAvailability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val kittenAvailability: StateFlow<VoiceModelAvailability> = _kittenAvailability.asStateFlow()

    private val _kittenDownloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val kittenDownloadProgress: StateFlow<VoiceDownloadProgress?> = _kittenDownloadProgress.asStateFlow()

    private val _liteRtGpuAvailability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val liteRtGpuAvailability: StateFlow<VoiceModelAvailability> = _liteRtGpuAvailability.asStateFlow()

    private val _liteRtDownloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val liteRtDownloadProgress: StateFlow<VoiceDownloadProgress?> = _liteRtDownloadProgress.asStateFlow()

    fun modelDirectory(): File = File(modelsRootDir, KokoroModelSpec.MODEL_ID)

    fun kittenDirectory(): File = File(modelsRootDir, KittenModelSpec.MODEL_ID)

    fun liteRtDirectory(): File = File(modelsRootDir, LiteRtKokoroModelSpec.MODEL_ID)

    fun refreshAvailability(): VoiceModelAvailability {
        val kokoroStatus = validateInstalled()
        _availability.value = kokoroStatus
        _kittenAvailability.value = validateKittenInstalled()
        _liteRtGpuAvailability.value = validateLiteRtGpuInstalled()
        return kokoroStatus
    }

    open fun validateInstalled(): VoiceModelAvailability =
        validateDirectoryFiles(
            dir = modelDirectory(),
            coreFiles = KokoroModelSpec.CORE_FILES,
            requireEspeakDir = true
        )

    open fun validateKittenInstalled(): VoiceModelAvailability =
        validateDirectoryFiles(
            dir = kittenDirectory(),
            coreFiles = KittenModelSpec.CORE_FILES,
            requireEspeakDir = false
        )

    /**
     * Stages `assets/tts/lexicon-ame-custom.txt` (if bundled in APK) and returns comma-joined
     * Sherpa lexicon paths (custom Ame/Zarro IPA first, then US/GB English lexicons).
     */
    fun resolveLexiconPaths(primaryDir: File): String {
        val customLex = ensureCustomLexiconFile()
        val usLex = listOf(primaryDir, modelDirectory(), kittenDirectory())
            .map { File(it, "lexicon-us-en.txt") }
            .firstOrNull { it.exists() }
        val gbLex = listOf(primaryDir, modelDirectory(), kittenDirectory())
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
            return Result.failure(IllegalStateException("Explicit owner consent is required before downloading Ame White voice weights."))
        }
        return downloadAndInstallArchive(
            modelId = KokoroModelSpec.MODEL_ID,
            displayLabel = "Ame White voice",
            archiveUrl = KokoroModelSpec.ARCHIVE_URL,
            archiveBytes = KokoroModelSpec.ARCHIVE_BYTES,
            archiveSha256 = KokoroModelSpec.ARCHIVE_SHA256,
            targetDir = modelDirectory(),
            progressSink = _downloadProgress,
            validateAfter = ::validateInstalled
        )
    }

    fun downloadKittenModel(consentConfirmed: Boolean): Result<VoiceModelAvailability.Installed> {
        if (!consentConfirmed) {
            return Result.failure(IllegalStateException("Explicit owner consent is required before downloading KittenTTS voice weights."))
        }
        val archiveRes = downloadAndInstallArchive(
            modelId = KittenModelSpec.MODEL_ID,
            displayLabel = "Ame Quick (Kitten v0.8) voice",
            archiveUrl = KittenModelSpec.ARCHIVE_URL,
            archiveBytes = KittenModelSpec.ARCHIVE_BYTES,
            archiveSha256 = KittenModelSpec.ARCHIVE_SHA256,
            targetDir = kittenDirectory(),
            progressSink = _kittenDownloadProgress,
            validateAfter = ::validateKittenInstalled
        )
        if (archiveRes.isFailure) return archiveRes

        // KittenTTS v0.8 tarball omits lexicon-us-en.txt; ensure it is present if Kokoro is not installed.
        val usInKokoro = File(modelDirectory(), "lexicon-us-en.txt")
        val usInKitten = File(kittenDirectory(), "lexicon-us-en.txt")
        if (!usInKokoro.exists() && (!usInKitten.exists() || usInKitten.length() != KittenModelSpec.US_LEXICON_BYTES)) {
            val lexRes = downloadVerifiedSingleFile(
                url = KittenModelSpec.US_LEXICON_URL,
                destFile = usInKitten,
                expectedBytes = KittenModelSpec.US_LEXICON_BYTES,
                expectedSha256 = KittenModelSpec.US_LEXICON_SHA256,
                progressLabel = "Downloading English IPA lexicon…",
                progressSink = _kittenDownloadProgress
            )
            if (lexRes.isFailure) {
                return Result.failure(lexRes.exceptionOrNull()!!)
            }
        }
        refreshAvailability()
        return archiveRes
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
                        return Result.failure(IllegalStateException("Lexicon download failed with HTTP ${response.code}"))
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
                    return Result.failure(IllegalStateException("Lexicon size mismatch"))
                }
                val sha = computeSha256(tmpFile)
                if (!sha.equals(expectedSha256, ignoreCase = true)) {
                    tmpFile.delete()
                    return Result.failure(IllegalStateException("Lexicon SHA-256 checksum mismatch"))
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

    fun deleteKittenModel(): Boolean = deleteDirectory(kittenDirectory())

    fun deleteLiteRtModel(): Boolean = deleteDirectory(liteRtDirectory())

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
            progressLabel = "Downloading Ame White GPU FP16 (${LiteRtKokoroModelSpec.GPU_MB} MB)…",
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
    const val DISPLAY_NAME = "Ame White GPU (LiteRT Kokoro-82M)"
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
