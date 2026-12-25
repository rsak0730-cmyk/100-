package com.aegisvault.app.core.security

import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.MetadataCodec
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

/**
 * JVM tests for the encrypted master-key backup envelope ([MasterKeyBackup]).
 *
 * These cover the reinstall-recovery contract without a device: the envelope
 * preserves the ORIGINAL master key across an uninstall, password changes
 * re-wrap without losing the recovery path, wrong secrets fail closed, and
 * files sealed under the original key decrypt again after "restore".
 *
 * Argon2id runs for real (BouncyCastle is pure JVM); all but one test use toy
 * cost parameters so the suite stays fast.
 */
class MasterKeyBackupTest {

    private val fast = MasterKeyBackup.Params(memoryKiB = 256, iterations = 1, parallelism = 1)

    private fun masterKey() = ByteArray(32) { (it * 7 + 3).toByte() }
    private fun otherKey() = ByteArray(32) { (255 - it).toByte() }

    private fun assertUnwrapFails(block: () -> Unit) {
        try {
            block()
            fail("expected authentication failure")
        } catch (expected: AEADBadTagException) {
            // GCM tag mismatch: exactly the fail-closed behaviour we want.
        }
    }

    // ------------------------------------------------------------- round trips

    @Test
    fun passwordWrapRoundTripsOriginalKey() {
        val key = masterKey()
        val envelope = MasterKeyBackup.createEnvelope(key, "246810".toCharArray(), null, fast)

        assertTrue(MasterKeyBackup.hasPasswordWrap(envelope))
        assertEquals(MasterKeyBackup.keyId(key), MasterKeyBackup.parseKeyId(envelope))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(envelope, "246810".toCharArray()))
    }

    @Test
    fun recoveryWrapRoundTripsOriginalKey() {
        val key = masterKey()
        val (raw, text) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(key, null, raw, fast)

        assertFalse(MasterKeyBackup.hasPasswordWrap(envelope))
        val parsed = MasterKeyBackup.parseRecoveryKey(text)
        assertNotNull(parsed)
        assertArrayEquals(raw, parsed)
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(envelope, parsed!!))
    }

    @Test
    fun productionCostParametersRoundTrip() {
        val key = masterKey()
        val envelope = MasterKeyBackup.createEnvelope(key, "135791".toCharArray(), null)
        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(envelope, "135791".toCharArray()))
    }

    @Test
    fun bothWrapsRecoverIndependently() {
        val key = masterKey()
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(key, "111222".toCharArray(), raw, fast)

        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(envelope, "111222".toCharArray()))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(envelope, raw))
    }

    // ------------------------------------------------------------ fail closed

    @Test
    fun wrongPasswordFailsAuthentication() {
        val envelope = MasterKeyBackup.createEnvelope(masterKey(), "246810".toCharArray(), null, fast)
        assertUnwrapFails { MasterKeyBackup.unwrapWithPassword(envelope, "999999".toCharArray()) }
    }

    @Test
    fun wrongRecoveryKeyFailsAuthentication() {
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(masterKey(), null, raw, fast)
        val (wrongRaw, _) = MasterKeyBackup.generateRecoveryKey()
        assertUnwrapFails { MasterKeyBackup.unwrapWithRecovery(envelope, wrongRaw) }
    }

    @Test
    fun corruptedCiphertextFailsAuthentication() {
        val envelope = MasterKeyBackup.createEnvelope(masterKey(), "246810".toCharArray(), null, fast)
        val root = JsonParser.parseString(envelope).asJsonObject
        val pw = root.getAsJsonObject("pw")
        val ct = pw.get("ct").asString
        val flipped = (if (ct[0] == 'A') 'B' else 'A') + ct.substring(1)
        pw.addProperty("ct", flipped)

        assertUnwrapFails {
            MasterKeyBackup.unwrapWithPassword(root.toString(), "246810".toCharArray())
        }
    }

    @Test
    fun garbageEnvelopeFailsAndHasNoKeyId() {
        assertNull(MasterKeyBackup.parseKeyId("this is not json"))
        assertFalse(MasterKeyBackup.hasPasswordWrap("this is not json"))
        try {
            MasterKeyBackup.unwrapWithPassword("this is not json", "246810".toCharArray())
            fail("garbage envelope must not unwrap")
        } catch (expected: Exception) {
            // Any parse/crypto failure is acceptable here; success is not.
        }
    }

    @Test
    fun envelopeContainsNoPlaintextSecrets() {
        val key = masterKey()
        val (raw, text) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(
            key, "correct horse battery staple".toCharArray(), raw, fast,
        )

        assertFalse(envelope.contains(VaultCryptoEngine.toHex(key)))
        assertFalse(envelope.contains(VaultCryptoEngine.toBase64(key)))
        assertFalse(envelope.contains("correct horse battery staple"))
        assertFalse(envelope.contains(text))
        assertFalse(envelope.contains(VaultCryptoEngine.toBase64(raw)))
    }

    @Test
    fun keyIdIsStablePerKeyAndDistinguishesKeys() {
        assertEquals(MasterKeyBackup.keyId(masterKey()), MasterKeyBackup.keyId(masterKey()))
        assertFalse(MasterKeyBackup.keyId(masterKey()).contentEquals(MasterKeyBackup.keyId(otherKey())))
    }

    // ----------------------------------------------------- password changes

    @Test
    fun rewrapMovesPasswordPreservesRecoveryAndKeyId() {
        val key = masterKey()
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(key, "111111".toCharArray(), raw, fast)

        val rewrapped = MasterKeyBackup.rewrapPassword(
            envelope, "111111".toCharArray(), "222222".toCharArray(), fast,
        )

        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(rewrapped, "222222".toCharArray()))
        assertUnwrapFails { MasterKeyBackup.unwrapWithPassword(rewrapped, "111111".toCharArray()) }
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(rewrapped, raw))
        assertEquals(MasterKeyBackup.keyId(key), MasterKeyBackup.parseKeyId(rewrapped))
    }

    @Test
    fun rewrapWithWrongOldPasswordRefuses() {
        val envelope = MasterKeyBackup.createEnvelope(masterKey(), "111111".toCharArray(), null, fast)
        assertUnwrapFails {
            MasterKeyBackup.rewrapPassword(envelope, "000000".toCharArray(), "222222".toCharArray(), fast)
        }
    }

    // ------------------------------------------------- migration building blocks

    @Test
    fun addingRecoveryWrapPreservesPasswordWrap() {
        val key = masterKey()
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(key, "555555".toCharArray(), null, fast)

        val merged = MasterKeyBackup.withRecoveryWrap(envelope, key, raw)

        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(merged, "555555".toCharArray()))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(merged, raw))
        assertEquals(MasterKeyBackup.keyId(key), MasterKeyBackup.parseKeyId(merged))
    }

    @Test
    fun addingPasswordWrapCompletesRecoveryOnlyEnvelope() {
        // The interrupted-migration shape: Settings created a recovery-only
        // envelope; the next unlock adds the password wrap without losing
        // the recovery path.
        val key = masterKey()
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()
        val envelope = MasterKeyBackup.createEnvelope(key, null, raw, fast)
        assertFalse(MasterKeyBackup.hasPasswordWrap(envelope))

        val merged = MasterKeyBackup.withPasswordWrap(envelope, key, "666666".toCharArray(), fast)

        assertTrue(MasterKeyBackup.hasPasswordWrap(merged))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithPassword(merged, "666666".toCharArray()))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(merged, raw))
    }

    @Test
    fun withRecoveryWrapFromScratchCreatesRecoveryOnlyEnvelope() {
        val key = masterKey()
        val (raw, _) = MasterKeyBackup.generateRecoveryKey()

        val envelope = MasterKeyBackup.withRecoveryWrap(null, key, raw)

        assertFalse(MasterKeyBackup.hasPasswordWrap(envelope))
        assertEquals(MasterKeyBackup.keyId(key), MasterKeyBackup.parseKeyId(envelope))
        assertArrayEquals(key, MasterKeyBackup.unwrapWithRecovery(envelope, raw))
    }

    // ------------------------------------------------------- recovery key text

    @Test
    fun recoveryKeyTextRoundTripsThroughDisplayFormat() {
        val (raw, text) = MasterKeyBackup.generateRecoveryKey()
        assertArrayEquals(raw, MasterKeyBackup.parseRecoveryKey(text))
        assertArrayEquals(raw, MasterKeyBackup.parseRecoveryKey(MasterKeyBackup.formatRecoveryKey(raw)))
        // Whitespace/grouping from a hand-copied key is tolerated.
        assertArrayEquals(raw, MasterKeyBackup.parseRecoveryKey("  $text\n"))
    }

    @Test
    fun malformedRecoveryKeyTextIsRejected() {
        assertNull(MasterKeyBackup.parseRecoveryKey(""))
        assertNull(MasterKeyBackup.parseRecoveryKey("not-a-key"))
        assertNull(MasterKeyBackup.parseRecoveryKey("AAAA"))
    }

    // ------------------------------------------------------- legacy files

    /**
     * The reinstall scenario end to end, minus the device: files sealed under
     * the original key (name via MetadataCodec, payload via AesCtrEngine)
     * become readable again with the key recovered from the backup envelope —
     * and stay unreadable under a freshly minted key, which is the data-loss
     * bug this feature exists to prevent.
     */
    @Test
    fun restoredKeyDecryptsFilesSealedUnderOriginalKey() {
        val original = masterKey()

        // Before the reinstall: the vault seals a name and a payload.
        val before = VaultSession().apply { unlock(original) }
        val keysBefore = before.keysOrNull()!!
        val sealedName = MetadataCodec(keysBefore.metaKey).encryptName("holiday-photo.jpg")
        val iv = ByteArray(16) { it.toByte() }
        val payload = "fake-jpeg-bytes".toByteArray(Charsets.UTF_8)
        val sealedPayload = AesCtrEngine.encryptBytes(keysBefore.aesKey, iv, payload)

        // Reinstall: only the server envelope and the PIN survive.
        val envelope = MasterKeyBackup.createEnvelope(original, "654321".toCharArray(), null, fast)
        val restored = MasterKeyBackup.unwrapWithPassword(envelope, "654321".toCharArray())

        val after = VaultSession().apply { unlock(restored) }
        val keysAfter = after.keysOrNull()!!
        assertEquals(
            "holiday-photo.jpg",
            MetadataCodec(keysAfter.metaKey).decryptName(sealedName),
        )
        assertArrayEquals(
            payload,
            AesCtrEngine.decryptBytes(keysAfter.aesKey, iv, sealedPayload),
        )

        // A replacement key (old reinstall behaviour) reads neither.
        val wrong = VaultSession().apply { unlock(otherKey()) }.keysOrNull()!!
        try {
            MetadataCodec(wrong.metaKey).decryptName(sealedName)
            fail("a different master key must not open sealed names")
        } catch (expected: Exception) {
            // AEAD tag mismatch expected.
        }
        assertFalse(
            payload.contentEquals(AesCtrEngine.decryptBytes(wrong.aesKey, iv, sealedPayload)),
        )
    }
}
