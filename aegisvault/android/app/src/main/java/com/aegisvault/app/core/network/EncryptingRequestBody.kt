package com.aegisvault.app.core.network

import com.aegisvault.app.core.crypto.AuthenticatedPayload
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException

/**
 * OkHttp request body that encrypts a file *while* it is being written to the
 * socket.
 *
 * An optional `[offset, offset + length)` window lets the same class upload one
 * part of a split file without copying the part to disk first: the stream is
 * seeked to `offset`, only `length` bytes are read, and only those bytes are
 * encrypted with the part's own IV.
 *
 * Two reasons this beats `encrypt-to-file-then-upload`:
 *  - the ciphertext never exists on disk (a stolen device cannot find it)
 *  - peak disk usage is one plaintext file instead of two
 *
 * Two wire formats share the class:
 *  - **Legacy CTR** (default): AES-256-CTR; ciphertext length equals plaintext
 *    length, so `contentLength()` is answered exactly.
 *  - **Authenticated v2**: when [v2FileNonce] is supplied the body writes one
 *    self-describing segment — 64-byte header, AES-GCM chunks, terminator —
 *    via [AuthenticatedPayload]. `contentLength()` is then the stored
 *    (ciphertext) size. New uploads always use v2; the CTR path remains for
 *    reading nothing new but writing nothing either (kept for callers that
 *    have not migrated and for byte-identical fallback behaviour).
 *
 * Progress callbacks report *plaintext* bytes written in both modes, so
 * callers' whole-file progress math is format-independent.
 */
