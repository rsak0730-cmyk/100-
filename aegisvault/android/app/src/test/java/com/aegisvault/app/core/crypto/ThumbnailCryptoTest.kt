package com.aegisvault.app.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * B1 regression: thumbnails are AES-GCM-sealed at upload
 * ([ThumbnailFactory.encryptRaw] / `encryptedThumbnail`, keyed with the
 * payload aesKey), but the display path ran them through the AES-CTR
 * payload loader — CTR-decrypting GCM output garbles it, so grid covers
 * and notification artwork never rendered. The artwork cache now
 * downloads raw bytes and opens them with [ThumbnailFactory.decryptThumbnail];
 * these tests pin that round-trip and its fail-closed behaviour.
 */
class ThumbnailCryptoTest {

    private val key = ByteArray(32) { (it * 3 + 1).toByte() }
    private val plain = ByteArray(64) { (255 - it).toByte() }

    @Test
    fun gcmThumbnailRoundTrips() {
        val sealed = ThumbnailFactory.encryptRaw(plain, key)
        val opened = ThumbnailFactory.decryptThumbnail(key, sealed.ivHex, sealed.bytes)
        assertArrayEquals(plain, opened)
    }

    @Test
    fun wrongKeyFailsClosedToNull() {
        val sealed = ThumbnailFactory.encryptRaw(plain, key)
        val wrongKey = ByteArray(32) { 0x5A }
        assertNull(ThumbnailFactory.decryptThumbnail(wrongKey, sealed.ivHex, sealed.bytes))
    }

    @Test
    fun tamperedCiphertextFailsClosedToNull() {
        val sealed = ThumbnailFactory.encryptRaw(plain, key)
        val tampered = sealed.bytes.copyOf()
        tampered[0] = (tampered[0].toInt() xor 1).toByte()
        assertNull(ThumbnailFactory.decryptThumbnail(key, sealed.ivHex, tampered))
    }

    @Test
    fun malformedIvFailsClosedToNull() {
        val sealed = ThumbnailFactory.encryptRaw(plain, key)
        assertNull(ThumbnailFactory.decryptThumbnail(key, "not-hex", sealed.bytes))
        assertNull(ThumbnailFactory.decryptThumbnail(key, "", sealed.bytes))
    }
}
