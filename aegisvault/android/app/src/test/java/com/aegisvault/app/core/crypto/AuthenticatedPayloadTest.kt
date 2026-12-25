package com.aegisvault.app.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The authenticated v2 segment format: round-trip fidelity, tamper and
 * truncation detection (no plaintext released), header/layout binding,
 * and the stored-range producer the resumable uploader depends on.
 */
class AuthenticatedPayloadTest {

    private val key = ByteArray(32) { (it * 7 + 3).toByte() }
    private val chunkSize = 64

    private fun headerFor(
        plainSize: Long,
        segmentIndex: Int = 0,
        totalParts: Int = 1,
        segmentOffset: Long = 0,
        totalPlainSize: Long = plainSize,
        nonce: ByteArray = ByteArray(16) { (it + 1).toByte() },
    ) = AuthenticatedPayload.Header(
        fileNonce = nonce,
        totalPlainSize = totalPlainSize,
        segmentIndex = segmentIndex,
        totalParts = totalParts,
        segmentOffset = segmentOffset,
        segmentPlainSize = plainSize,
        chunkSize = chunkSize,
    )

    private fun plainBytes(size: Int, seed: Int = 11): ByteArray =
        ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    /** Reference segment builder, mirroring EncryptingRequestBody's v2 writer. */
    private fun encryptSegment(
        header: AuthenticatedPayload.Header,
        plain: ByteArray,
    ): ByteArray {
        val headerBytes = AuthenticatedPayload.buildHeader(header)
        val out = ByteArrayOutputStream()
        out.write(headerBytes)
        for (index in 0..header.dataChunkCount) {
            val plainLen = header.dataChunkPlainLength(index)
            val start = (index * header.chunkSize).toInt()
            val slice = if (plainLen == 0) ByteArray(0)
            else plain.copyOfRange(start, start + plainLen)
            out.write(
                AuthenticatedPayload.encryptChunk(key, headerBytes, header, index, slice),
            )
        }
        return out.toByteArray()
    }

    private fun decrypt(
        segment: ByteArray,
        header: AuthenticatedPayload.Header,
        totalPlainSize: Long = header.totalPlainSize,
        segmentIndex: Int = header.segmentIndex,
        segmentOffset: Long = header.segmentOffset,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        AuthenticatedPayload.decryptSegment(
            input = ByteArrayInputStream(segment),
            aesKey = key,
            expectedSegmentIndex = segmentIndex,
            expectedTotalParts = header.totalParts,
            expectedSegmentOffset = segmentOffset,
            expectedSegmentPlainSize = header.segmentPlainSize,
            expectedTotalPlainSize = totalPlainSize,
            output = out,
        )
        return out.toByteArray()
    }

    @Test
    fun roundTripMultiChunk() {
        val plain = plainBytes(500)
        val header = headerFor(plain.size.toLong())
        val segment = encryptSegment(header, plain)
        assertArrayEquals(plain, decrypt(segment, header))
        assertEquals(
            AuthenticatedPayload.storedSize(plain.size.toLong(), chunkSize),
            segment.size.toLong(),
        )
    }

    @Test
    fun roundTripEmptySegmentIsTerminatorOnly() {
        val header = headerFor(0)
        val segment = encryptSegment(header, ByteArray(0))
        assertEquals(
            (AuthenticatedPayload.HEADER_SIZE + AuthenticatedPayload.TAG_SIZE).toLong(),
            segment.size.toLong(),
        )
        assertArrayEquals(ByteArray(0), decrypt(segment, header))
    }

    @Test
    fun roundTripExactChunkMultiple() {
        // 128 bytes at 64/chunk: two full data chunks + terminator (no
        // short final data chunk to confuse the boundaries).
        val plain = plainBytes(128)
        val header = headerFor(plain.size.toLong())
        val segment = encryptSegment(header, plain)
        assertArrayEquals(plain, decrypt(segment, header))
    }

    @Test
    fun tamperedChunkFailsWithoutPlaintext() {
        val plain = plainBytes(300)
        val header = headerFor(plain.size.toLong())
        val segment = encryptSegment(header, plain)
        // Flip a bit inside the second chunk's ciphertext.
        val tampered = segment.copyOf()
        val flipAt = AuthenticatedPayload.HEADER_SIZE + (chunkSize + 16) + 10
        tampered[flipAt] = (tampered[flipAt].toInt() xor 0x01).toByte()
        try {
            decrypt(tampered, header)
            fail("tampered segment must not decrypt")
        } catch (expected: IOException) {
            assertTrue(expected.message?.contains("Authentication") == true)
        }
    }

    @Test
    fun tamperedHeaderFails() {
        val plain = plainBytes(100)
        val header = headerFor(plain.size.toLong())
        val segment = encryptSegment(header, plain)
        val tampered = segment.copyOf()
        // Corrupt a nonce byte: every chunk AAD/nonce changes.
        tampered[50] = (tampered[50].toInt() xor 0x40).toByte()
        try {
            decrypt(tampered, header)
            fail("header-tampered segment must not decrypt")
        } catch (expected: IOException) {
            // Either authentication or layout validation rejects it.
        }
    }

