package com.aegisvault.app.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.io.ByteArrayOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Key hierarchy for the vault.
 *
 * ```
 * master PIN ──PBKDF2-HMAC-SHA256(salt, 210_000)──▶ keyEncryptionKey (32 B)
 *                                                       │
 *                          random vaultKey (32 B) ──AES-GCM──▶ wrapped key blob
 *                                                       │
 *                                     vaultKey ──HKDF──▶ aesKey (32 B)
 *                                                        └▶ macKey (32 B)
 * ```
 *
 * Only the wrapped `vaultKey` and the salt are persisted (EncryptedSharedPreferences
 * backed by the Android Keystore). Changing the PIN re-wraps the vault key, so
 * existing files stay readable.
 */
object VaultCryptoEngine {

    const val PBKDF2_ITERATIONS = 210_000
    const val SALT_BYTES = 16
    const val KEY_BYTES = 32
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BITS = 128

    private val secureRandom = SecureRandom()
    private const val HMAC_SHA256 = "HmacSHA256"

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
    fun newVaultKey(): ByteArray = ByteArray(KEY_BYTES).also(secureRandom::nextBytes)
    fun newGcmIv(): ByteArray = ByteArray(GCM_IV_BYTES).also(secureRandom::nextBytes)

    /**
     * PBKDF2WithHmacSHA256 as shipped by the platform.
     * 210k iterations keeps a 6-digit PIN expensive to brute force while
     * staying under ~1.5 s on a mid-range device.
     */
    fun deriveKeyFromPin(pin: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        require(pin.size >= 6) { "PIN must be at least 6 digits" }
        require(salt.size >= SALT_BYTES) { "Salt must be at least $SALT_BYTES bytes" }
        val spec = javax.crypto.spec.PBEKeySpec(pin, salt, iterations, KEY_BYTES * 8)
        return try {
            javax.crypto.SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** HKDF-SHA256 (RFC 5869) used to split the vault key into purpose keys. */
    fun hkdf(
        vaultKey: ByteArray,
        info: String,
        length: Int = KEY_BYTES,
        salt: ByteArray = ByteArray(0),
    ): ByteArray {
        // RFC 5869: when no salt is supplied, a zero-filled string of HashLen
        // bytes is used as the HMAC key. This is not cosmetic — Mac.init rejects
        // a zero-length key outright, so an empty default made every
        // purpose-key derivation throw "Empty key".
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmac(effectiveSalt, vaultKey)
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        val okm = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val input = previous + infoBytes + byteArrayOf(counter.toByte())
            previous = hmac(prk, input)
            val take = minOf(previous.size, length - offset)
            System.arraycopy(previous, 0, okm, offset, take)
            offset += take
            counter++
        }
        return okm
    }

    fun aesKey(vaultKey: ByteArray): ByteArray = hkdf(vaultKey, "aegisvault:aes:v1")
    fun macKey(vaultKey: ByteArray): ByteArray = hkdf(vaultKey, "aegisvault:mac:v1")

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(key, HMAC_SHA256))
        return mac.doFinal(data)
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** HMAC tag over ciphertext; stored in metadata, verified on export. */
    fun integrityTag(macKey: ByteArray, ciphertextDigest: ByteArray): ByteArray =
        hmac(macKey, ciphertextDigest)

    // ------------------------------------------------------------------
    // AES-GCM helpers (used for the filename/tags JSON and for wrapping keys)
    // ------------------------------------------------------------------

