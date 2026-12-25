package com.aegisvault.app.core.network

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File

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
 * AES-CTR is a stream cipher, so the ciphertext length always equals the
 * plaintext length: `contentLength()` can be answered exactly, which keeps
 * multipart uploads and Render's size limits predictable.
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
) : RequestBody() {

    override fun contentType(): MediaType = contentType

    override fun contentLength(): Long =
        if (length >= 0) length else (file.length() - offset).coerceAtLeast(0)

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        val cipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            javax.crypto.spec.IvParameterSpec(iv),
        )

        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        val limit = contentLength()
        var remaining = limit
        file.inputStream().use { input ->
            // RandomAccessFile would be cleaner, but skipping forward on the
            // plain stream avoids holding a second file handle for the whole
            // (potentially hour-long) upload.
            var toSkip = offset
            while (toSkip > 0) {
                val skipped = input.skip(toSkip)
                if (skipped > 0) {
                    toSkip -= skipped
                    continue
                }
                // Some providers return 0 from skip() before EOF rather than
                // seeking. Fall back to read-and-discard so a part offset still
                // lands correctly instead of throwing on a legitimate stream.
                if (input.read() < 0) {
                    throw java.io.IOException(
                        "Part offset $offset is past the end of ${file.name}",
                    )
                }
                toSkip -= 1
            }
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

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()
    }
}
