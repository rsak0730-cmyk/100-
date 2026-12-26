package com.aegisvault.app.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PIN verifier for the optional App Lock gate.
 *
 * App Lock is deliberately *separate* from both the Firebase credentials
 * and the vault master key: this record only proves "the person at the
 * keyboard typed the App Lock PIN". It wraps nothing, derives no vault
 * material, and forgetting it can never be recovered by regenerating any
 * key — the record is simply re-created after a vault-PIN unlock (see the
 * setup flow's manage mode).
 *
 * Storage format: "v1:<iterations>:<salt-b64>:<hash-b64>" where the hash
 * is PBKDF2WithHmacSHA256 (256-bit) over the PIN. The record itself lives
 * in SecureSettings (EncryptedSharedPreferences, Android Keystore-backed
 * at rest). Plaintext PINs are never stored or logged.
 */
object AppLockVerifier {

    /** Matches the vault PIN rule so both PINs behave the same at the keyboard. */
    const val MIN_PIN_LENGTH = 6
    const val MAX_PIN_LENGTH = 12

    /** PBKDF2 cost. ~100k HMAC-SHA256 rounds is well under a second on a Galaxy A14. */
    const val ITERATIONS = 100_000

    private const val VERSION = "v1"
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    /** Digits only, 6-12 characters — same shape as the vault PIN. */
    fun isValidPinFormat(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }

    /** Builds a fresh verifier record with a new random salt. */
    fun newRecord(pin: String, salt: ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }): String {
        val hash = pbkdf2(pin, salt, ITERATIONS)
        val encoder = Base64.getEncoder()
        return listOf(VERSION, ITERATIONS.toString(), encoder.encodeToString(salt), encoder.encodeToString(hash))
            .joinToString(":")
    }

    /** Constant-time verification; malformed records simply fail. */
    fun verify(pin: String, record: String): Boolean {
        val parts = record.split(":")
        if (parts.size != 4 || parts[0] != VERSION) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        if (iterations <= 0) return false
        val salt = runCatching { Base64.getDecoder().decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { Base64.getDecoder().decode(parts[3]) }.getOrNull() ?: return false
        if (expected.isEmpty()) return false
        val actual = pbkdf2(pin, salt, iterations)
        return MessageDigest.isEqual(expected, actual)
    }

    /**
     * Lockout backoff after consecutive failures: none for the first four,
     * then 30s doubling on each further failure, capped at 15 minutes.
     * Pure and unit-tested; callers persist the resulting deadline.
     */
    fun backoffMs(failureCount: Int): Long {
        if (failureCount < 5) return 0L
        val doublings = (failureCount - 5).coerceAtMost(5)
        return minOf(30_000L * (1L shl doublings), 900_000L)
    }

    /** Maps a stored timeout choice (seconds; -1 = never) to an auto-lock grace. */
    fun timeoutSecondsToGraceMs(seconds: Int): Long = when {
        seconds < 0 -> Long.MAX_VALUE / 2
        else -> seconds * 1000L
    }

    private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }
}
