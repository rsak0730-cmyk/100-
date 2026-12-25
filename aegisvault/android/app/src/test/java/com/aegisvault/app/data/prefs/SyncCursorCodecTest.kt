package com.aegisvault.app.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The incremental-sync cursor codec: round-trip fidelity and tolerance for
 * corrupt/missing values (a bad cursor must fall back to a full snapshot,
 * never to a wrong-but-plausible position in the feed).
 */
class SyncCursorCodecTest {

    @Test
    fun roundTripPreservesPosition() {
        val cursor = 1_769_000_000_000L to "3f6d2b6a-1234-4abc-9def-0123456789ab"
        assertEquals(cursor, SecureSettings.decodeSyncCursor(SecureSettings.encodeSyncCursor(cursor.first, cursor.second)))
    }

    @Test
    fun overlapCursorHasEmptyId() {
        val cursor = SecureSettings.decodeSyncCursor("1769000000000|")
        assertEquals(1_769_000_000_000L, cursor?.first)
        assertEquals("", cursor?.second)
    }

    @Test
    fun blankAndGarbageDecodeToNull() {
        assertNull(SecureSettings.decodeSyncCursor(""))
        assertNull(SecureSettings.decodeSyncCursor("   "))
        assertNull(SecureSettings.decodeSyncCursor("no-separator"))
        assertNull(SecureSettings.decodeSyncCursor("notanumber|abc"))
        assertNull(SecureSettings.decodeSyncCursor("|abc"))
    }
}
