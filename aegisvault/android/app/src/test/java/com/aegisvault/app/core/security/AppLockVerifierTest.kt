package com.aegisvault.app.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockVerifierTest {

    @Test
    fun `record verifies the right PIN and rejects others`() {
        val record = AppLockVerifier.newRecord("246810")
        assertTrue(AppLockVerifier.verify("246810", record))
        assertFalse(AppLockVerifier.verify("246811", record))
        assertFalse(AppLockVerifier.verify("", record))
        assertFalse(AppLockVerifier.verify("2468100", record))
    }

    @Test
    fun `record format is versioned and carries no plaintext`() {
        val record = AppLockVerifier.newRecord("135790")
        val parts = record.split(":")
        assertEquals(4, parts.size)
        assertEquals("v1", parts[0])
        assertEquals(AppLockVerifier.ITERATIONS.toString(), parts[1])
        assertFalse(record.contains("135790"))
    }

    @Test
    fun `salts differ so equal PINs produce different records`() {
        val a = AppLockVerifier.newRecord("112233")
        val b = AppLockVerifier.newRecord("112233")
        assertFalse(a == b)
        assertTrue(AppLockVerifier.verify("112233", a))
        assertTrue(AppLockVerifier.verify("112233", b))
    }

    @Test
    fun `malformed records fail closed`() {
        assertFalse(AppLockVerifier.verify("123456", ""))
        assertFalse(AppLockVerifier.verify("123456", "v1"))
        assertFalse(AppLockVerifier.verify("123456", "v2:1000:AA==:BB=="))
        assertFalse(AppLockVerifier.verify("123456", "v1:notanint:AA==:BB=="))
        assertFalse(AppLockVerifier.verify("123456", "v1:1000:!!!notbase64!!!:BB=="))
        assertFalse(AppLockVerifier.verify("123456", "v1:0:AA==:BB=="))
    }

    @Test
    fun `PIN format mirrors the vault PIN bounds`() {
        assertFalse(AppLockVerifier.isValidPinFormat("12345"))
        assertTrue(AppLockVerifier.isValidPinFormat("123456"))
        assertTrue(AppLockVerifier.isValidPinFormat("123456789012"))
        assertFalse(AppLockVerifier.isValidPinFormat("1234567890123"))
        assertFalse(AppLockVerifier.isValidPinFormat("12a456"))
        assertFalse(AppLockVerifier.isValidPinFormat(""))
    }

    @Test
    fun `backoff starts at the fifth failure and caps at fifteen minutes`() {
        assertEquals(0L, AppLockVerifier.backoffMs(1))
        assertEquals(0L, AppLockVerifier.backoffMs(4))
        assertEquals(30_000L, AppLockVerifier.backoffMs(5))
        assertEquals(60_000L, AppLockVerifier.backoffMs(6))
        assertEquals(120_000L, AppLockVerifier.backoffMs(7))
        assertEquals(900_000L, AppLockVerifier.backoffMs(50))
    }

    @Test
    fun `timeout mapping honours never`() {
        assertEquals(Long.MAX_VALUE / 2, AppLockVerifier.timeoutSecondsToGraceMs(-1))
        assertEquals(0L, AppLockVerifier.timeoutSecondsToGraceMs(0))
        assertEquals(30_000L, AppLockVerifier.timeoutSecondsToGraceMs(30))
        assertEquals(300_000L, AppLockVerifier.timeoutSecondsToGraceMs(300))
    }
}
