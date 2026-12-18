package com.vektorlog.gps.domain

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class PinAttemptOutcome(
    val unlocked: Boolean,
    val failedAttempts: Int,
    val lockedUntilEpochMs: Long,
    val remainingCooldownSec: Int
)

/**
 * Local Salted PBKDF2-HMAC-SHA256 PIN App Lock Engine with constant-time verification,
 * exponential brute-force lockout protection, and background auto-lock timeout evaluation.
 * Never persists plaintext PINs anywhere on disk.
 */
object AppSecurityLockEngine {

    private const val KDF_ALG = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 100_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val MAX_ATTEMPTS_BEFORE_LOCKOUT = 5
    private const val MAX_COOLDOWN_MS = 300_000L
    private val secureRandom = SecureRandom()

    fun isValidPinFormat(pin: String): Boolean =
        pin.length in 4..8 && pin.all { it.isDigit() }

    /**
     * Produces a self-contained salted hash string: `pbkdf2_sha256$<iter>$<saltB64>$<hashB64>`.
     */
    fun hashPin(pin: String, iterations: Int = ITERATIONS): String {
        require(isValidPinFormat(pin)) { "PIN must be 4-8 digits" }
        val iter = iterations.coerceIn(10_000, 300_000)
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val digest = derive(pin.toCharArray(), salt, iter)
        val b64 = Base64.getEncoder()
        return "pbkdf2_sha256\$$iter\$${b64.encodeToString(salt)}\$${b64.encodeToString(digest)}"
    }

    /**
     * Constant-time PIN verification against a stored salted PBKDF2 record.
     */
    fun verifyPin(candidatePin: String, storedRecord: String): Boolean {
        if (candidatePin.isEmpty() || storedRecord.isBlank()) return false
        val parts = storedRecord.split('$')
        if (parts.size != 4 || parts[0] != "pbkdf2_sha256") return false
        val iter = parts[1].toIntOrNull() ?: return false
        if (iter !in 1_000..600_000) return false
        val b64 = Base64.getDecoder()
        val salt = runCatching { b64.decode(parts[2]) }.getOrNull() ?: return false
        val expectedHash = runCatching { b64.decode(parts[3]) }.getOrNull() ?: return false
        val actualHash = derive(candidatePin.toCharArray(), salt, iter)
        return try {
            MessageDigest.isEqual(actualHash, expectedHash)
        } finally {
            actualHash.fill(0)
        }
    }

    /**
     * Evaluates a PIN attempt with exponential brute-force cooldown after 5 consecutive failures
     * (5 fails -> 30s, 6 fails -> 60s, 7 fails -> 120s, 8+ fails -> 300s).
     */
    fun evaluatePinAttempt(
        candidatePin: String,
        storedRecord: String,
        priorFailedAttempts: Int,
        lockedUntilEpochMs: Long,
        nowMs: Long
    ): PinAttemptOutcome {
        val effectiveLockUntil = if (lockedUntilEpochMs > nowMs + MAX_COOLDOWN_MS) {
            nowMs + MAX_COOLDOWN_MS
        } else {
            lockedUntilEpochMs
        }
        if (effectiveLockUntil > nowMs) {
            val remSec = ((effectiveLockUntil - nowMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            return PinAttemptOutcome(
                unlocked = false,
                failedAttempts = priorFailedAttempts,
                lockedUntilEpochMs = effectiveLockUntil,
                remainingCooldownSec = remSec
            )
        }

        if (verifyPin(candidatePin, storedRecord)) {
            return PinAttemptOutcome(
                unlocked = true,
                failedAttempts = 0,
                lockedUntilEpochMs = 0L,
                remainingCooldownSec = 0
            )
        }

        val nextFails = priorFailedAttempts + 1
        val cooldownSec = when {
            nextFails < MAX_ATTEMPTS_BEFORE_LOCKOUT -> 0
            nextFails == MAX_ATTEMPTS_BEFORE_LOCKOUT -> 30
            nextFails == MAX_ATTEMPTS_BEFORE_LOCKOUT + 1 -> 60
            nextFails == MAX_ATTEMPTS_BEFORE_LOCKOUT + 2 -> 120
            else -> 300
        }
        val nextLockUntil = if (cooldownSec > 0) nowMs + cooldownSec * 1000L else 0L
        return PinAttemptOutcome(
            unlocked = false,
            failedAttempts = nextFails,
            lockedUntilEpochMs = nextLockUntil,
            remainingCooldownSec = cooldownSec
        )
    }

    /**
     * Resolves initial vault lock state during Activity creation (fail-closed on cold start,
     * OS process death, or missing state; preserves lock state across same-process config changes
     * like screen rotation so rotating the phone can NEVER bypass an active PIN lock).
     */
    fun resolveInitialLockState(
        appLockEnabled: Boolean,
        hasSavedInstanceState: Boolean,
        savedLockState: Boolean?,
        savedProcessToken: String?,
        currentProcessToken: String
    ): Boolean {
        if (!appLockEnabled) return false
        if (!hasSavedInstanceState) return true
        if (savedProcessToken.isNullOrBlank() || savedProcessToken != currentProcessToken) return true
        return savedLockState ?: true
    }

    /**
     * Returns true if the app should re-lock after returning from background.
     * Fails closed if clock moved backward while backgrounded.
     */
    fun shouldRelockAfterBackground(
        appLockEnabled: Boolean,
        hasConfiguredPin: Boolean,
        backgroundedAtMs: Long,
        resumedAtMs: Long,
        timeoutSeconds: Int
    ): Boolean {
        if (!appLockEnabled || !hasConfiguredPin) return false
        if (backgroundedAtMs <= 0L) return true
        if (resumedAtMs < backgroundedAtMs) return true
        val elapsedMs = resumedAtMs - backgroundedAtMs
        return elapsedMs >= timeoutSeconds.coerceAtLeast(0) * 1000L
    }

    private fun derive(chars: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_ALG).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