class EncryptingRequestBody(
    private val file: File,
    private val aesKey: ByteArray,
    private val iv: ByteArray,
    private val contentType: MediaType = OCTET_STREAM,
    private val onProgress: ((bytesWritten: Long) -> Unit)? = null,
    /** Byte offset of this part in the plaintext file. 0 for a whole-file upload. */
    private val offset: Long = 0L,
    /** Byte length of this part. Defaults to "everything after `offset`". */
    private val length: Long = -1L,
    /**
     * Optional pause/cancel gate (upload engine), consulted between chunks.
     * Pausing blocks this writer thread with the connection held open;
     * cancelling fails the write. Null = ungated (every other caller).
     */
    private val gate: TransferGate? = null,
    /**
     * V2 segment identity. Non-null switches the writer to the authenticated
     * segment format; the segment's plaintext is `[offset, offset+length)`.
     */
    private val v2FileNonce: ByteArray? = null,
    /** Whole logical file's plaintext size (v2 AAD/header; cross-checked on read). */
    private val v2TotalPlainSizeBytes: Long = 0L,
    /** This segment's 0-based index within the logical file. */
    private val v2SegmentIndex: Int = 0,
    /** Total segments of the logical file. */
    private val v2TotalParts: Int = 1,
    /** Plaintext chunk size of the segment; the header records it for readers. */
    private val v2ChunkSizeBytes: Int = AuthenticatedPayload.DEFAULT_CHUNK_SIZE,
) : RequestBody() {

    init {
        if (length >= 0) {
            require(offset >= 0) { "offset must not be negative" }
        }
        if (v2FileNonce != null) {
            require(v2FileNonce.size == AuthenticatedPayload.FILE_NONCE_SIZE) {
                "V2 file nonce must be ${AuthenticatedPayload.FILE_NONCE_SIZE} bytes"
            }
            require(v2ChunkSizeBytes in 1..AuthenticatedPayload.MAX_CHUNK_SIZE) {
                "Chunk size $v2ChunkSizeBytes out of bounds"
            }
            require(v2TotalParts >= 1 && v2SegmentIndex in 0 until v2TotalParts) {
                "Segment $v2SegmentIndex of $v2TotalParts is inconsistent"
            }
            require(v2TotalPlainSizeBytes >= 0) { "totalPlainSize must not be negative" }
        }
    }

    /** Plaintext bytes in the `[offset, offset+length)` window. */
    private val windowLength: Long
        get() = if (length >= 0) length else (file.length() - offset).coerceAtLeast(0)

    private fun v2Header(): AuthenticatedPayload.Header = AuthenticatedPayload.Header(
        fileNonce = v2FileNonce!!,
        totalPlainSize = v2TotalPlainSizeBytes,
        segmentIndex = v2SegmentIndex,
        totalParts = v2TotalParts,
        segmentOffset = offset,
        segmentPlainSize = windowLength,
        chunkSize = v2ChunkSizeBytes,
    )

    override fun contentType(): MediaType = contentType

    override fun contentLength(): Long =
        if (v2FileNonce != null) {
            AuthenticatedPayload.storedSize(windowLength, v2ChunkSizeBytes)
        } else {
            windowLength
        }

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        if (v2FileNonce != null) writeV2(sink) else writeLegacyCtr(sink)
    }

    private fun writeV2(sink: BufferedSink) {
        val header = v2Header()
        val headerBytes = AuthenticatedPayload.buildHeader(header)
        sink.write(headerBytes)

        val buffer = ByteArray(header.chunkSize)
        var totalPlain = 0L
        var chunkIndex = 0L
        file.inputStream().use { input ->
            skipFully(input, offset)
            while (chunkIndex <= header.dataChunkCount) {
                // Pause/cancel gate between chunks, exactly as the CTR path:
                // a pause holds this connection open mid-segment.
                gate?.awaitOpen()
                val plainLen = header.dataChunkPlainLength(chunkIndex)
                if (plainLen > 0) {
                    var read = 0
                    while (read < plainLen) {
                        val n = input.read(buffer, read, plainLen - read)
                        if (n < 0) {
                            throw IOException(
                                "File ${file.name} ended after $totalPlain segment bytes, " +
                                    "expected ${header.segmentPlainSize}",
                            )
                        }
                        read += n
                    }
                }
                val sealed = AuthenticatedPayload.encryptChunk(
                    aesKey = aesKey,
                    headerBytes = headerBytes,
                    header = header,
                    chunkIndex = chunkIndex,
                    plain = buffer,
                    plainOffset = 0,
                    plainLength = plainLen,
                )
                sink.write(sealed)
                if (plainLen > 0) {
                    // Bandwidth ceiling after the bytes are on the wire.
                    gate?.acquireBandwidth(plainLen.toLong())
                    totalPlain += plainLen
                    onProgress?.invoke(totalPlain)
                }
                chunkIndex++
            }
            sink.flush()
        }
        onProgress?.invoke(totalPlain)
    }

    private fun writeLegacyCtr(sink: BufferedSink) {
        val cipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            javax.crypto.spec.IvParameterSpec(iv),
        )

        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        val limit = windowLength
        var remaining = limit
        file.inputStream().use { input ->
            skipFully(input, offset)
            while (remaining > 0) {
                // Pause/cancel gate: checked per chunk so a pause takes
                // effect within 64 KB and a resume continues the same
                // keystream exactly where it stopped.
                gate?.awaitOpen()
                val want = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, want)
                if (read < 0) break
                val encrypted = cipher.update(buffer, 0, read) ?: continue
                if (encrypted.isEmpty()) continue
                sink.write(encrypted)
                // Bandwidth ceiling: sleeps outside the gate lock, after the
                // bytes are on the wire, so pause/cancel stay instant.
                gate?.acquireBandwidth(read.toLong())
                total += read
                remaining -= read
                onProgress?.invoke(total)
            }
            val tail = cipher.doFinal() ?: ByteArray(0)
            if (tail.isNotEmpty()) sink.write(tail)
            sink.flush()
        }
        onProgress?.invoke(total)
    }

    /**
     * Skips exactly [toSkip] bytes of plaintext. `InputStream.skip` may
     * return 0 before EOF on some providers, so fall back to read-and-discard
     * rather than throwing on a legitimate stream.
     */
    private fun skipFully(input: java.io.InputStream, toSkip: Long) {
        var remaining = toSkip
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            if (input.read() < 0) {
                throw IOException("Part offset $offset is past the end of ${file.name}")
            }
            remaining -= 1
        }
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()
    }
}