    @Test
    fun truncatedSegmentFails() {
        val plain = plainBytes(300)
        val header = headerFor(plain.size.toLong())
        val segment = encryptSegment(header, plain)
        val truncated = segment.copyOf(segment.size - 10)
        try {
            decrypt(truncated, header)
            fail("truncated segment must not decrypt")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun wrongExpectedLayoutFails() {
        val plain = plainBytes(200)
        val header = headerFor(
            plainSize = 200,
            segmentIndex = 1,
            totalParts = 3,
            segmentOffset = 200,
            totalPlainSize = 600,
        )
        val segment = encryptSegment(header, plain)
        // Claiming this is segment 0 of 1 must be rejected before decryption.
        try {
            decrypt(segment, header, segmentIndex = 0, segmentOffset = 0)
            fail("layout mismatch must fail")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun headerBuildParseRoundTrip() {
        val header = headerFor(
            plainSize = 1234567,
            segmentIndex = 2,
            totalParts = 5,
            segmentOffset = 999,
            totalPlainSize = 4000000,
        )
        val bytes = AuthenticatedPayload.buildHeader(header)
        assertEquals(AuthenticatedPayload.HEADER_SIZE, bytes.size)
        assertEquals(header, AuthenticatedPayload.parseHeader(bytes))
        assertNull(AuthenticatedPayload.parseHeader(ByteArray(64)))
        assertNull(AuthenticatedPayload.parseHeader(ByteArray(10)))
    }

    @Test
    fun storedRangeProducerMatchesWholeSegment() {
        val plain = plainBytes(500)
        val header = headerFor(plain.size.toLong())
        val headerBytes = AuthenticatedPayload.buildHeader(header)
        val whole = encryptSegment(header, plain)
        val source = ByteSource.of(plain)
        val ranges = listOf(
            0L to 64,          // header only
            0L to whole.size,  // everything
            10L to 100,        // across header/chunk boundary
            64L to 80,         // exactly chunk 0 stored
            70L to 3,          // inside chunk 0 plaintext
            64L + 64 to 16,    // chunk 0 tag only
            (whole.size - 16L) to 16, // terminator only
            (whole.size - 5L) to 5,
        )
        for ((offset, len) in ranges) {
            val produced = AuthenticatedPayload.storedRangeBytes(
                aesKey = key,
                headerBytes = headerBytes,
                header = header,
                source = source,
                segmentPlainOffset = 0,
                storedOffset = offset,
                length = len,
            )
            assertArrayEquals(
                "range [$offset, +$len)",
                whole.copyOfRange(offset.toInt(), offset.toInt() + len),
                produced,
            )
        }
        source.close()
    }

    @Test
    fun storedRangeProducerHonoursSegmentOffset() {
        // Segment 1 of 2: plaintext source is the WHOLE file; the producer
        // must read at segmentPlainOffset + local positions.
        val wholePlain = plainBytes(300)
        val header = headerFor(
            plainSize = 100,
            segmentIndex = 1,
            totalParts = 2,
            segmentOffset = 200,
            totalPlainSize = 300,
        )
        val headerBytes = AuthenticatedPayload.buildHeader(header)
        val segmentPlain = wholePlain.copyOfRange(200, 300)
        val whole = encryptSegment(header, segmentPlain)
        val produced = AuthenticatedPayload.storedRangeBytes(
            aesKey = key,
            headerBytes = headerBytes,
            header = header,
            source = ByteSource.of(wholePlain),
            segmentPlainOffset = 200,
            storedOffset = 0,
            length = whole.size,
        )
        assertArrayEquals(whole, produced)
        assertArrayEquals(segmentPlain, decrypt(whole, header))
    }

    @Test
    fun plainBytesForStoredOffsetMapsTagsToChunkEnd() {
        val header = headerFor(500)
        assertEquals(0L, AuthenticatedPayload.plainBytesForStoredOffset(header, 0))
        assertEquals(0L, AuthenticatedPayload.plainBytesForStoredOffset(header, 64))
        // 10 stored bytes into chunk 0 ciphertext == 10 plaintext bytes.
        assertEquals(10L, AuthenticatedPayload.plainBytesForStoredOffset(header, 64 + 10))
        // End of chunk 0's tag == chunk 0 fully covered (64 bytes).
        assertEquals(64L, AuthenticatedPayload.plainBytesForStoredOffset(header, 64 + 64 + 16))
        // Past the terminator == whole segment.
        val total = AuthenticatedPayload.storedSize(500, chunkSize)
        assertEquals(500L, AuthenticatedPayload.plainBytesForStoredOffset(header, total))
        assertEquals(500L, AuthenticatedPayload.plainBytesForStoredOffset(header, total + 100))
    }

    @Test
    fun terminatorOffsetAccountsForPartialLastChunk() {
        // 500 bytes at 64/chunk: last data chunk holds 52 bytes, so the
        // terminator does NOT sit at HEADER + count*(chunk+tag).
        val header = headerFor(500)
        val terminatorStart = header.storedOffsetOfChunk(header.dataChunkCount)
        assertEquals(
            AuthenticatedPayload.storedSize(500, chunkSize),
            terminatorStart + header.storedLengthOfChunk(header.dataChunkCount),
        )
        assertEquals(
            AuthenticatedPayload.HEADER_SIZE.toLong(),
            header.storedOffsetOfChunk(0),
        )
    }

    @Test
    fun decryptChunkRejectsWrongLength() {
        val header = headerFor(64)
        val headerBytes = AuthenticatedPayload.buildHeader(header)
        try {
            AuthenticatedPayload.decryptChunk(key, headerBytes, header, 0, ByteArray(10))
            fail("short chunk must be rejected")
        } catch (expected: IOException) {
        }
    }
}
