package com.aegisvault.app.core.crypto

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

/**
 * Authenticated payload format "v2" for newly uploaded files.
 *
 * Legacy payloads are AES-256-CTR: seekable, but unauthenticated — a flipped
 * ciphertext bit silently flips plaintext. V2 keeps the properties the app
 * depends on (bounded memory, random access, split uploads) and adds
 * authentication per chunk:
 *
 * ```
 * segment := header(64) || chunk_0 || chunk_1 || ... || chunk_n || terminator
 * chunk_i := AES-256-GCM(plaintext_i)              // 1 MiB plaintext -> +16 tag
 * terminator := AES-256-GCM("")                    // authenticates the header
 * ```
 *
 * Every segment (a whole file, or one part of a split upload) is
 * self-describing: the 64-byte header carries the file nonce, whole-file and
 * segment plaintext sizes, segment index/offset and the chunk size. Each
 * chunk's GCM AAD binds the exact header bytes, the segment/chunk indices,
 * the plaintext length and the last-chunk flag, so chunks cannot be moved,
 * truncated, swapped between segments or replayed under a different header
 * without the tag check failing. The terminator is an empty chunk keyed to
 * "chunkCount" so even a zero-data segment (and the header itself) is
 * authenticated, and a missing tail is detectable in sequential readers.
 *
 * The nonce for a chunk is derived deterministically —
 * `SHA-256(fileNonce || segmentIndex || chunkIndex)[0..12)` — which is unique
 * per (file, segment, chunk) because the file nonce is 128 random bits, and
 * makes resumable uploads byte-identical when a chunk is re-sent.
 *
 * Readers MUST verify before releasing plaintext: [decryptChunk] throws
 * [AEADBadTagException] and returns nothing on failure. Legacy CTR segments
 * remain readable exactly as before (they have no authentication to verify);
 * nothing in this file ever writes a legacy segment.
 */
object AuthenticatedPayload {

    const val MAGIC = "AEGISV2"
    const val VERSION = 2
    const val HEADER_SIZE = 64
    const val TAG_SIZE = 16
    const val DEFAULT_CHUNK_SIZE = 1024 * 1024
    const val MAX_CHUNK_SIZE = 4 * 1024 * 1024
    const val FILE_NONCE_SIZE = 16

    private val secureRandom = SecureRandom()

    /** Everything a reader needs to verify one segment, parsed from its header. */
    class Header(
        val fileNonce: ByteArray,
        val totalPlainSize: Long,
        val segmentIndex: Int,
        val totalParts: Int,
        val segmentOffset: Long,
        val segmentPlainSize: Long,
        val chunkSize: Int,
    ) {
        init {
            require(fileNonce.size == FILE_NONCE_SIZE) { "File nonce must be 16 bytes" }
            require(chunkSize in 1..MAX_CHUNK_SIZE) { "Chunk size $chunkSize out of bounds" }
            require(totalPlainSize >= 0 && segmentPlainSize >= 0 && segmentOffset >= 0) {
                "Negative size in payload header"
            }
            require(totalParts >= 1 && segmentIndex in 0 until totalParts) {
                "Segment $segmentIndex of $totalParts is inconsistent"
            }
            require(segmentPlainSize <= totalPlainSize) { "Segment larger than the whole file" }
            require(segmentOffset + segmentPlainSize <= totalPlainSize) {
                "Segment lies outside the whole file"
            }
        }

        val dataChunkCount: Long
            get() = if (segmentPlainSize == 0L) 0L
            else (segmentPlainSize + chunkSize - 1) / chunkSize

        /** Plaintext bytes of data chunk [chunkIndex]; 0 for the terminator. */
        fun dataChunkPlainLength(chunkIndex: Long): Int {
            require(chunkIndex in 0..dataChunkCount) { "Chunk $chunkIndex out of range" }
            if (chunkIndex == dataChunkCount) return 0
            val start = chunkIndex * chunkSize
            return minOf(chunkSize.toLong(), segmentPlainSize - start).toInt()
        }

        fun isTerminator(chunkIndex: Long): Boolean = chunkIndex == dataChunkCount

        /**
         * Stored offset of chunk [chunkIndex] within the segment ciphertext.
         * Prefix sum over preceding chunks: all but the last data chunk are
         * full, so only the terminator's offset differs from the flat
         * `index * (chunkSize + tag)` formula — getting that wrong shifts
         * the terminator fetch into the previous chunk's tag.
         */
        fun storedOffsetOfChunk(chunkIndex: Long): Long {
            require(chunkIndex in 0..dataChunkCount) { "Chunk $chunkIndex out of range" }
            var offset = HEADER_SIZE.toLong()
            var index = 0L
            while (index < chunkIndex) {
                offset += dataChunkPlainLength(index) + TAG_SIZE
                index++
            }
            return offset
        }

        /** Stored length (ciphertext + tag) of chunk [chunkIndex]. */
        fun storedLengthOfChunk(chunkIndex: Long): Int = dataChunkPlainLength(chunkIndex) + TAG_SIZE

        override fun equals(other: Any?): Boolean =
            other is Header &&
                fileNonce.contentEquals(other.fileNonce) &&
                totalPlainSize == other.totalPlainSize &&
                segmentIndex == other.segmentIndex &&
                totalParts == other.totalParts &&
                segmentOffset == other.segmentOffset &&
                segmentPlainSize == other.segmentPlainSize &&
                chunkSize == other.chunkSize

        override fun hashCode(): Int {
            var result = fileNonce.contentHashCode()
            result = 31 * result + totalPlainSize.hashCode()
            result = 31 * result + segmentIndex
            result = 31 * result + totalParts
            result = 31 * result + segmentOffset.hashCode()
            result = 31 * result + segmentPlainSize.hashCode()
            result = 31 * result + chunkSize
            return result
        }
    }

