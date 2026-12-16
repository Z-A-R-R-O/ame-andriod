package com.opendroid.ai.core.voice

import android.content.Context
import android.content.res.AssetManager
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Installation & integrity state for a local speech recognition model.
 */
sealed interface SpeechModelAvailability {
    data object NotInstalled : SpeechModelAvailability
    data class Installed(val modelDir: File, val totalBytes: Long) : SpeechModelAvailability
    data class Corrupted(val reason: String) : SpeechModelAvailability
}

/**
 * Progress snapshot emitted during verified model downloads.
 */
data class ModelDownloadProgress(
    val modelId: SpeechModelId,
    val currentFile: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val isVerifying: Boolean = false
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Result of validating the bundled Silero VAD ONNX asset.
 */
sealed interface VadIntegrityResult {
    data object Valid : VadIntegrityResult
    data class Invalid(val reason: String) : VadIntegrityResult
}

/**
 * Manages downloadable offline Whisper INT8 models and bundled Silero VAD verification:
 * availability, SHA-256 verification, license/provenance tracking, storage guards, download
 * progress, and clean removal.
 */
open class SpeechModelManager(
    private val modelsRootDir: File,
    private val okHttpClient: OkHttpClient = OkHttpClient(),
    private val freeSpaceBytesProvider: (File) -> Long = { dir ->
        dir.mkdirs()
        runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
    },
    private val onBeforeDeleteModel: ((SpeechModelId) -> Unit)? = null
) {

    constructor(
        context: Context,
        okHttpClient: OkHttpClient = OkHttpClient(),
        onBeforeDeleteModel: ((SpeechModelId) -> Unit)? = null
    ) : this(
        modelsRootDir = File(context.filesDir, "speech_models"),
        okHttpClient = okHttpClient,
        onBeforeDeleteModel = onBeforeDeleteModel
    )

    private val downloadLock = Any()
    @Volatile private var activeCall: Call? = null
    @Volatile private var downloadCancelled = false

    private val _availability = MutableStateFlow<Map<SpeechModelId, SpeechModelAvailability>>(
        SpeechModelId.entries.associateWith { SpeechModelAvailability.NotInstalled }
    )
    val availability: StateFlow<Map<SpeechModelId, SpeechModelAvailability>> = _availability.asStateFlow()

    private val _downloadProgress = MutableStateFlow<ModelDownloadProgress?>(null)
    val downloadProgress: StateFlow<ModelDownloadProgress?> = _downloadProgress.asStateFlow()

    fun modelDirectory(modelId: SpeechModelId): File = File(modelsRootDir, modelId.id)

    fun refreshAvailability(): Map<SpeechModelId, SpeechModelAvailability> {
        val next = computeAllAvailability()
        _availability.value = next
        return next
    }

    open fun validateInstalledModel(modelId: SpeechModelId): SpeechModelAvailability {
        val dir = modelDirectory(modelId)
        if (!dir.exists() || !dir.isDirectory) {
            return SpeechModelAvailability.NotInstalled
        }
        var existingCount = 0
        for (spec in modelId.files) {
            if (File(dir, spec.fileName).exists()) {
                existingCount += 1
            }
        }
        if (existingCount == 0) {
            return SpeechModelAvailability.NotInstalled
        }
        for (spec in modelId.files) {
            val file = File(dir, spec.fileName)
            if (!file.isFile) {
                return SpeechModelAvailability.Corrupted("Missing ${spec.fileName}")
            }
            if (file.length() != spec.expectedBytes) {
                return SpeechModelAvailability.Corrupted(
                    "Size mismatch for ${spec.fileName}: expected ${spec.expectedBytes}, got ${file.length()}"
                )
            }
            val actualHash = sha256Hex(file)
            if (!actualHash.equals(spec.expectedSha256, ignoreCase = true)) {
                return SpeechModelAvailability.Corrupted(
                    "SHA-256 mismatch for ${spec.fileName}"
                )
            }
        }
        return SpeechModelAvailability.Installed(dir, modelId.totalBytes)
    }

    /**
     * Downloads and SHA-256-verifies [modelId] into a staging directory before atomic promotion.
     * Requires explicit owner consent (`consentConfirmed == true`).
     */
    fun downloadModel(
        modelId: SpeechModelId,
        consentConfirmed: Boolean
    ): Result<File> {
        if (!consentConfirmed) {
            return Result.failure(IllegalStateException("Explicit owner download consent is required"))
        }

        val currentStatus = validateInstalledModel(modelId)
        if (currentStatus is SpeechModelAvailability.Installed) {
            refreshAvailability()
            return Result.success(currentStatus.modelDir)
        }

        val targetDir = modelDirectory(modelId)
        val stagingDir = File(modelsRootDir, "${modelId.id}.staging")

        synchronized(downloadLock) {
            downloadCancelled = false
            val freeBytes = freeSpaceBytesProvider(modelsRootDir)
            val requiredWithHeadroom = (modelId.totalBytes * 1.25).toLong()
            if (freeBytes < requiredWithHeadroom) {
                return Result.failure(
                    IllegalStateException(
                        "Insufficient free storage for ${modelId.displayName}: need ${(requiredWithHeadroom / (1024 * 1024))} MB"
                    )
                )
            }

            stagingDir.deleteRecursively()
            if (!stagingDir.mkdirs() && !stagingDir.isDirectory) {
                return Result.failure(IllegalStateException("Unable to create model staging directory"))
            }

            var accumulatedBytes = 0L
            try {
                for (spec in modelId.files) {
                    if (downloadCancelled) {
                        throw IllegalStateException("Model download cancelled")
                    }
                    val stagedFile = File(stagingDir, spec.fileName)
                    val digest = MessageDigest.getInstance("SHA-256")
                    val req = Request.Builder().url(spec.downloadUrl).build()
                    val call = okHttpClient.newCall(req)
                    activeCall = call

                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            throw IllegalStateException("HTTP ${response.code} downloading ${spec.fileName}")
                        }
                        val body = response.body
                        val buffer = ByteArray(16 * 1024)
                        FileOutputStream(stagedFile).use { fos ->
                            body.byteStream().use { input ->
                                while (true) {
                                    if (downloadCancelled) {
                                        throw IllegalStateException("Model download cancelled")
                                    }
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    fos.write(buffer, 0, read)
                                    digest.update(buffer, 0, read)
                                    accumulatedBytes += read
                                    _downloadProgress.value = ModelDownloadProgress(
                                        modelId = modelId,
                                        currentFile = spec.fileName,
                                        bytesDownloaded = accumulatedBytes,
                                        totalBytes = modelId.totalBytes,
                                        isVerifying = false
                                    )
                                }
                            }
                        }
                    }

                    _downloadProgress.value = ModelDownloadProgress(
                        modelId = modelId,
                        currentFile = spec.fileName,
                        bytesDownloaded = accumulatedBytes,
                        totalBytes = modelId.totalBytes,
                        isVerifying = true
                    )

                    if (stagedFile.length() != spec.expectedBytes) {
                        throw IllegalStateException(
                            "Downloaded size mismatch for ${spec.fileName}: expected ${spec.expectedBytes}, got ${stagedFile.length()}"
                        )
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualHash.equals(spec.expectedSha256, ignoreCase = true)) {
                        throw IllegalStateException("SHA-256 verification failed for ${spec.fileName}")
                    }
                }

                // Write local provenance note alongside verified files.
                File(stagingDir, "PROVENANCE.txt").writeText(
                    buildString {
                        appendLine("Model: ${modelId.displayName} (${modelId.id})")
                        appendLine("License: ${modelId.licenseSpdx}")
                        appendLine("Total bytes: ${modelId.totalBytes}")
                        modelId.files.forEach { spec ->
                            appendLine("${spec.fileName} | size=${spec.expectedBytes} | sha256=${spec.expectedSha256}")
                        }
                    }
                )

                targetDir.deleteRecursively()
                if (!stagingDir.renameTo(targetDir)) {
                    throw IllegalStateException("Failed to finalize model directory rename")
                }

                refreshAvailability()
                return Result.success(targetDir)
            } catch (t: Throwable) {
                stagingDir.deleteRecursively()
                refreshAvailability()
                return Result.failure(t)
            } finally {
                activeCall = null
                _downloadProgress.value = null
            }
        }
    }

    fun cancelDownload() {
        downloadCancelled = true
        activeCall?.cancel()
    }

    fun deleteModel(modelId: SpeechModelId): Boolean {
        onBeforeDeleteModel?.invoke(modelId)
        val dir = modelDirectory(modelId)
        val staging = File(modelsRootDir, "${modelId.id}.staging")
        staging.deleteRecursively()
        val deleted = !dir.exists() || dir.deleteRecursively()
        refreshAvailability()
        return deleted
    }

    fun storageUsageBytes(modelId: SpeechModelId): Long {
        val dir = modelDirectory(modelId)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun computeAllAvailability(): Map<SpeechModelId, SpeechModelAvailability> =
        SpeechModelId.entries.associateWith { validateInstalledModel(it) }

    companion object {
        fun validateBundledVadAsset(assetManager: AssetManager): VadIntegrityResult =
            validateVadStream { assetManager.open(BundledVadSpec.ASSET_PATH) }

        fun validateVadStream(openStream: () -> java.io.InputStream): VadIntegrityResult =
            validateAssetStream(
                assetPath = BundledVadSpec.ASSET_PATH,
                expectedBytes = BundledVadSpec.EXPECTED_BYTES,
                expectedSha256 = BundledVadSpec.EXPECTED_SHA256,
                label = "VAD",
                openStream = openStream
            )

        fun validateBundledDenoiserAsset(assetManager: AssetManager): VadIntegrityResult =
            validateAssetStream(
                assetPath = BundledDenoiserSpec.ASSET_PATH,
                expectedBytes = BundledDenoiserSpec.EXPECTED_BYTES,
                expectedSha256 = BundledDenoiserSpec.EXPECTED_SHA256,
                label = "Denoiser"
            ) { assetManager.open(BundledDenoiserSpec.ASSET_PATH) }

        fun validateAssetStream(
            assetPath: String,
            expectedBytes: Long,
            expectedSha256: String,
            label: String,
            openStream: () -> java.io.InputStream
        ): VadIntegrityResult {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            try {
                openStream().use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        digest.update(buf, 0, read)
                        totalBytes += read
                    }
                }
            } catch (e: Exception) {
                return VadIntegrityResult.Invalid("Missing $label asset $assetPath")
            }
            if (totalBytes != expectedBytes) {
                return VadIntegrityResult.Invalid(
                    "Corrupted $label asset size: expected $expectedBytes, got $totalBytes"
                )
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
                return VadIntegrityResult.Invalid("$label SHA-256 checksum mismatch")
            }
            return VadIntegrityResult.Valid
        }

        private fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
