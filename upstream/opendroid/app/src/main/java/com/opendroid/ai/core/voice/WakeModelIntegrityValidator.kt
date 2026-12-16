package com.opendroid.ai.core.voice

import android.content.res.AssetManager
import java.io.InputStream
import java.security.MessageDigest

/**
 * Outcome of verifying pinned wake model assets prior to loading native ONNX inference.
 */
sealed interface ModelIntegrityResult {
    data class Valid(val validTokens: Set<String>) : ModelIntegrityResult
    data class Invalid(val reason: String) : ModelIntegrityResult
}

/**
 * Validates bundled or staged wake-word model files against pinned byte lengths, SHA-256 digests,
 * and parsed phoneme token dictionaries. Fails closed if any asset is missing or corrupted.
 */
object WakeModelIntegrityValidator {

    fun validateFromAssets(assetManager: AssetManager): ModelIntegrityResult {
        return validate(
            openStream = { fileName ->
                assetManager.open("${WakeModelSpec.ASSET_DIR}/$fileName")
            }
        )
    }

    fun validate(
        openStream: (fileName: String) -> InputStream
    ): ModelIntegrityResult {
        var tokensContent = ""
        for (expected in WakeModelSpec.REQUIRED_MODEL_FILES) {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            val capturedBytes = if (expected.fileName == WakeModelSpec.TOKENS_ASSET) {
                java.io.ByteArrayOutputStream()
            } else null

            try {
                openStream(expected.fileName).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        totalBytes += read
                        capturedBytes?.write(buffer, 0, read)
                    }
                }
            } catch (e: Exception) {
                return ModelIntegrityResult.Invalid("Missing wake model file: ${expected.fileName}")
            }

            if (totalBytes != expected.expectedBytes) {
                return ModelIntegrityResult.Invalid(
                    "Corrupted wake model size for ${expected.fileName}: expected ${expected.expectedBytes}, got $totalBytes"
                )
            }

            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(expected.expectedSha256, ignoreCase = true)) {
                return ModelIntegrityResult.Invalid(
                    "Checksum mismatch for ${expected.fileName}: expected ${expected.expectedSha256}, got $actualHash"
                )
            }

            if (capturedBytes != null) {
                tokensContent = capturedBytes.toString(Charsets.UTF_8.name())
            }
        }

        val tokens = parseTokensTxt(tokensContent)
        if (tokens.isEmpty()) {
            return ModelIntegrityResult.Invalid("Wake tokens dictionary is empty or malformed")
        }
        return ModelIntegrityResult.Valid(tokens)
    }

    fun parseTokensTxt(raw: String): Set<String> =
        raw.lineSequence()
            .mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                parts.firstOrNull()?.takeIf { it.isNotBlank() }
            }
            .toSet()
}