    fun newFileNonce(): ByteArray = ByteArray(FILE_NONCE_SIZE).also(secureRandom::nextBytes)

    /** Stored (ciphertext) size of a segment holding [segmentPlainSize] bytes. */
    fun storedSize(segmentPlainSize: Long, chunkSize: Int = DEFAULT_CHUNK_SIZE): Long {
        require(segmentPlainSize >= 0) { "segmentPlainSize must not be negative" }
        require(chunkSize in 1..MAX_CHUNK_SIZE) { "Chunk size $chunkSize out of bounds" }
        val chunks = if (segmentPlainSize == 0L) 0L else (segmentPlainSize + chunkSize - 1) / chunkSize
        // header + plaintext + one tag per data chunk + the terminator tag
        return HEADER_SIZE + segmentPlainSize + (chunks + 1) * TAG_SIZE
    }

    fun buildHeader(header: Header): ByteArray {
        val out = ByteArray(HEADER_SIZE)
        MAGIC.toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[7] = VERSION.toByte()
        putU16(out, 8, HEADER_SIZE)
        putU16(out, 10, 0) // flags: reserved, must be zero today
        putU32(out, 12, header.chunkSize.toLong())
        putU64(out, 16, header.totalPlainSize)
        putU32(out, 24, header.segmentIndex.toLong())
        putU32(out, 28, header.totalParts.toLong())
        putU64(out, 32, header.segmentOffset)
        putU64(out, 40, header.segmentPlainSize)
        header.fileNonce.copyInto(out, 48)
        return out
    }

    /** Parses [bytes] as a v2 header, or returns null when it is not one. */
    fun parseHeader(bytes: ByteArray): Header? {
        if (bytes.size < HEADER_SIZE) return null
        val magic = String(bytes, 0, 7, Charsets.US_ASCII)
        if (magic != MAGIC) return null
        if (bytes[7].toInt() != VERSION) return null
        if (getU16(bytes, 8) != HEADER_SIZE) return null
        val chunkSizeL = getU32(bytes, 12)
        if (chunkSizeL < 1 || chunkSizeL > MAX_CHUNK_SIZE) return null
        val segmentIndex = getU32(bytes, 24)
        val totalParts = getU32(bytes, 28)
        if (segmentIndex > Int.MAX_VALUE || totalParts > Int.MAX_VALUE) return null
        return runCatching {
            Header(
                fileNonce = bytes.copyOfRange(48, 64),
                totalPlainSize = getU64(bytes, 16),
                segmentIndex = segmentIndex.toInt(),
                totalParts = totalParts.toInt(),
                segmentOffset = getU64(bytes, 32),
                segmentPlainSize = getU64(bytes, 40),
                chunkSize = chunkSizeL.toInt(),
            )
        }.getOrNull()
    }

