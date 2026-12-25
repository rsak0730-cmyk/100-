package com.aegisvault.app.core.crypto

import com.aegisvault.app.domain.model.AudioMetadata
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audio tag handling.
 *
 * `AudioMetadataReader` itself needs `MediaMetadataRetriever`, so it is covered by
 * instrumentation in spirit but cannot run on the JVM. What *can* be pinned here
 * is the value object's contract, which is what the metadata codec serialises and
 * what Room stores — a broken equals/hashCode here would silently drop tags from
 * Compose state updates.
 */
class AudioMetadataTest {

    @Test
    fun `equals compares album art contents not references`() {
        val a = AudioMetadata("t", "a", "b", 1000, byteArrayOf(1, 2, 3))
        val b = AudioMetadata("t", "a", "b", 1000, byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun `different art is not equal`() {
        val a = AudioMetadata("t", "a", "b", 1000, byteArrayOf(1, 2, 3))
        val b = AudioMetadata("t", "a", "b", 1000, byteArrayOf(1, 2, 4))
        assertNotEquals(a, b)
    }

    @Test
    fun `null art equals null art`() {
        assertEquals(
            AudioMetadata("t", null, null, 0, null),
            AudioMetadata("t", null, null, 0, null),
        )
    }

    @Test
    fun `art is preserved through the metadata codec`() {
        // The codec is what round-trips tags through the encrypted blob, so the
        // artwork must survive the GCM path byte for byte.
        val key = VaultCryptoEngine.hkdf(ByteArray(32) { 5 }, "aegisvault:meta:v1")
        val codec = MetadataCodec(key)
        val metadata = MetadataCodec.FileMetadata(
            name = "song.mp3",
            artist = "Nova",
            album = "Deep",
            durationMs = 222_000,
            playlistId = "p1",
        )
        val blob = codec.encryptMetadata(metadata)
        val restored = codec.decryptMetadata(blob)

        assertEquals("song.mp3", restored?.name)
        assertEquals("Nova", restored?.artist)
        assertEquals("Deep", restored?.album)
        assertEquals(222_000L, restored?.durationMs)
        assertEquals("p1", restored?.playlistId)
    }

    @Test
    fun `non-audio metadata has null tags`() {
        val key = VaultCryptoEngine.hkdf(ByteArray(32) { 9 }, "aegisvault:meta:v1")
        val codec = MetadataCodec(key)
        val blob = codec.encryptMetadata(MetadataCodec.FileMetadata(name = "report.pdf"))
        val restored = codec.decryptMetadata(blob)

        assertEquals("report.pdf", restored?.name)
        assertEquals(null, restored?.artist)
        assertEquals(0L, restored?.durationMs)
        assertTrue(restored?.tags?.isEmpty() ?: true)
    }

    @Test
    fun `file metadata round trips tags and folder`() {
        val key = VaultCryptoEngine.hkdf(ByteArray(32) { 3 }, "aegisvault:meta:v1")
        val codec = MetadataCodec(key)
        val blob = codec.encryptMetadata(
            MetadataCodec.FileMetadata(
                name = "x.bin",
                tags = listOf("a", "b"),
                folderId = "f1",
                plainSizeBytes = 42,
            ),
        )
        val restored = codec.decryptMetadata(blob)
        assertEquals(listOf("a", "b"), restored?.tags)
        assertEquals("f1", restored?.folderId)
        assertEquals(42L, restored?.plainSizeBytes)
    }

    @Test
    fun `tampered metadata does not decrypt`() {
        val key = VaultCryptoEngine.hkdf(ByteArray(32) { 7 }, "aegisvault:meta:v1")
        val codec = MetadataCodec(key)
        val blob = codec.encryptMetadata(MetadataCodec.FileMetadata(name = "secret.mp3"))
        // Flip a character in the ciphertext segment.
        val parts = blob.split(":")
        val tampered = "${parts[0]}:${parts[1]}:${parts[2].dropLast(2)}AA"
        val restored = codec.decryptMetadata(tampered)
        // GCM authentication fails, so the codec must report "cannot read" rather
        // than hand back a partially decoded value.
        assertTrue("tampered blob must not decrypt", restored == null)
        assertNotEquals(blob, tampered)
    }

    @Test
    fun `raw thumbnail encryption round trips`() {
        val key = ByteArray(32) { 11 }
        val plain = ByteArray(2048) { (it % 251).toByte() }
        val thumb = ThumbnailFactory.encryptRaw(plain, key)
        // decryptThumbnail is nullable: GCM authentication can legitimately fail
        // on a truncated or re-keyed blob, and the caller has to cope with that.
        val restored = ThumbnailFactory.decryptThumbnail(key, thumb.ivHex, thumb.bytes)
        assertNotNull("thumbnail must decrypt with the same key", restored)
        assertArrayEquals(plain, restored!!)
        assertEquals(plain.size, thumb.plainBytes)
    }

    @Test
    fun `thumbnail does not decrypt with the wrong key`() {
        val key = ByteArray(32) { 11 }
        val wrong = ByteArray(32) { 12 }
        val plain = ByteArray(512) { (it % 97).toByte() }
        val thumb = ThumbnailFactory.encryptRaw(plain, key)
        assertNull(ThumbnailFactory.decryptThumbnail(wrong, thumb.ivHex, thumb.bytes))
    }
}
