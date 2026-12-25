package com.aegisvault.app.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A Media3 [androidx.media3.datasource.DataSource] that plays *encrypted*
 * remote video/audio without ever writing plaintext to disk.
 *
 * For each read:
 * ```
 * ExoPlayer asks for N bytes at offset K
 *   -> HTTP GET /stream/:messageId   Range: bytes=K-(K+N-1)
 *   -> server answers 206 with exactly those ciphertext bytes
 *   -> AES-256-CTR keystream positioned at counter block K/16
 *   -> bytes XORed and handed to the decoder
 * ```
 *
 * AES-CTR is a seekable stream cipher, so `isRandomAccess = true` and precise
 * seeking only changes the Range header and counter block. Nothing earlier in
 * the file needs to be downloaded.
 *
 * Internal URI: `aegisvault-stream://item?m=<messageId>&iv=<hex>&size=<bytes>`
 * The AES key is injected through [Factory] and never placed in the URI
 * (URIs are logged by players and leak into bug reports).
 */
class EncryptedStreamDataSource(
    private val httpClient: OkHttpClient,
    /** Resolved per request so a Settings change takes effect without a restart. */
    private val bearer: () -> String,
    /**
     * Resolved on every open, never captured once: the service can outlive a
     * lock, and a stale key would decrypt ciphertext into garbage that looks
     * like a corrupt file.
     */
    private val aesKey: () -> ByteArray,
    private val baseUrl: () -> String,
) : BaseDataSource(true) {

    private var resolvedUri: Uri? = null
    private var response: okhttp3.Response? = null
    private var input: InputStream? = null
    private var cipher: Cipher? = null

    private var messageId: Long = 0
    private var totalSize: Long = 0
    private var position: Long = 0
    private var opened = false

    /** Bytes left in the span the player asked for (not in the whole file). */
    private var bytesRemaining: Long = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        resolvedUri = dataSpec.uri

        messageId = dataSpec.uri.getQueryParameter("m")?.toLongOrNull()
            ?: throw IOException("Missing message id for $dataSpec")
        val ivHex = dataSpec.uri.getQueryParameter("iv")
            ?: throw IOException("Missing IV for $dataSpec")
        val iv = VaultCryptoEngine.fromHex(ivHex)
        if (iv.size != AesCtrEngine.BLOCK_SIZE) {
            throw IOException("IV must be 16 bytes, got ${iv.size}")
        }

        val requestedStart = dataSpec.position
        val requestedLength = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            // Ask for "everything from here" and let the server decide.
            null
        } else {
            dataSpec.length
        }

        // Align the HTTP request to whole AES blocks: the keystream can only be
        // positioned on a block boundary, and aligning keeps the read loop
        // completely branch-free. Extra head bytes are decrypted and discarded.
        val blockIndex = requestedStart / AesCtrEngine.BLOCK_SIZE
        val alignedStart = blockIndex * AesCtrEngine.BLOCK_SIZE
        val headSkip = (requestedStart - alignedStart).toInt()

        val rangeEnd = requestedLength?.let { alignedStart + headSkip + it - 1 }
        val rangeHeader = buildString {
            append("bytes=")
            append(alignedStart)
            append('-')
            if (rangeEnd != null) append(rangeEnd)
        }

        val request = Request.Builder()
            .url("${baseUrl().trimEnd('/')}/stream/$messageId")
            .header("Authorization", bearer())
            .header("Range", rangeHeader)
            .header("Accept-Encoding", "identity")
            .build()

        val httpResponse = try {
            httpClient.newCall(request).execute()
        } catch (io: IOException) {
            transferEnded()
            throw io
        }

        if (!httpResponse.isSuccessful) {
            httpResponse.close()
            transferEnded()
            throw IOException("Stream request failed with HTTP ${httpResponse.code}")
        }

        val contentRange = httpResponse.header("Content-Range")
        when {
            httpResponse.code == 206 && contentRange != null -> {
                val spec = contentRange.substringAfter(' ', "").substringBefore('/')
                val start = spec.substringBefore('-').toLongOrNull()
                val size = contentRange.substringAfter('/', "").toLongOrNull() ?: -1L
                if (start == null || size < 0) {
                    httpResponse.close()
                    transferEnded()
                    throw IOException("Malformed Content-Range: $contentRange")
                }
                if (start != alignedStart) {
                    httpResponse.close()
                    transferEnded()
                    throw IOException("Server returned range $start, expected $alignedStart")
                }
                totalSize = size
            }

            httpResponse.code == 200 -> {
                // Server ignored Range (e.g. a proxy stripped it). Fall back to
                // skipping forward manually; correctness over efficiency.
                totalSize = httpResponse.header("Content-Length")?.toLongOrNull() ?: -1L
            }

            else -> {
                httpResponse.close()
                transferEnded()
                throw IOException("Unexpected HTTP ${httpResponse.code}")
            }
        }
        if (totalSize < 0) {
            httpResponse.close()
            transferEnded()
            throw IOException("Server did not report the blob size")
        }
        if (requestedStart >= totalSize) {
            httpResponse.close()
            transferEnded()
            throw IOException("Requested position $requestedStart beyond EOF ($totalSize)")
        }

        response = httpResponse
        input = httpResponse.body?.byteStream()
            ?: run {
                httpResponse.close()
                transferEnded()
                throw IOException("Empty response body")
            }

        cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(aesKey(), "AES"),
                IvParameterSpec(AesCtrEngine.ivForBlock(iv, blockIndex)),
            )
        }

        // Discard `headSkip` decrypted bytes so the next byte returned to the
        // player is exactly `requestedStart`.
        if (headSkip > 0) {
            val scratch = ByteArray(headSkip)
            val read = readBody(scratch, headSkip)
            if (read < headSkip) {
                close()
                throw IOException("Stream ended while aligning to $requestedStart")
            }
            cipher!!.update(scratch, 0, read)
        }

        position = requestedStart
        opened = true
        // The length of what was *asked for*, not of everything to the end of the
        // file. ExoPlayer makes bounded requests (an MP4's moov box, a seek, a
        // probe) and trusts the returned length; reporting "to EOF" for a bounded
        // span made it expect bytes the ranged response never contained, so the
        // read ended early and the video never started. MP3 playback only makes
        // unbounded requests, which is why music worked and video did not.
        val available = totalSize - requestedStart
        bytesRemaining = if (requestedLength != null) minOf(requestedLength, available) else available
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) return C.RESULT_END_OF_INPUT
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val ciphertext = ByteArray(toRead)
        val read = readBody(ciphertext, toRead)
        if (read <= 0) return C.RESULT_END_OF_INPUT

        val plain = cipher?.update(ciphertext, 0, read) ?: return C.RESULT_END_OF_INPUT
        if (plain.isEmpty()) return C.RESULT_END_OF_INPUT
        System.arraycopy(plain, 0, buffer, offset, plain.size)
        position += read
        bytesRemaining -= read
        bytesTransferred(read)
        return plain.size
    }

    override fun getUri(): Uri? = resolvedUri

    override fun close() {
        try {
            input?.close()
        } catch (_: IOException) {
            // Ignore: the connection is being torn down anyway.
        }
        input = null
        response?.close()
        response = null
        cipher = null
        position = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun readBody(target: ByteArray, length: Int): Int {
        val stream = input ?: return -1
        var read = 0
        while (read < length) {
            val n = stream.read(target, read, length - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    /** Creates data sources for one item; the key stays out of the URI. */
    class Factory(
        private val httpClient: OkHttpClient,
        /** Resolved per request so a Settings change takes effect without a restart. */
    private val bearer: () -> String,
        /**
     * Resolved on every open, never captured once: the service can outlive a
     * lock, and a stale key would decrypt ciphertext into garbage that looks
     * like a corrupt file.
     */
    private val aesKey: () -> ByteArray,
        private val baseUrl: () -> String,
    ) : androidx.media3.datasource.DataSource.Factory {

        override fun createDataSource(): EncryptedStreamDataSource =
            EncryptedStreamDataSource(httpClient, bearer, aesKey, baseUrl)

        companion object {
            fun uriFor(messageId: Long, ivHex: String, sizeBytes: Long): Uri =
                Uri.parse("aegisvault-stream://item").buildUpon()
                    .appendQueryParameter("m", messageId.toString())
                    .appendQueryParameter("iv", ivHex)
                    .appendQueryParameter("size", sizeBytes.toString())
                    .build()
        }
    }
}