    /**
     * Checks a parsed header against the layout the caller resolved from
     * metadata (part order, cumulative offsets, whole-file size). A mismatch
     * means the segment does not belong where the caller thinks it does.
     */
    fun validateHeaderForPart(
        header: Header,
        expectedSegmentIndex: Int,
        expectedTotalParts: Int,
        expectedSegmentOffset: Long,
        expectedSegmentPlainSize: Long,
        expectedTotalPlainSize: Long,
    ) {
        require(header.segmentIndex == expectedSegmentIndex) {
            "Payload segment ${header.segmentIndex} does not match expected part $expectedSegmentIndex"
        }
        require(header.totalParts == expectedTotalParts) {
            "Payload header claims ${header.totalParts} parts, expected $expectedTotalParts"
        }
        require(header.segmentOffset == expectedSegmentOffset) {
            "Payload segment offset ${header.segmentOffset} != expected $expectedSegmentOffset"
        }
        require(header.segmentPlainSize == expectedSegmentPlainSize) {
            "Payload segment size ${header.segmentPlainSize} != expected $expectedSegmentPlainSize"
        }
        require(header.totalPlainSize == expectedTotalPlainSize) {
            "Payload total size ${header.totalPlainSize} != expected $expectedTotalPlainSize"
        }
    }

    private fun nonce(fileNonce: ByteArray, segmentIndex: Int, chunkIndex: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(fileNonce)
        digest.update(u32Bytes(segmentIndex.toLong()))
        digest.update(u64Bytes(chunkIndex))
        return digest.digest().copyOf(12)
    }

    private fun aad(
        headerBytes: ByteArray,
        segmentIndex: Int,
        chunkIndex: Long,
        plainLength: Int,
        isLast: Boolean,
    ): ByteArray {
        val out = ByteArray(headerBytes.size + 4 + 8 + 4 + 1)
        headerBytes.copyInto(out, 0)
        u32Bytes(segmentIndex.toLong()).copyInto(out, headerBytes.size)
        u64Bytes(chunkIndex).copyInto(out, headerBytes.size + 4)
        u32Bytes(plainLength.toLong()).copyInto(out, headerBytes.size + 12)
        out[out.lastIndex] = if (isLast) 1 else 0
        return out
    }

    /**
     * Encrypts one chunk. [plainOffset]/[plainLength] select the slice of
     * [plain] to seal (defaults: the whole array). The returned bytes are
     * ciphertext||tag and are safe to write straight to the segment stream.
     */
    fun encryptChunk(
        aesKey: ByteArray,
        headerBytes: ByteArray,
        header: Header,
        chunkIndex: Long,
        plain: ByteArray,
        plainOffset: Int = 0,
        plainLength: Int = plain.size - plainOffset,
    ): ByteArray {
        val expected = header.dataChunkPlainLength(chunkIndex)
        require(plainLength == expected) {
            "Chunk $chunkIndex plaintext is $plainLength bytes, header says $expected"
        }
        require(plainOffset >= 0 && plainOffset + plainLength <= plain.size) {
            "Chunk slice [$plainOffset, +$plainLength) outside the ${plain.size}-byte buffer"
        }
        val slice = if (plainOffset == 0 && plainLength == plain.size) plain
        else plain.copyOfRange(plainOffset, plainOffset + plainLength)
        return VaultCryptoEngine.aesGcmEncryptWithIv(
            key = aesKey,
            iv = nonce(header.fileNonce, header.segmentIndex, chunkIndex),
            plaintext = slice,
            aad = aad(
                headerBytes,
                header.segmentIndex,
                chunkIndex,
                plainLength,
                isLast = header.isTerminator(chunkIndex),
            ),
        )
    }

