package com.aegisvault.app.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Key-derivation and metadata-encoding tests.
 *
 * Note: android.util.Base64 is not available on the JVM test classpath, so the
 * tests stick to the hex helpers and GCM primitives that are pure JCA.
 */
class VaultCryptoEngineTest {

    // NOTE: wrapVaultKey/unwrapVaultKey use the production 210k iteration
    // count. The two tests below therefore cost ~1-2 s on CI; everything else
    // pins `iterations = 1000` to stay instant.

    @Test
    fun `pbkdf2 is deterministic for the same pin and salt`() {
        val salt = ByteArray(16) { 7 }
        val a = VaultCryptoEngine.deriveKeyFromPin("123456".toCharArray(), salt, 1000)
        val b = VaultCryptoEngine.deriveKeyFromPin("123456".toCharArray(), salt, 1000)
        assertArrayEquals(a, b)
        assertEquals(32, a.size)
    }

    @Test
    fun `pbkdf2 differs for different pins and salts`() {
        val salt = ByteArray(16) { 3 }
        val a = VaultCryptoEngine.deriveKeyFromPin("123456".toCharArray(), salt, 1000)
        val b = VaultCryptoEngine.deriveKeyFromPin("654321".toCharArray(), salt, 1000)
        assertNotEquals(a.toList(), b.toList())

        val otherSalt = ByteArray(16) { 4 }
        val c = VaultCryptoEngine.deriveKeyFromPin("123456".toCharArray(), otherSalt, 1000)
        assertNotEquals(a.toList(), c.toList())
    }

    @Test
    fun `hkdf separates purposes`() {
        val vaultKey = ByteArray(32) { 9 }
        val aes = VaultCryptoEngine.aesKey(vaultKey)
        val mac = VaultCryptoEngine.macKey(vaultKey)
        assertEquals(32, aes.size)
        assertEquals(32, mac.size)
        assertNotEquals(aes.toList(), mac.toList())
    }

    @Test
    fun `gcm wrap and unwrap round trip`() {
        val pin = "123456".toCharArray()
        val salt = VaultCryptoEngine.newSalt()
        val vaultKey = VaultCryptoEngine.newVaultKey()
        val wrapped = VaultCryptoEngine.wrapVaultKey(pin, salt, vaultKey)
        val unwrapped = VaultCryptoEngine.unwrapVaultKey(pin, salt, wrapped)
        assertArrayEquals(vaultKey, unwrapped)
    }

    @Test
    fun `wrong pin fails to unwrap`() {
        val salt = VaultCryptoEngine.newSalt()
        val vaultKey = VaultCryptoEngine.newVaultKey()
        val wrapped = VaultCryptoEngine.wrapVaultKey("111111".toCharArray(), salt, vaultKey)
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            VaultCryptoEngine.unwrapVaultKey("222222".toCharArray(), salt, wrapped)
        }
    }

    @Test
    fun `gcm with explicit iv round trips and rejects tampering`() {
        val key = ByteArray(32) { 5 }
        val iv = VaultCryptoEngine.newGcmIv()
        val plain = "filename.mp4".toByteArray()
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(key, iv, plain)
        assertArrayEquals(plain, VaultCryptoEngine.aesGcmDecryptWithIv(key, iv, sealed))

        sealed[0] = (sealed[0] + 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            VaultCryptoEngine.aesGcmDecryptWithIv(key, iv, sealed)
        }
    }

    @Test
    fun `hex helpers round trip`() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x7f, -1, -128)
        val hex = VaultCryptoEngine.toHex(bytes)
        assertEquals("000f7fff80", hex)
        assertArrayEquals(bytes, VaultCryptoEngine.fromHex(hex))
    }

    @Test
    fun `integrity tag is stable and keyed`() {
        val macKey = VaultCryptoEngine.macKey(ByteArray(32) { 1 })
        val digest = VaultCryptoEngine.sha256("payload".toByteArray())
        val tagA = VaultCryptoEngine.integrityTag(macKey, digest)
        val tagB = VaultCryptoEngine.integrityTag(macKey, digest)
        assertArrayEquals(tagA, tagB)

        val otherKey = VaultCryptoEngine.macKey(ByteArray(32) { 2 })
        assertNotEquals(
            tagA.toList(),
            VaultCryptoEngine.integrityTag(otherKey, digest).toList(),
        )
        assertTrue(tagA.isNotEmpty())
    }
}
