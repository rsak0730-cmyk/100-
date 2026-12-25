package com.aegisvault.app.core.player

import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.domain.model.PayloadPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stream-URI part-list codec: every segment of a split file must
 * survive the round trip through a URI query value byte-for-byte, including
 * channel ids and item ids that contain separator characters.
 */
class PayloadUriCodecTest {

    private val parts = listOf(
        PayloadPart(
            itemId = "3f6d2b6a-1234-4abc-9def-0123456789ab",
            channelId = "-1001234567890",
            messageId = 501,
            ivHex = "00112233445566778899aabbccddeeff",
            storedSizeBytes = 1000,
            plainSizeBytes = 1000,
            format = PayloadFormat.LEGACY,
        ),
        PayloadPart(
            itemId = "weird:id;with%separators",
            channelId = "-1009998887776",
            messageId = 502,
            ivHex = "ffeeddccbbaa99887766554433221100",
            storedSizeBytes = 2080,
            plainSizeBytes = 2000,
            format = PayloadFormat.V2,
        ),
        PayloadPart(
            messageId = 503,
            ivHex = "00".repeat(16),
            storedSizeBytes = 0,
            plainSizeBytes = 0,
        ),
    )

    @Test
    fun roundTripPreservesEveryPart() {
        assertEquals(parts, PayloadUriCodec.decode(PayloadUriCodec.encode(parts)))
    }

    @Test
    fun encodedFormHasNoRawSeparatorsInFields() {
        val encoded = PayloadUriCodec.encode(parts)
        // Two record separators for three parts; fields never contain ':'.
        assertEquals(2, encoded.count { it == ';' })
        assertEquals(3 * 6, encoded.count { it == ':' }) // 6 field separators per record
        assertTrue(encoded.contains("v2"))
        assertTrue(encoded.contains("legacy"))
    }

    @Test
    fun emptyListDecodesToEmpty() {
        assertEquals(emptyList<PayloadPart>(), PayloadUriCodec.decode(""))
        assertEquals("", PayloadUriCodec.encode(emptyList()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedRecordThrows() {
        PayloadUriCodec.decode("501:onlytwofields")
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonNumericSizeThrows() {
        PayloadUriCodec.decode("501:00:notanumber:100:legacy::")
    }
}