    /**
     * Self-contained GCM blob: `iv || ciphertext || tag`.
     *
     * The IV is prepended here because [aesGcmDecrypt] reads it back off the
     * front of the blob. [aesGcmEncryptWithIv] deliberately does *not* embed the
     * IV — uploads store `thumb_iv_hex` as a separate column — so delegating
     * without prepending produced a blob with no IV, and every decrypt then
     * used the first 12 bytes of ciphertext as the IV and failed the tag check.
     */
    fun aesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        val iv = newGcmIv()
        return iv + aesGcmEncryptWithIv(key, iv, plaintext, aad)
    }

    /**
     * GCM with an externally managed IV. The backend stores `thumb_iv_hex`
     * separately (24 hex chars = 12 bytes), so the IV must not be embedded in
     * the ciphertext blob for uploads.
     */
    fun aesGcmEncryptWithIv(
        key: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        require(iv.size == GCM_IV_BYTES) { "GCM IV must be $GCM_IV_BYTES bytes" }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        if (aad != null) cipher.updateAAD(aad)
        // ciphertext || tag (the JCE appends the 16-byte tag)
        return cipher.doFinal(plaintext)
    }

    fun aesGcmDecryptWithIv(
        key: ByteArray,
        iv: ByteArray,
        blob: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        require(iv.size == GCM_IV_BYTES) { "GCM IV must be $GCM_IV_BYTES bytes" }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(blob)
    }

    fun aesGcmDecrypt(key: ByteArray, blob: ByteArray, aad: ByteArray? = null): ByteArray {
        require(blob.size >= GCM_IV_BYTES + GCM_TAG_BITS / 8) { "GCM blob too short" }
        val iv = blob.copyOfRange(0, GCM_IV_BYTES)
        val body = blob.copyOfRange(GCM_IV_BYTES, blob.size)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(body)
    }

    /** Wraps the vault key with the PIN-derived key. */
    /**
     * Wraps the vault key with a PIN-derived key.
     *
     * No AAD: [aesGcmEncrypt] returns `iv || ciphertext || tag`, and
     * [unwrapVaultKey] recovers the IV from the front of that blob. GCM binds
     * the AAD into the tag without storing it, so passing AAD here and reading
     * the IV positionally there would authenticate against a value the decrypt
     * side never supplies — producing a guaranteed Tag mismatch.
     */
    fun wrapVaultKey(pin: CharArray, salt: ByteArray, vaultKey: ByteArray): ByteArray {
        val kek = deriveKeyFromPin(pin, salt)
        return try {
            aesGcmEncrypt(kek, vaultKey)
        } finally {
            kek.fill(0)
        }
    }

    /** Unwraps the vault key; throws [javax.crypto.AEADBadTagException] on a wrong PIN. */
    fun unwrapVaultKey(pin: CharArray, salt: ByteArray, wrapped: ByteArray): ByteArray {
        val kek = deriveKeyFromPin(pin, salt)
        return try {
            aesGcmDecrypt(kek, wrapped)
        } finally {
            kek.fill(0)
        }
    }

    // ------------------------------------------------------------------
    // Encoding helpers shared with the backend contract
    // ------------------------------------------------------------------

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xFF
            out[i * 2] = digits[value ushr 4]
            out[i * 2 + 1] = digits[value and 0x0F]
        }
        return String(out)
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Hex string must have an even length" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private const val B64_URL =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /**
     * URL-safe base64 without padding.
     *
     * Deliberately hand-rolled instead of `android.util.Base64`: that class is a
     * stub on the JVM, so any code path touching it throws
     * `NullPointerException: encodeToString(...) must not be null` in unit tests.
     * These encoders sit on the hot path for every filename and every thumbnail,
     * which made the entire metadata layer untestable off-device.
     */
    fun toBase64(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64_URL[(triple ushr 18) and 0x3F])
            out.append(B64_URL[(triple ushr 12) and 0x3F])
            if (i + 1 < bytes.size) out.append(B64_URL[(triple ushr 6) and 0x3F])
            if (i + 2 < bytes.size) out.append(B64_URL[triple and 0x3F])
            i += 3
        }
        return out.toString()
    }

    /**
     * Decodes URL-safe base64 with or without `=` padding. Standard-alphabet
     * input is also accepted so hand-created test vectors keep working.
     */
    fun fromBase64(value: String): ByteArray {
        val cleaned = value.trim()
            .replace('-', '+')
            .replace('_', '/')
            .trimEnd('=')
        if (cleaned.isEmpty()) return ByteArray(0)
        require(cleaned.length % 4 != 1) { "Invalid base64 length: ${cleaned.length}" }

        val out = ByteArrayOutputStream(cleaned.length / 4 * 3 + 2)
        var buffer = 0
        var bits = 0
        for (ch in cleaned) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> throw IllegalArgumentException("Invalid base64 character: $ch")
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /**
     * `encrypted_name` wire format used by the backend: `v1:<iv-b64>:<ct-b64>`.
     * The server treats this as an opaque string (max 4096 chars).
     */
    fun encodeEncryptedName(blob: ByteArray): String {
        val iv = blob.copyOfRange(0, GCM_IV_BYTES)
        val body = blob.copyOfRange(GCM_IV_BYTES, blob.size)
        return "v1:${toBase64(iv)}:${toBase64(body)}"
    }

    fun decodeEncryptedName(value: String): ByteArray {
        val parts = value.split(":")
        require(parts.size == 3 && parts[0] == "v1") { "Unsupported encrypted_name format" }
        return fromBase64(parts[1]) + fromBase64(parts[2])
    }
}
