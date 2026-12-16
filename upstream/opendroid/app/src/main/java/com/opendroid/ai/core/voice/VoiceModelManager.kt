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

/**
 * Curated Kokoro-82M v1.0 voice presets for Operation White.
 *
 * Speaker IDs come from Sherpa-ONNX `scripts/kokoro/v1.0/generate_voices_bin.py`:
 * `af_heart` = 3 (default everyday voice "Ame White"), `af_bella` = 2, `af_sky` = 10.
 */
enum class KokoroVoiceProfile(
    val id: String,
    val speakerKey: String,
    val speakerId: Int,
    val displayName: String,
    val subtitle: String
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
 * Manages downloadable, SHA-256 verified offline Kokoro-82M voice weights under `files/voice_models/`.
 */
open class VoiceModelManager(
    private val modelsRootDir: File,
    private val okHttpClient: OkHttpClient = OkHttpClient(),
    private val freeSpaceBytesProvider: (File) -> Long = { dir ->
        dir.mkdirs()
        runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
    },
    private val onBeforeDeleteModel: (() -> Unit)? = null
) {

    constructor(
        context: Context,
        okHttpClient: OkHttpClient = OkHttpClient(),
        onBeforeDeleteModel: (() -> Unit)? = null
    ) : this(
        modelsRootDir = File(context.filesDir, "voice_models"),
        okHttpClient = okHttpClient,
        onBeforeDeleteModel = onBeforeDeleteModel
    )

    private val downloadLock = Any()
    @Volatile private var activeCall: Call? = null
    @Volatile private var downloadCancelled = false

    private val _availability = MutableStateFlow<VoiceModelAvailability>(VoiceModelAvailability.NotInstalled)
    val availability: StateFlow<VoiceModelAvailability> = _availability.asStateFlow()

    private val _downloadProgress = MutableStateFlow<VoiceDownloadProgress?>(null)
    val downloadProgress: StateFlow<VoiceDownloadProgress?> = _downloadProgress.asStateFlow()

    fun modelDirectory(): File = File(modelsRootDir, KokoroModelSpec.MODEL_ID)

    fun refreshAvailability(): VoiceModelAvailability {
        val status = validateInstalled()
        _availability.value = status
        return status
    }

    open fun validateInstalled(): VoiceModelAvailability {
        val dir = modelDirectory()
        if (!dir.exists() || !dir.isDirectory) {
            return VoiceModelAvailability.NotInstalled
        }
        val espeakDir = File(dir, "espeak-ng-data")
        if (!espeakDir.exists() || !espeakDir.isDirectory) {
            return VoiceModelAvailability.Corrupted("Missing espeak-ng-data directory")
        }

        var totalBytes = 0L
        for ((name, spec) in KokoroModelSpec.CORE_FILES) {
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
        synchronized(downloadLock) {
            downloadCancelled = false
            modelsRootDir.mkdirs()
            val minRequiredBytes = (KokoroModelSpec.ARCHIVE_BYTES * 3L) // archive + extracted headroom
            val freeBytes = freeSpaceBytesProvider(modelsRootDir)
            if (freeBytes < minRequiredBytes) {
                return Result.failure(
                    IllegalStateException("Not enough free storage (need ~${minRequiredBytes / (1024 * 1024)} MB free).")
                )
            }

            val tmpArchive = File(modelsRootDir, "${KokoroModelSpec.MODEL_ID}.tar.bz2.tmp")
            val stageDir = File(modelsRootDir, "${KokoroModelSpec.MODEL_ID}.staging")
            val targetDir = modelDirectory()
            tmpArchive.delete()
            stageDir.deleteRecursively()

            return try {
                val request = Request.Builder().url(KokoroModelSpec.ARCHIVE_URL).get().build()
                val call = okHttpClient.newCall(request)
                activeCall = call
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        return Result.failure(IllegalStateException("Download failed with HTTP ${response.code}"))
                    }
                    val total = response.body.contentLength().takeIf { it > 0L } ?: KokoroModelSpec.ARCHIVE_BYTES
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
                                _downloadProgress.value = VoiceDownloadProgress(
                                    stageLabel = "Downloading Ame White voice…",
                                    bytesProcessed = downloaded,
                                    totalBytes = total
                                )
                            }
                        }
                    }
                }

                _downloadProgress.value = VoiceDownloadProgress(
                    stageLabel = "Verifying SHA-256 checksum…",
                    bytesProcessed = KokoroModelSpec.ARCHIVE_BYTES,
                    totalBytes = KokoroModelSpec.ARCHIVE_BYTES
                )
                val archiveSha = computeSha256(tmpArchive)
                if (!archiveSha.equals(KokoroModelSpec.ARCHIVE_SHA256, ignoreCase = true)) {
                    tmpArchive.delete()
                    return Result.failure(IllegalStateException("Archive SHA-256 verification failed ($archiveSha)"))
                }

                _downloadProgress.value = VoiceDownloadProgress(
                    stageLabel = "Extracting Kokoro-82M voice assets…",
                    bytesProcessed = KokoroModelSpec.ARCHIVE_BYTES,
                    totalBytes = KokoroModelSpec.ARCHIVE_BYTES
                )
                extractTarBz2Safely(tmpArchive, stageDir)
                tmpArchive.delete()

                val resolvedExtractedRoot = resolveExtractedModelRoot(stageDir)
                    ?: return Result.failure(IllegalStateException("Extracted archive missing Kokoro model directory"))

                onBeforeDeleteModel?.invoke()
                if (targetDir.exists()) targetDir.deleteRecursively()
                if (!resolvedExtractedRoot.renameTo(targetDir)) {
                    resolvedExtractedRoot.copyRecursively(targetDir, overwrite = true)
                }
                stageDir.deleteRecursively()

                val validated = refreshAvailability()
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
                _downloadProgress.value = null
            }
        }
    }

    fun cancelActiveDownload() {
        downloadCancelled = true
        activeCall?.cancel()
    }

    fun deleteModel(): Boolean {
        synchronized(downloadLock) {
            onBeforeDeleteModel?.invoke()
            val dir = modelDirectory()
            val removed = !dir.exists() || dir.deleteRecursively()
            refreshAvailability()
            return removed
        }
    }

    private fun resolveExtractedModelRoot(stageDir: File): File? {
        if (File(stageDir, "model.int8.onnx").exists()) return stageDir
        val nested = File(stageDir, KokoroModelSpec.MODEL_ID)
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
