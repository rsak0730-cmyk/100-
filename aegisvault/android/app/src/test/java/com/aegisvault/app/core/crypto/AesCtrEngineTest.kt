package com.aegisvault.app.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * Pure-JVM tests for the seekable AES-256-CTR engine.
 *
 * The range-decryption tests are the important ones: the video player depends
 * on decrypting an arbitrary `[offset, length)` slice without reading earlier
 * bytes, so any counter-alignment regression here breaks seeking.
 */
class AesCtrEngineTest {

    private val random = SecureRandom()

    private fun key(): ByteArray = ByteArray(32).also(random::nextBytes)
    private fun iv(): ByteArray = ByteArray(16).also(random::nextBytes)
    private fun plaintext(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    @Test
    fun `stream encrypt then decrypt round trips`() {
        val key = key()
        val iv = iv()
        val plain = plaintext(100_000)
        val cipherOut = ByteArrayOutputStream()
        AesCtrEngine.encrypt(key, iv, ByteArrayInputStream(plain), cipherOut)
        val cipher = cipherOut.toByteArray()

        assertEquals("CTR must not change length", plain.size, cipher.size)
        assertFalse("ciphertext must differ from plaintext", plain.contentEquals(cipher))

        val plainOut = ByteArrayOutputStream()
        AesCtrEngine.decrypt(key, iv, ByteArrayInputStream(cipher), plainOut)
        assertArrayEquals(plain, plainOut.toByteArray())
    }

    @Test
    fun `encryptBytes decryptBytes round trip`() {
        val key = key()
        val iv = iv()
        val plain = plaintext(5000)
        val cipher = AesCtrEngine.encryptBytes(key, iv, plain)
        assertArrayEquals(plain, AesCtrEngine.decryptBytes(key, iv, cipher))
    }

    @Test
    fun `decryptRange matches the full decryption for aligned offsets`() {
        val key = key()
        val iv = iv()
        val plain = plaintext(64 * 1024)
        val cipher = AesCtrEngine.encryptBytes(key, iv, plain)
        val source = ByteSource.of(cipher)

        for (offset in longArrayOf(0, 16, 4096, 32768)) {
            val length = 4096
            val slice = AesCtrEngine.decryptRange(key, iv, source, offset, length)
            assertArrayEquals(
                "aligned offset=$offset",
                plain.copyOfRange(offset.toInt(), offset.toInt() + length),
                slice,
            )
        }
    }

    @Test
    fun `decryptRange handles misaligned offsets and lengths`() {
        val key = key()
        val iv = iv()
        val plain = plaintext(20_000)
        val cipher = AesCtrEngine.encryptBytes(key, iv, plain)
        val source = ByteSource.of(cipher)

        val cases = listOf(
            0 to 1,
            1 to 15,
            15 to 2,
            17 to 1,
            123 to 4097,
            4095 to 3,
            9999 to 1001,
        )
        for ((offset, length) in cases) {
            val slice = AesCtrEngine.decryptRange(key, iv, source, offset.toLong(), length)
            assertArrayEquals(
                "offset=$offset length=$length",
                plain.copyOfRange(offset, offset + length),
                slice,
            )
        }
    }

    @Test
    fun `decryptRange clamps at end of file`() {
        val key = key()
        val iv = iv()
        val plain = plaintext(1000)
        val cipher = AesCtrEngine.encryptBytes(key, iv, plain)
        val source = ByteSource.of(cipher)

        // Ask for 500 bytes starting 800: only 200 exist.
        val slice = AesCtrEngine.decryptRange(key, iv, source, 800, 500)
        assertArrayEquals(plain.copyOfRange(800, 1000), slice)

        // Beyond EOF yields nothing.
        assertTrue(AesCtrEngine.decryptRange(key, iv, source, 5000, 10).isEmpty())
        assertTrue(AesCtrEngine.decryptRange(key, iv, source, 0, 0).isEmpty())
    }

    @Test
    fun `ivForBlock adds the block index to the 128 bit counter`() {
        val base = ByteArray(16) { 0 }
        val result = AesCtrEngine.ivForBlock(base, 1)
        assertEquals(1, result[15].toInt())

        val withLow = ByteArray(16) { 0 }.also { it[15] = 0xFF.toByte() }
        val carried = AesCtrEngine.ivForBlock(withLow, 1)
        assertEquals(0, carried[15].toInt())
        assertEquals(1, carried[14].toInt())

        val far = AesCtrEngine.ivForBlock(base, 0x0100)
        assertEquals(1, far[14].toInt())
        assertEquals(0, far[15].toInt())

        assertArrayEquals(base, AesCtrEngine.ivForBlock(base, 0))
    }

    @Test
    fun `range decryption of a shifted slice equals direct decryption`() {
        // Guards the exact arithmetic used by the HTTP-range player.
        val key = key()
        val iv = iv()
        val plain = plaintext(8192)
        val cipher = AesCtrEngine.encryptBytes(key, iv, plain)

        // Emulate the server answering `bytes=3001-4000`.
        val start = 3001L
        val end = 4000L
        val httpSlice = cipher.copyOfRange(start.toInt(), end.toInt() + 1)
        val decrypted = AesCtrEngine.decryptRange(
            key,
            iv,
            ByteSource.of(httpSlice),
            offset = 0,
            length = httpSlice.size,
        )
        // A slice starting at a non-block boundary is NOT directly decryptable
        // at offset 0; the player therefore aligns its requests. This test
        // documents that the aligned path is the supported one.
        val alignedStart = (start / 16) * 16
        val alignedSlice = cipher.copyOfRange(alignedStart.toInt(), end.toInt() + 1)
        val alignedPlain = AesCtrEngine.decryptRange(
            key,
            iv,
            ByteSource.of(alignedSlice),
            offset = 0,
            length = alignedSlice.size,
        )
        assertArrayEquals(
            plain.copyOfRange(alignedStart.toInt(), end.toInt() + 1),
            alignedPlain,
        )
        assertFalse(
            "an unaligned slice must not accidentally decrypt correctly",
            plain.copyOfRange(start.toInt(), end.toInt() + 1).contentEquals(decrypted),
        )
    }
}
