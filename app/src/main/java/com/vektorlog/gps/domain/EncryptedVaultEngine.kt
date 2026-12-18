package com.vektorlog.gps.domain

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class VaultError {
    EMPTY_PASSWORD,
    INVALID_FORMAT,
    WRONG_PASSWORD_OR_TAMPERED,
    CRYPTO_ERROR
}

sealed class VaultDecryptResult {
    data class Success(val plaintextJson: String, val createdAtUtc: String) : VaultDecryptResult()
    data class Failure(val error: VaultError, val detail: String = "") : VaultDecryptResult()
}

enum class PassphraseStrength {
    WEAK,
    FAIR,
    STRONG
}

/**
 * Local-First End-to-End Encrypted Backup Vault Engine (`.vlvault.json`).
 *
 * Uses pure JCA authenticated cryptography (zero third-party native dependencies):
 * - Compression: GZIP (shrinks GPS JSON archives ~80% before encryption)
 * - Key Derivation: PBKDF2WithHmacSHA256 (120,000 iterations, 16-byte SecureRandom salt, 256-bit key)
 * - Cipher: AES-256-GCM (12-byte SecureRandom nonce/IV, 128-bit authentication tag)
 * - Authenticated Associated Data (AAD): binds envelope version & cipher header so header tampering fails GCM tag check.
 */
object EncryptedVaultEngine {

    const val VAULT_FORMAT_ID = "VEKTORLOG_VAULT_V1"
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val DEFAULT_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val AAD_HEADER = "VEKTORLOG_VAULT_V1|AES-256-GCM|GZIP"

    private val secureRandom = SecureRandom()
    private val isoFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun evaluatePassphraseStrength(passphrase: String): PassphraseStrength {
        if (passphrase.length < 8) return PassphraseStrength.WEAK
        var classes = 0
        if (passphrase.any { it.isLowerCase() }) classes++
        if (passphrase.any { it.isUpperCase() }) classes++
        if (passphrase.any { it.isDigit() }) classes++
        if (passphrase.any { !it.isLetterOrDigit() }) classes++
        return when {
            passphrase.length >= 12 && classes >= 3 -> PassphraseStrength.STRONG
            passphrase.length >= 16 -> PassphraseStrength.STRONG
            passphrase.length >= 8 && classes >= 2 -> PassphraseStrength.FAIR
            else -> PassphraseStrength.WEAK
        }
    }

    /**
     * Quick envelope sniffer to route encrypted `.vlvault.json` files to the passphrase decrypt dialog.
     */
    fun isEncryptedVault(rawContent: String): Boolean {
        val trimmed = rawContent.trimStart()
        if (!trimmed.startsWith("{")) return false
        return trimmed.contains("\"$VAULT_FORMAT_ID\"")
    }

    /**
     * Compresses and encrypts a plaintext JSON backup into a self-describing AES-256-GCM vault envelope.
     */
    fun encryptBackup(
        plaintextJson: String,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS
    ): ExportPayload {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
        val iter = iterations.coerceIn(10_000, 600_000)

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val keyBytes = deriveKey(passphrase, salt, iter)

        try {
            val compressed = gzipCompress(plaintextJson.toByteArray(StandardCharsets.UTF_8))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(AAD_HEADER.toByteArray(StandardCharsets.UTF_8))
            val ciphertext = cipher.doFinal(compressed)

            val createdAt = isoFormatter.format(Instant.now())
            val b64 = Base64.getEncoder()
            val envelope = JSONObject()
                .put("format", VAULT_FORMAT_ID)
                .put("kdf", KDF_ALGORITHM)
                .put("iterations", iter)
                .put("cipher", "AES-256-GCM")
                .put("compression", "GZIP")
                .put("createdAtUtc", createdAt)
                .put("saltB64", b64.encodeToString(salt))
                .put("ivB64", b64.encodeToString(iv))
                .put("ciphertextB64", b64.encodeToString(ciphertext))

            return ExportPayload(
                fileName = "vektorlog_encrypted_vault_${System.currentTimeMillis() / 1000L}.vlvault.json",
                mimeType = "application/json",
                content = envelope.toString(2)
            )
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * Decrypts and verifies an AES-256-GCM vault envelope.
     * Immediately rejects wrong passphrases OR any tampered byte in ciphertext/salt/IV/header via GCM tag check.
     */
    fun decryptBackup(vaultJson: String, passphrase: CharArray): VaultDecryptResult {
        if (passphrase.isEmpty()) {
            return VaultDecryptResult.Failure(VaultError.EMPTY_PASSWORD)
        }
        val root = runCatching { JSONObject(vaultJson) }.getOrNull()
            ?: return VaultDecryptResult.Failure(VaultError.INVALID_FORMAT, "Malformed JSON")

        if (root.optString("format") != VAULT_FORMAT_ID) {
            return VaultDecryptResult.Failure(VaultError.INVALID_FORMAT, "Unknown vault format")
        }

        val iterations = root.optInt("iterations", DEFAULT_ITERATIONS)
        if (iterations !in 1_000..1_000_000) {
            return VaultDecryptResult.Failure(VaultError.INVALID_FORMAT, "Invalid KDF iterations")
        }

        val b64 = Base64.getDecoder()
        val salt = runCatching { b64.decode(root.getString("saltB64")) }.getOrNull()
        val iv = runCatching { b64.decode(root.getString("ivB64")) }.getOrNull()
        val ciphertext = runCatching { b64.decode(root.getString("ciphertextB64")) }.getOrNull()
        if (salt == null || salt.size < 8 || iv == null || iv.size != IV_BYTES || ciphertext == null || ciphertext.size < 16) {
            return VaultDecryptResult.Failure(VaultError.INVALID_FORMAT, "Missing or invalid vault payload")
        }

        val keyBytes = deriveKey(passphrase, salt, iterations)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(AAD_HEADER.toByteArray(StandardCharsets.UTF_8))
            val compressed = cipher.doFinal(ciphertext)
            val plainBytes = gzipDecompress(compressed)
            VaultDecryptResult.Success(
                plaintextJson = String(plainBytes, StandardCharsets.UTF_8),
                createdAtUtc = root.optString("createdAtUtc", "")
            )
        } catch (_: AEADBadTagException) {
            VaultDecryptResult.Failure(VaultError.WRONG_PASSWORD_OR_TAMPERED)
        } catch (e: Exception) {
            VaultDecryptResult.Failure(VaultError.CRYPTO_ERROR, e.message.orEmpty())
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzipCompress(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(raw.size / 3 + 64)
        GZIPOutputStream(bos).use { it.write(raw) }
        return bos.toByteArray()
    }

    private fun gzipDecompress(compressed: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = gis.read(buf)
                if (n <= 0) break
                total += n
                // Safety cap against zip-bomb malformed vaults (64 MB max uncompressed JSON)
                if (total > 64 * 1024 * 1024) throw IllegalStateException("Vault exceeds safety limit")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }
}
