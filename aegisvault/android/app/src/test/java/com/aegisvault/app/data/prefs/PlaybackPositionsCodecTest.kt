package com.aegisvault.app.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Continue Watching/Listening store codec: round-trip fidelity, newest-
 * first ordering, and tolerance for corrupt entries (a damaged prefs string
 * must degrade to "no resume", never crash the player).
 */
class PlaybackPositionsCodecTest {

    private fun pos(itemId: String, position: Long, duration: Long, updated: Long) =
        SecureSettings.PlaybackPosition(itemId, position, duration, updated)

    @Test
    fun roundTripPreservesEntries() {
        val entries = listOf(
            pos("aaa", 30_000, 180_000, 200L),
            pos("bbb", 5_000, 60_000, 100L),
        )
        val encoded = SecureSettings.encodePlaybackPositions(entries)
        assertEquals(entries, SecureSettings.decodePlaybackPositions(encoded))
    }

    @Test
    fun decodeOrdersNewestFirst() {
        val raw = "old|1000|10000|100;new|2000|10000|300;mid|1500|10000|200"
        val decoded = SecureSettings.decodePlaybackPositions(raw)
        assertEquals(listOf("new", "mid", "old"), decoded.map { it.itemId })
    }

    @Test
    fun decodeDropsCorruptEntries() {
        val raw = "good|1000|10000|100;broken|nan|10000|100;short|1|2;" +
            "|1000|10000|100;zero-pos|0|10000|100;zero-dur|1000|0|100;good2|500|10000|50"
        val decoded = SecureSettings.decodePlaybackPositions(raw)
        assertEquals(listOf("good", "good2"), decoded.map { it.itemId })
    }

    @Test
    fun decodeBlankIsEmpty() {
        assertTrue(SecureSettings.decodePlaybackPositions("").isEmpty())
        assertTrue(SecureSettings.decodePlaybackPositions("   ").isEmpty())
    }

    @Test
    fun fractionClampsToUnitRange() {
        assertEquals(0.5f, pos("x", 50, 100, 0).fraction, 0.0001f)
        assertEquals(1f, pos("x", 150, 100, 0).fraction, 0.0001f)
        assertEquals(0f, pos("x", 10, 0, 0).fraction, 0.0001f)
    }
}
