package com.opendroid.ai.core.cognition

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class EvolutionRetentionPolicy(
    val maxActiveTraceDays: Int = 30,
    val maxActiveResolvedGapDays: Int = 14,
    val maxActiveTracesBeforeArchive: Int = 500
)

@Serializable
data class EncryptedEvolutionBackupEnvelope(
    val formatVersion: Int = 1,
    val kdf: String = "PBKDF2WithHmacSHA256",
    val iterations: Int = 65_536,
    val cipher: String = "AES/GCM/NoPadding",
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Authenticated AES-256-GCM encryption/decryption for portable MNEMOSYNE & EVOLUTION backups.
 * Fails explicitly with [SecurityException] / [IllegalArgumentException] on wrong passphrases
 * or tampered payloads instead of falling back or silently dropping data.
 */
object EvolutionCryptoBackup {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val aad = "AME-EVOLUTION-BACKUP-V1".toByteArray(StandardCharsets.UTF_8)
    private const val ITERATIONS = 65_536
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun encrypt(plainPayload: String, passphrase: String): String {
        require(passphrase.length >= 6) { "Backup passphrase must be at least 6 characters." }
        val rng = SecureRandom()
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val key = deriveAesKey(passphrase, salt, ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            updateAAD(aad)
        }
        val encrypted = cipher.doFinal(plainPayload.toByteArray(StandardCharsets.UTF_8))
        val env = EncryptedEvolutionBackupEnvelope(
            saltB64 = Base64.getEncoder().encodeToString(salt),
            ivB64 = Base64.getEncoder().encodeToString(iv),
            ciphertextB64 = Base64.getEncoder().encodeToString(encrypted)
        )
        return json.encodeToString(env)
    }

    fun decrypt(envelopeJson: String, passphrase: String): String {
        val env = runCatching {
            json.decodeFromString(EncryptedEvolutionBackupEnvelope.serializer(), envelopeJson)
        }.getOrElse { err ->
            throw IllegalArgumentException("Malformed encrypted EVOLUTION backup envelope.", err)
        }
        require(env.formatVersion == 1 && env.cipher == "AES/GCM/NoPadding") {
            "Unsupported backup envelope format v${env.formatVersion}."
        }
        return try {
            val salt = Base64.getDecoder().decode(env.saltB64)
            val iv = Base64.getDecoder().decode(env.ivB64)
            val ct = Base64.getDecoder().decode(env.ciphertextB64)
            val key = deriveAesKey(passphrase, salt, env.iterations.coerceAtLeast(10_000))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(aad)
            }
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            throw SecurityException("Encrypted EVOLUTION backup authentication failed (wrong passphrase or tampered payload).", t)
        }
    }

    private fun deriveAesKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }
}