    /**
     * Verifies and decrypts one chunk. Throws [AEADBadTagException] (or
     * [IOException] on a size mismatch) without releasing any plaintext when
     * authentication fails.
     */
    fun decryptChunk(
        aesKey: ByteArray,
        headerBytes: ByteArray,
        header: Header,
        chunkIndex: Long,
        ciphertext: ByteArray,
    ): ByteArray {
        val expectedPlain = header.dataChunkPlainLength(chunkIndex)
        if (ciphertext.size != expectedPlain + TAG_SIZE) {
            throw IOException(
                "Chunk $chunkIndex has ${ciphertext.size} stored bytes, " +
                    "expected ${expectedPlain + TAG_SIZE}",
            )
        }
        return VaultCryptoEngine.aesGcmDecryptWithIv(
            key = aesKey,
            iv = nonce(header.fileNonce, header.segmentIndex, chunkIndex),
            blob = ciphertext,
            aad = aad(
                headerBytes,
                header.segmentIndex,
                chunkIndex,
                expectedPlain,
                isLast = header.isTerminator(chunkIndex),
            ),
        )
    }

    /**
     * Sequentially decrypts one whole segment from [input] to [output],
     * verifying every chunk (and the terminator) before its plaintext is
     * written. Used by the streaming download/share paths, where the segment
     * arrives as one response body. Memory is bounded by one chunk.
     *
     * @return plaintext bytes written
     * @throws IOException on truncation or authentication failure
     */
    fun decryptSegment(
        input: InputStream,
        aesKey: ByteArray,
        expectedSegmentIndex: Int,
        expectedTotalParts: Int,
        expectedSegmentOffset: Long,
        expectedSegmentPlainSize: Long,
        expectedTotalPlainSize: Long,
        output: OutputStream,
        onChunkPlain: (Int) -> Unit = {},
    ): Long {
        val headerBytes = readExactly(input, HEADER_SIZE)
        val header = parseHeader(headerBytes)
            ?: throw IOException("Segment does not start with an AegisVault v2 header")
        try {
            validateHeaderForPart(
                header,
                expectedSegmentIndex,
                expectedTotalParts,
                expectedSegmentOffset,
                expectedSegmentPlainSize,
                expectedTotalPlainSize,
            )
        } catch (bad: IllegalArgumentException) {
            throw IOException(bad.message, bad)
        }

        var written = 0L
        var chunkIndex = 0L
        while (chunkIndex <= header.dataChunkCount) {
            val storedLen = header.storedLengthOfChunk(chunkIndex)
            val stored = readExactly(input, storedLen)
            val plain = try {
                decryptChunk(aesKey, headerBytes, header, chunkIndex, stored)
            } catch (tag: AEADBadTagException) {
                throw IOException(
                    "Authentication failed for segment chunk $chunkIndex " +
                        "(the file may be corrupt or tampered with)",
                    tag,
                )
            } finally {
                stored.fill(0)
            }
            if (plain.isNotEmpty()) {
                output.write(plain)
                written += plain.size
                onChunkPlain(plain.size)
                plain.fill(0)
            }
            chunkIndex++
        }
        if (written != header.segmentPlainSize) {
            throw IOException("Segment decrypted to $written bytes, expected ${header.segmentPlainSize}")
        }
        return written
    }

    /**
     * Plaintext bytes covered by the first [storedOffset] stored bytes of a
     * segment (progress reporting for resumable v2 uploads, whose wire
     * offsets live in stored space). Tag bytes cover no plaintext, so an
     * offset inside a tag maps to the end of that chunk's data.
     */
    fun plainBytesForStoredOffset(header: Header, storedOffset: Long): Long {
        if (storedOffset <= HEADER_SIZE) return 0L
        val rel = storedOffset - HEADER_SIZE
        var chunkIndex = 0L
        var remaining = rel
        while (chunkIndex < header.dataChunkCount) {
            val plainLen = header.dataChunkPlainLength(chunkIndex)
            val storedLen = plainLen + TAG_SIZE
            if (remaining < storedLen) {
                return chunkIndex * header.chunkSize + minOf(remaining, plainLen.toLong())
            }
            remaining -= storedLen
            chunkIndex++
        }
        // Inside (or past) the terminator tag: everything is covered.
        return header.segmentPlainSize
    }

