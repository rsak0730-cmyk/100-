package com.aegisvault.app.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * B2 plumbing: split uploads link their parts with a `groupId` inside the
 * encrypted metadata blob. These pin the two compatibility directions — new
 * blobs carry the id, and blobs written before the field existed still
 * decode (to null) instead of breaking the vault listing.
 */
class MetadataCodecTest {

    private val key = ByteArray(32) { (it * 5 + 2).toByte() }
    private val codec = MetadataCodec(key)

    @Test
    fun groupIdRoundTripsThroughMetadata() {
        val meta = MetadataCodec.FileMetadata(
            name = "big.bin",
            plainSizeBytes = 42,
            groupId = "fixed-group-id",
        )

        val decoded = codec.decryptMetadata(codec.encryptMetadata(meta))

        assertEquals("big.bin", decoded?.name)
        assertEquals(42L, decoded?.plainSizeBytes)
        assertEquals("fixed-group-id", decoded?.groupId)
    }

    @Test
    fun legacyBlobWithoutGroupIdDecodesToNull() {
        // Hand-built with exactly the JSON shape older builds wrote (no
        // groupId key), sealed the same way encryptMetadata does.
        val json = """{"name":"legacy.bin","tags":[],"folderId":null,"plainSizeBytes":10,""" +
            """"integrityTagHex":null,"createdAtEpochMs":7,"artist":null,"album":null,""" +
            """"durationMs":0,"playlistId":null}"""
        val iv = VaultCryptoEngine.newGcmIv()
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(key, iv, json.toByteArray(Charsets.UTF_8))
        val wire = "v1:${VaultCryptoEngine.toBase64(iv).trimEnd('=')}:" +
            VaultCryptoEngine.toBase64(sealed).trimEnd('=')

        val decoded = codec.decryptMetadata(wire)

        assertEquals("legacy.bin", decoded?.name)
        assertNull(decoded?.groupId)
    }
}
