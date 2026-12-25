package com.aegisvault.app.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Seekable range encryption — the primitive resumable uploads encrypt with.
 * A range encrypted on its own must equal the same slice of the whole-file
 * ciphertext (the CTR counter for a byte offset is IV + offset/16), for
 * aligned and unaligned offsets alike, and ranges must round-trip.
 */
class AesCtrEngineRangeTest {

    private val key = ByteArray(32) { it.toByte() }
    private val iv = ByteArray(16) { (it * 3 + 1).toByte() }
    private val plain = ByteArray(1_000) { ((it * 7) % 251).toByte() }

    @Test
    fun encryptRangeMatchesWholeFileCiphertextSlices() {
        val whole = AesCtrEngine.encryptBytes(key, iv, plain)
        val source = ByteArraySource(plain)
        for (offset in listOf(0, 1, 15, 16, 17, 63, 64, 100, 500, 999)) {
            val len = minOf(37, plain.size - offset)
            val enc = AesCtrEngine.encryptRange(key, iv, source, offset.toLong(), len)
            assertArrayEquals("offset $offset", whole.copyOfRange(offset, offset + len), enc)
        }
    }

    @Test
    fun rangesRoundTripThroughDecryptRange() {
        val whole = AesCtrEngine.encryptBytes(key, iv, plain)
        val source = ByteArraySource(whole)
        for (offset in listOf(0, 3, 16, 31, 255, 992)) {
            val len = minOf(64, plain.size - offset)
            val dec = AesCtrEngine.decryptRange(key, iv, source, offset.toLong(), len)
            assertArrayEquals("offset $offset", plain.copyOfRange(offset, offset + len), dec)
        }
    }

    @Test
    fun encryptRangeAtEofIsEmpty() {
        val source = ByteArraySource(plain)
        val enc = AesCtrEngine.encryptRange(key, iv, source, plain.size.toLong(), 16)
        assertEquals(0, enc.size)
    }

    @Test
    fun chunkedEncryptionReassemblesTheWholeFile() {
        // The resumable client encrypts in independent 4 MiB chunks; simulate
        // with small chunks and reassemble in order.
        val source = ByteArraySource(plain)
        val reassembled = mutableListOf<Byte>()
        var offset = 0
        while (offset < plain.size) {
            val len = minOf(100, plain.size - offset)
            reassembled += AesCtrEngine.encryptRange(key, iv, source, offset.toLong(), len).toList()
            offset += len
        }
        assertArrayEquals(
            AesCtrEngine.encryptBytes(key, iv, plain),
            reassembled.toByteArray(),
        )
    }
}