    /**
     * Produces the stored bytes `[storedOffset, storedOffset + length)` of
     * one segment from its plaintext [source] (read at
     * `segmentPlainOffset + plainPos`). This is how a resumable upload
     * re-derives exactly the bytes a previous attempt spooled server-side:
     * encryption is deterministic per chunk, so any stored range can be
     * rebuilt on demand without holding the whole segment in memory.
     *
     * The range may span the header, several chunks and the terminator;
     * [length] is clamped to what remains of the segment.
     */
    fun storedRangeBytes(
        aesKey: ByteArray,
        headerBytes: ByteArray,
        header: Header,
        source: ByteSource,
        segmentPlainOffset: Long,
        storedOffset: Long,
        length: Int,
    ): ByteArray {
        require(length >= 0) { "length must not be negative" }
        val totalStored = HEADER_SIZE + header.segmentPlainSize +
            (header.dataChunkCount + 1) * TAG_SIZE
        require(storedOffset in 0..totalStored) {
            "Stored offset $storedOffset outside segment ($totalStored bytes)"
        }
        val out = ByteArray(minOf(length.toLong(), totalStored - storedOffset).toInt())
        var written = 0
        var cursor = storedOffset

        // Header slice.
        if (cursor < HEADER_SIZE && written < out.size) {
            val n = minOf(HEADER_SIZE - cursor, (out.size - written).toLong()).toInt()
            headerBytes.copyInto(out, written, cursor.toInt(), cursor.toInt() + n)
            written += n
            cursor += n
        }

        // Chunk slices (data chunks, then the terminator).
        var chunkIndex = 0L
        while (written < out.size && chunkIndex <= header.dataChunkCount) {
            val chunkStart = header.storedOffsetOfChunk(chunkIndex)
            val chunkStoredLen = header.storedLengthOfChunk(chunkIndex)
            val chunkEnd = chunkStart + chunkStoredLen
            if (cursor < chunkEnd) {
                val plainLen = header.dataChunkPlainLength(chunkIndex)
                val plain = if (plainLen == 0) ByteArray(0) else {
                    val plainBuffer = ByteArray(plainLen)
                    var read = 0
                    val base = segmentPlainOffset + chunkIndex * header.chunkSize
                    while (read < plainLen) {
                        val n = source.readAt(base + read, plainBuffer, read, plainLen - read)
                        if (n <= 0) {
                            throw EOFException(
                                "Plaintext source ended at ${base + read} " +
                                    "(chunk $chunkIndex needs $plainLen bytes)",
                            )
                        }
                        read += n
                    }
                    plainBuffer
                }
                val sealed = encryptChunk(aesKey, headerBytes, header, chunkIndex, plain)
                plain.fill(0)
                val from = (cursor - chunkStart).toInt()
                val n = minOf(chunkStoredLen - from, out.size - written)
                sealed.copyInto(out, written, from, from + n)
                sealed.fill(0)
                written += n
                cursor += n
            }
            chunkIndex++
        }
        return out
    }

    /** Reads exactly [length] bytes or throws [EOFException]. */
    fun readExactly(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n < 0) {
                throw EOFException("Stream ended after $read of $length bytes")
            }
            read += n
        }
        return out
    }

    // -- big-endian field codecs -------------------------------------------

    private fun putU16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value ushr 8).toByte()
        out[offset + 1] = value.toByte()
    }

    private fun putU32(out: ByteArray, offset: Int, value: Long) {
        u32Bytes(value).copyInto(out, offset)
    }

    private fun putU64(out: ByteArray, offset: Int, value: Long) {
        u64Bytes(value).copyInto(out, offset)
    }

    private fun u32Bytes(value: Long): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte(),
    )

    private fun u64Bytes(value: Long): ByteArray {
        val out = ByteArray(8)
        for (i in 7 downTo 0) {
            out[i] = (value ushr ((7 - i) * 8)).toByte()
        }
        return out
    }

    private fun getU16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun getU32(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    private fun getU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }
}
