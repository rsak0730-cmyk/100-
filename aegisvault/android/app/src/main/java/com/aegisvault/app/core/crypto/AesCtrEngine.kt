package com.aegisvault.app.core.crypto

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-CTR engine with *seekable* decryption.
 *
 * Why CTR for payloads instead of GCM?
 *  - GCM is authenticated but not seekable: verifying a tag needs the whole
 *    message, so byte-range video playback would require downloading everything.
 *  - CTR is symmetric, parallelisable and lets us decrypt `[offset, offset+n)`
 *    by jumping straight to counter block `offset / 16`.
 *
 * Integrity of payloads is provided by a per-file HMAC-SHA256 (see
 * [VaultCryptoEngine]) that the client verifies when exporting or playing back.
 *
 * Counter semantics (validated against OpenSSL/NIST SP 800-38A):
 *  - The 128-bit IV is treated as a big-endian counter.
 *  - The keystream for block `i` is `AES-256-ECB(IV + i)`.
 *  - Therefore decryption from an aligned block start only needs IV+i.
 */
object AesCtrEngine {

    const val BLOCK_SIZE = 16
    const val DEFAULT_BUFFER = 64 * 1024

    private val secureRandom = SecureRandom()

    fun newIv(): ByteArray = ByteArray(BLOCK_SIZE).also(secureRandom::nextBytes)

    private fun keySpec(key: ByteArray): SecretKeySpec {
        require(key.size == 32) { "AES-256 requires a 32-byte key, got ${key.size}" }
        return SecretKeySpec(key, "AES")
    }

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray): Cipher {
        require(iv.size == BLOCK_SIZE) { "AES-CTR IV must be 16 bytes, got ${iv.size}" }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(mode, keySpec(key), IvParameterSpec(iv))
        return cipher
    }

    /** Encrypts [input] into [output]; returns the number of bytes processed. */
    fun encrypt(
        key: ByteArray,
        iv: ByteArray,
        input: InputStream,
        output: OutputStream,
        bufferSize: Int = DEFAULT_BUFFER,
    ): Long = pump(cipher(Cipher.ENCRYPT_MODE, key, iv), input, output, bufferSize)

    /** Decrypts a whole stream (CTR is symmetric). */
    fun decrypt(
        key: ByteArray,
        iv: ByteArray,
        input: InputStream,
        output: OutputStream,
        bufferSize: Int = DEFAULT_BUFFER,
    ): Long = pump(cipher(Cipher.DECRYPT_MODE, key, iv), input, output, bufferSize)

    /** Encrypts a `[offset, offset + length)` slice of [source] (random access). */
    fun encryptRange(
        key: ByteArray,
        iv: ByteArray,
        source: ByteSource,
        offset: Long,
        length: Int,
    ): ByteArray = cryptRange(Cipher.ENCRYPT_MODE, key, iv, source, offset, length)

    /** Decrypts a `[offset, offset + length)` slice of [source] (random access). */
    fun decryptRange(
        key: ByteArray,
        iv: ByteArray,
        source: ByteSource,
        offset: Long,
        length: Int,
    ): ByteArray = cryptRange(Cipher.DECRYPT_MODE, key, iv, source, offset, length)

    private fun cryptRange(
        mode: Int,
        key: ByteArray,
        iv: ByteArray,
        source: ByteSource,
        offset: Long,
        length: Int,
    ): ByteArray {
        require(offset >= 0) { "offset must be >= 0, got $offset" }
        require(length >= 0) { "length must be >= 0, got $length" }
        if (length == 0) return ByteArray(0)
        if (offset >= source.size) return ByteArray(0)

        val blockIndex = offset / BLOCK_SIZE
        val inBlockSkip = (offset % BLOCK_SIZE).toInt()
        val alignedStart = blockIndex * BLOCK_SIZE

        // Never read past EOF: ciphers keep working on short input.
        val available = (source.size - alignedStart).coerceAtMost((inBlockSkip + length).toLong()).toInt()
        if (available <= inBlockSkip) return ByteArray(0)
        val wanted = available - inBlockSkip

        val cipher = cipher(mode, key, ivForBlock(iv, blockIndex))

        var plain = ByteArray(0)
        val buffer = ByteArray(DEFAULT_BUFFER)
        var produced = 0
        var position = alignedStart
        while (produced < available) {
            val want = minOf(buffer.size, available - produced)
            val read = source.readAt(position, buffer, 0, want)
            if (read <= 0) break
            val out = cipher.update(buffer, 0, read) ?: continue
            if (out.isEmpty()) continue
            plain = plain + out
            produced += read
            position += read
        }
        if (produced == available) {
            val tail = cipher.doFinal()
            if (tail != null && tail.isNotEmpty()) plain = plain + tail
        }
        if (plain.size <= inBlockSkip) return ByteArray(0)
        val end = minOf(plain.size, inBlockSkip + wanted)
        return plain.copyOfRange(inBlockSkip, end)
    }

    /** Encrypts an in-memory array (thumbnails, small payloads). */
    fun encryptBytes(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(plaintext)

    /** Decrypts an in-memory array. */
    fun decryptBytes(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, iv).doFinal(ciphertext)

    fun encryptFile(key: ByteArray, iv: ByteArray, source: File, target: File): Long =
        source.inputStream().use { input -> target.outputStream().use { output -> encrypt(key, iv, input, output) } }

    fun decryptFile(key: ByteArray, iv: ByteArray, source: File, target: File): Long =
        source.inputStream().use { input -> target.outputStream().use { output -> decrypt(key, iv, input, output) } }

    /**
     * Returns a copy of [iv] whose 128-bit big-endian value is `IV + blockIndex`.
     *
     * For any realistic file (below 2^60 blocks = 16 exabytes) the addition
     * only touches the low 8 bytes, matching the behaviour of every JCE
     * provider (Conscrypt/BouncyCastle) which treats the whole IV as a counter.
     */
    fun ivForBlock(iv: ByteArray, blockIndex: Long): ByteArray {
        require(iv.size == BLOCK_SIZE) { "IV must be 16 bytes" }
        if (blockIndex == 0L) return iv.copyOf()
        val counter = iv.copyOf()
        var carry = blockIndex
        var index = BLOCK_SIZE - 1
        while (index >= 0 && carry != 0L) {
            val sum = (counter[index].toInt() and 0xFF) + (carry and 0xFF).toInt()
            counter[index] = (sum and 0xFF).toByte()
            carry = (carry ushr 8) + (sum ushr 8)
            index--
        }
        return counter
    }

    private fun pump(
        cipher: Cipher,
        input: InputStream,
        output: OutputStream,
        bufferSize: Int,
    ): Long {
        val buffer = ByteArray(bufferSize)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            val out = cipher.update(buffer, 0, read) ?: continue
            if (out.isEmpty()) continue
            output.write(out)
            total += read
        }
        val tail = cipher.doFinal() ?: ByteArray(0)
        if (tail.isNotEmpty()) output.write(tail)
        output.flush()
        return total
    }
}
