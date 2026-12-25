package com.aegisvault.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Global-offset mapping across independently encrypted segments: the pure
 * arithmetic every reader (player, viewer, downloader, provider, picker)
 * shares when reassembling a logical file from its parts.
 */
class PayloadLayoutTest {

    private fun part(messageId: Long, plain: Long, stored: Long = plain, format: PayloadFormat = PayloadFormat.LEGACY) =
        PayloadPart(
            messageId = messageId,
            ivHex = "00".repeat(16),
            storedSizeBytes = stored,
            plainSizeBytes = plain,
            format = format,
        )

    private val parts = listOf(
        part(1, 100),
        part(2, 0),                       // zero-length segment owns no offsets
        part(3, 50, stored = 80, format = PayloadFormat.V2),
        part(4, 200),
    )

    @Test
    fun totalsSumPlainAndStoredSeparately() {
        assertEquals(350L, PayloadLayout.totalPlainSize(parts))
        assertEquals(380L, PayloadLayout.totalStoredSize(parts))
    }

    @Test
    fun locateMapsGlobalOffsetsToSegments() {
        assertEquals(0, PayloadLayout.locate(parts, 0)?.index)
        assertEquals(99L, PayloadLayout.locate(parts, 99)?.localOffset)
        // Offset 100 skips the zero-length segment 1 and lands in segment 2.
        val at100 = PayloadLayout.locate(parts, 100)
        assertEquals(2, at100?.index)
        assertEquals(0L, at100?.localOffset)
        assertEquals(100L, at100?.segmentOffset)
        assertEquals(49L, PayloadLayout.locate(parts, 149)?.localOffset)
        val at150 = PayloadLayout.locate(parts, 150)
        assertEquals(3, at150?.index)
        assertEquals(0L, at150?.localOffset)
        assertEquals(199L, PayloadLayout.locate(parts, 349)?.localOffset)
    }

    @Test
    fun locatePastEndIsNull() {
        assertNull(PayloadLayout.locate(parts, 350))
        assertNull(PayloadLayout.locate(parts, -1))
        assertNull(PayloadLayout.locate(emptyList(), 0))
    }

    @Test
    fun nextNonEmptySkipsZeroLengthSegments() {
        val after0 = PayloadLayout.nextNonEmpty(parts, 0)
        assertEquals(2, after0?.index)
        assertEquals(100L, after0?.segmentOffset)
        assertEquals(3, PayloadLayout.nextNonEmpty(parts, 2)?.index)
        assertNull(PayloadLayout.nextNonEmpty(parts, 3))
    }

    @Test
    fun plainOffsetOfIsCumulative() {
        assertEquals(0L, PayloadLayout.plainOffsetOf(parts, 0))
        assertEquals(100L, PayloadLayout.plainOffsetOf(parts, 1))
        assertEquals(100L, PayloadLayout.plainOffsetOf(parts, 2))
        assertEquals(150L, PayloadLayout.plainOffsetOf(parts, 3))
    }

    @Test
    fun singlePartLayoutIsIdentity() {
        val single = listOf(part(9, 42))
        val located = PayloadLayout.locate(single, 41)
        assertEquals(0, located?.index)
        assertEquals(41L, located?.localOffset)
        assertNull(PayloadLayout.nextNonEmpty(single, 0))
    }
}
