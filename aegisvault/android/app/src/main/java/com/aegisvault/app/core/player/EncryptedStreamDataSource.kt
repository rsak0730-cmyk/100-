package com.aegisvault.app.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.domain.model.PayloadLayout
import com.aegisvault.app.domain.model.PayloadPart
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Row-scoped `/stream` URL for one segment. `item_id`/`channel_id` make the
 * lookup exact: Telegram message ids repeat across channels, so the bare
 * `/stream/{messageId}` path is only unambiguous within one channel.
 */
internal fun streamUrlFor(baseUrl: String, part: PayloadPart): String {
    val base = baseUrl.trimEnd('/')
    val query = mutableListOf<String>()
    part.itemId?.let { query += "item_id=${Uri.encode(it)}" }
    part.channelId?.let { query += "channel_id=${Uri.encode(it)}" }
    return if (query.isEmpty()) {
        "$base/stream/${part.messageId}"
    } else {
        "$base/stream/${part.messageId}?${query.joinToString("&")}"
    }
}

/**
 * Encodes the ordered segment list of a logical file into one query value.
 * Pure string codec (no Android types) so it is unit-testable off-device;
 * the surrounding URI encoding is applied by the caller.
 *
 * Record: `messageId:ivHex:stored:plain:format:channel:item`, records
 * joined by `;`. Channel/item are percent-encoded so separators inside
 * real values can never shift the fields.
 */
internal object PayloadUriCodec {

    fun encode(parts: List<PayloadPart>): String = parts.joinToString(";") { part ->
        listOf(
            part.messageId.toString(),
            part.ivHex,
            part.storedSizeBytes.toString(),
            part.plainSizeBytes.toString(),
            part.formatCode,
            percentEncode(part.channelId.orEmpty()),
            percentEncode(part.itemId.orEmpty()),
        ).joinToString(":")
    }

    fun decode(raw: String): List<PayloadPart> {
        if (raw.isBlank()) return emptyList()
        return raw.split(";").filter { it.isNotBlank() }.map { record ->
            val fields = record.split(":")
            require(fields.size == 7) { "Malformed stream part record: $record" }
            PayloadPart(
                itemId = percentDecode(fields[6]).ifEmpty { null },
                channelId = percentDecode(fields[5]).ifEmpty { null },
                messageId = fields[0].toLong(),
                ivHex = fields[1],
                storedSizeBytes = fields[2].toLong(),
                plainSizeBytes = fields[3].toLong(),
                format = PayloadFormat.fromWire(fields[4]),
            )
        }
    }

    private fun percentEncode(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '.' || ch == '_' || ch == '-'
            ) {
                out.append(ch)
            } else {
                out.append('%').append("%02X".format(c))
            }
        }
        return out.toString()
    }

    private fun percentDecode(value: String): String {
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3)
                val parsed = hex.toIntOrNull(16)
                if (parsed != null) {
                    bytes += parsed.toByte()
                    i += 3
                    continue
                }
            }
            bytes += c.toString().toByteArray(Charsets.UTF_8)[0]
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * A Media3 [DataSource] that plays *encrypted* remote media without ever
 * writing plaintext to disk, across every segment of a (possibly split,
 * possibly authenticated-v2) logical file.
 *
 * The URI carries the whole ordered part list (`?p=...`, see
 * [PayloadUriCodec]); the AES key is injected through [Factory] and never
 * placed in the URI (URIs are logged by players and leak into bug reports).
 * The legacy single-part URI (`m`/`iv`/`size`) is still accepted.
 *
 * Reads are in *logical plaintext* space: ExoPlayer asks for N bytes at
 * offset K of the file, and this source maps K across segment boundaries
 * (each segment decrypts independently — legacy CTR with its own IV, v2
 * with header-verified GCM chunks) and hands the decoder exactly the
 * plaintext it asked for. Seeking only changes which segment/chunk is
 * fetched; nothing before K is downloaded (beyond 16-byte CTR alignment
 * and, when a proxy strips Range, a discard of the already-fetched head —
 * never decryption from the wrong counter).
 */
class EncryptedStreamDataSource(
    private val httpClient: OkHttpClient,
    /** Resolved per request so a Settings change takes effect without a restart. */
    private val bearer: () -> String,
    /**
     * Resolved on every open/chunk, never captured once: the service can
     * outlive a lock, and a stale key would decrypt ciphertext into garbage
     * that looks like a corrupt file.
     */
    private val aesKey: () -> ByteArray,
    private val baseUrl: () -> String,
) : BaseDataSource(true) {

    private var resolvedUri: Uri? = null
    private var opened = false

    private var parts: List<PayloadPart> = emptyList()
    private var totalPlainSize: Long = 0

    /** Index of the segment currently being served. */
    private var partIndex: Int = -1

    /** Plaintext offset of the next byte to serve, within the current segment. */
    private var localPos: Long = 0

    private var position: Long = 0

    /** Bytes left in the span the player asked for (not in the whole file). */
    private var bytesRemaining: Long = 0

    // Legacy CTR state for the current segment.
    private var legacyResponse: okhttp3.Response? = null
    private var legacyInput: InputStream? = null
    private var legacyCipher: Cipher? = null

    // V2 state for the current segment.
    private var v2Header: AuthenticatedPayload.Header? = null
    private var v2HeaderBytes: ByteArray? = null
    private var v2ChunkIndex: Long = -1
    private var v2Plain: ByteArray? = null
    private var v2PlainPos: Int = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        resolvedUri = dataSpec.uri
        parts = parseParts(dataSpec.uri)
        if (parts.isEmpty()) {
            transferEnded()
            throw IOException("Stream URI carries no parts: ${dataSpec.uri}")
        }
        totalPlainSize = PayloadLayout.totalPlainSize(parts)

        val requestedStart = dataSpec.position
        val requestedLength = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            null
        } else {
            dataSpec.length
        }
        if (requestedStart < 0 || requestedStart >= totalPlainSize) {
            transferEnded()
            throw IOException(
                "Requested position $requestedStart beyond EOF ($totalPlainSize)",
            )
        }
        val located = PayloadLayout.locate(parts, requestedStart)
            ?: run {
                transferEnded()
                throw IOException("No segment owns plaintext offset $requestedStart")
            }

        try {
            openPart(located.index, located.localOffset)
        } catch (io: IOException) {
            closePart()
            transferEnded()
            throw io
        }

        position = requestedStart
        opened = true
        // The length of what was *asked for*, not of everything to the end of
        // the file. ExoPlayer makes bounded requests (an MP4's moov box, a
        // seek, a probe) and trusts the returned length; reporting "to EOF"
        // for a bounded span made it expect bytes the ranged response never
        // contained, so the read ended early and the video never started.
        val available = totalPlainSize - requestedStart
        bytesRemaining = if (requestedLength != null) {
            minOf(requestedLength, available)
        } else {
            available
        }
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened || bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        return when (parts[partIndex].format) {
            PayloadFormat.LEGACY -> readLegacy(buffer, offset, length)
            PayloadFormat.V2 -> readV2(buffer, offset, length)
        }
    }

    override fun getUri(): Uri? = resolvedUri

    override fun close() {
        closePart()
        position = 0
        bytesRemaining = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    // ------------------------------------------------------------------
    // Segment setup
    // ------------------------------------------------------------------

    private fun openPart(index: Int, localOffset: Long) {
        closePart()
        partIndex = index
        localPos = localOffset
        val part = parts[index]
        when (part.format) {
            PayloadFormat.LEGACY -> openLegacyPart(part, localOffset)
            PayloadFormat.V2 -> openV2Part(part, index, localOffset)
        }
    }

    private fun openLegacyPart(part: PayloadPart, localOffset: Long) {
        val iv = try {
            VaultCryptoEngine.fromHex(part.ivHex)
        } catch (bad: IllegalArgumentException) {
            throw IOException("Segment ${part.messageId} has a malformed IV", bad)
        }
        if (iv.size != AesCtrEngine.BLOCK_SIZE) {
            throw IOException("IV must be 16 bytes, got ${iv.size}")
        }

        // Align the HTTP request to whole AES blocks: the keystream can only
        // be positioned on a block boundary. Extra head bytes are decrypted
        // and discarded below.
        val blockIndex = localOffset / AesCtrEngine.BLOCK_SIZE
        val alignedStart = blockIndex * AesCtrEngine.BLOCK_SIZE
        val headSkip = (localOffset - alignedStart).toInt()

        val response = rangedResponse(part, alignedStart, part.storedSizeBytes - 1)
        legacyResponse = response
        val input = response.body?.byteStream()
            ?: run {
                response.close()
                throw IOException("Empty response body")
            }
        legacyInput = input

        if (response.code == 200) {
            // Server/proxy ignored Range: the body starts at segment byte 0,
            // not at alignedStart. Discard the raw ciphertext head BEFORE
            // decrypting — decrypting from byte 0 with a cipher already
            // positioned at block `blockIndex` (the old behaviour) produced
            // garbage for every non-zero seek behind such a proxy.
            discardFully(input, alignedStart)
        }

        legacyCipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(aesKey(), "AES"),
                IvParameterSpec(AesCtrEngine.ivForBlock(iv, blockIndex)),
            )
        }

        if (headSkip > 0) {
            val scratch = ByteArray(headSkip)
            val read = readBody(input, scratch, headSkip)
            if (read < headSkip) throw IOException("Stream ended while aligning to $localOffset")
            legacyCipher!!.update(scratch, 0, read)
        }
    }

    private fun openV2Part(part: PayloadPart, index: Int, localOffset: Long) {
        // The self-describing header comes first (64 stored bytes); every
        // chunk fetch is measured against it, and it must agree with the
        // layout resolved from metadata before any plaintext is released.
        val headerResponse = rangedResponse(part, 0, AuthenticatedPayload.HEADER_SIZE - 1L)
        val headerBytes = try {
            headerResponse.body?.byteStream()?.use { input ->
                // rangedResponse validated any 206 start (here: 0), and a
                // 200 body also starts at 0 — either way the header is first.
                AuthenticatedPayload.readExactly(input, AuthenticatedPayload.HEADER_SIZE)
            } ?: throw IOException("Empty response body")
        } catch (eof: java.io.EOFException) {
            throw IOException("Segment ${part.messageId} is shorter than a v2 header", eof)
        } finally {
            headerResponse.close()
        }
        val header = AuthenticatedPayload.parseHeader(headerBytes)
            ?: throw IOException("Segment ${part.messageId} does not start with a v2 header")
        try {
            AuthenticatedPayload.validateHeaderForPart(
                header = header,
                expectedSegmentIndex = index,
                expectedTotalParts = parts.size,
                expectedSegmentOffset = PayloadLayout.plainOffsetOf(parts, index),
                expectedSegmentPlainSize = part.plainSizeBytes,
                expectedTotalPlainSize = totalPlainSize,
            )
        } catch (bad: IllegalArgumentException) {
            throw IOException(bad.message, bad)
        }
        v2Header = header
        v2HeaderBytes = headerBytes

        val chunkIndex = if (header.dataChunkCount == 0L) header.dataChunkCount
        else localOffset / header.chunkSize
        fetchV2Chunk(part, chunkIndex, localSkip = (localOffset % header.chunkSize).toInt())
    }

    private fun fetchV2Chunk(part: PayloadPart, chunkIndex: Long, localSkip: Int) {
        val header = v2Header ?: throw IOException("V2 segment opened without a header")
        val headerBytes = v2HeaderBytes ?: throw IOException("V2 segment opened without header bytes")
        val storedStart = header.storedOffsetOfChunk(chunkIndex)
        val storedLen = header.storedLengthOfChunk(chunkIndex)

        val response = rangedResponse(part, storedStart, storedStart + storedLen - 1)
        val stored = try {
            response.body?.byteStream()?.use { input ->
                if (response.code == 200) discardFully(input, storedStart)
                AuthenticatedPayload.readExactly(input, storedLen)
            } ?: throw IOException("Empty response body")
        } catch (eof: java.io.EOFException) {
            throw IOException("Segment ${part.messageId} truncated at chunk $chunkIndex", eof)
        } finally {
            response.close()
        }

        val plain = try {
            AuthenticatedPayload.decryptChunk(aesKey(), headerBytes, header, chunkIndex, stored)
        } catch (tag: AEADBadTagException) {
            throw IOException(
                "Authentication failed for segment ${part.messageId} chunk $chunkIndex",
                tag,
            )
        } finally {
            stored.fill(0)
        }
        v2ChunkIndex = chunkIndex
        v2Plain = plain
        v2PlainPos = localSkip.coerceIn(0, plain.size)
        localPos = if (header.isTerminator(chunkIndex)) {
            header.segmentPlainSize
        } else {
            chunkIndex * header.chunkSize + v2PlainPos
        }
    }

    // ------------------------------------------------------------------
    // Reads
    // ------------------------------------------------------------------

    private fun readLegacy(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
            val part = parts[partIndex]
            val partRemaining = part.plainSizeBytes - localPos
            if (partRemaining <= 0L) {
                val next = PayloadLayout.nextNonEmpty(parts, partIndex)
                    ?: return C.RESULT_END_OF_INPUT
                openPart(next.index, 0)
                continue
            }
            val toRead = minOf(length.toLong(), partRemaining, bytesRemaining).toInt()
            val ciphertext = ByteArray(toRead)
            val input = legacyInput ?: return C.RESULT_END_OF_INPUT
            val read = readBody(input, ciphertext, toRead)
            if (read <= 0) return C.RESULT_END_OF_INPUT
            val plain = legacyCipher?.update(ciphertext, 0, read)
                ?: return C.RESULT_END_OF_INPUT
            if (plain.isEmpty()) return C.RESULT_END_OF_INPUT
            System.arraycopy(plain, 0, buffer, offset, plain.size)
            localPos += plain.size
            position += plain.size
            bytesRemaining -= plain.size
            bytesTransferred(plain.size.toLong())
            return plain.size
        }
    }

    private fun readV2(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
            val plain = v2Plain
            if (plain == null || v2PlainPos >= plain.size) {
                if (!advanceV2()) return C.RESULT_END_OF_INPUT
                continue
            }
            val n = minOf(
                length,
                plain.size - v2PlainPos,
                bytesRemaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
            System.arraycopy(plain, v2PlainPos, buffer, offset, n)
            v2PlainPos += n
            localPos += n
            position += n
            bytesRemaining -= n
            bytesTransferred(n.toLong())
            return n
        }
    }

    /**
     * Moves to the next chunk of the current v2 segment (the terminator
     * verifies as an empty chunk, then the following segment opens).
     * Returns false at logical EOF.
     */
    private fun advanceV2(): Boolean {
        val header = v2Header ?: return false
        val nextChunk = v2ChunkIndex + 1
        if (nextChunk <= header.dataChunkCount) {
            fetchV2Chunk(parts[partIndex], nextChunk, localSkip = 0)
            return true
        }
        val next = PayloadLayout.nextNonEmpty(parts, partIndex) ?: return false
        openPart(next.index, 0)
        return true
    }

    // ------------------------------------------------------------------
    // HTTP + stream helpers
    // ------------------------------------------------------------------

    /**
     * GETs `[start, endInclusive]` of one segment. A 206 must start exactly
     * at [start]; a 200 means Range was ignored and the caller discards the
     * head bytes itself (the returned response is positioned at byte 0).
     */
    private fun rangedResponse(
        part: PayloadPart,
        start: Long,
        endInclusive: Long,
    ): okhttp3.Response {
        val request = Request.Builder()
            .url(streamUrlFor(baseUrl(), part))
            .header("Authorization", bearer())
            .header("Range", "bytes=$start-$endInclusive")
            .header("Accept-Encoding", "identity")
            .build()
        val response = try {
            httpClient.newCall(request).execute()
        } catch (io: IOException) {
            throw io
        }
        if (!response.isSuccessful) {
            response.close()
            throw IOException("Stream request failed with HTTP ${response.code}")
        }
        when (response.code) {
            206 -> {
                val contentRange = response.header("Content-Range")
                val returnedStart = contentRange
                    ?.substringAfter(' ', "")
                    ?.substringBefore('/')
                    ?.substringBefore('-')
                    ?.toLongOrNull()
                if (returnedStart == null || returnedStart != start) {
                    response.close()
                    throw IOException(
                        "Server returned range $returnedStart, expected $start",
                    )
                }
            }

            200 -> Unit // Range ignored; caller discards `start` raw bytes.

            else -> {
                response.close()
                throw IOException("Unexpected HTTP ${response.code}")
            }
        }
        return response
    }

    private fun parseParts(uri: Uri): List<PayloadPart> {
        val encoded = uri.getQueryParameter("p")
        if (!encoded.isNullOrBlank()) {
            return try {
                PayloadUriCodec.decode(encoded)
            } catch (bad: IllegalArgumentException) {
                throw IOException("Malformed stream URI parts", bad)
            }
        }
        // Legacy single-segment URI (pre-multi-part builds).
        val messageId = uri.getQueryParameter("m")?.toLongOrNull()
            ?: throw IOException("Missing message id for $uri")
        val ivHex = uri.getQueryParameter("iv")
            ?: throw IOException("Missing IV for $uri")
        val size = uri.getQueryParameter("size")?.toLongOrNull()
            ?: throw IOException("Missing size for $uri")
        return listOf(
            PayloadPart(
                messageId = messageId,
                ivHex = ivHex,
                storedSizeBytes = size,
                plainSizeBytes = size,
                format = PayloadFormat.LEGACY,
            ),
        )
    }

    private fun closePart() {
        try {
            legacyInput?.close()
        } catch (_: IOException) {
            // Ignore: the connection is being torn down anyway.
        }
        legacyInput = null
        legacyResponse?.close()
        legacyResponse = null
        legacyCipher = null
        v2Header = null
        v2HeaderBytes = null
        v2Plain = null
        v2PlainPos = 0
        v2ChunkIndex = -1
    }

    private fun readBody(input: InputStream, target: ByteArray, length: Int): Int {
        var read = 0
        while (read < length) {
            val n = input.read(target, read, length - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    /** Discards exactly [count] raw (still-encrypted) bytes from [input]. */
    private fun discardFully(input: InputStream, count: Long) {
        if (count <= 0) return
        val scratch = ByteArray(DISCARD_BUFFER)
        var remaining = count
        while (remaining > 0) {
            val want = minOf(scratch.size.toLong(), remaining).toInt()
            val n = input.read(scratch, 0, want)
            if (n < 0) {
                throw IOException("Stream ended while discarding $count head bytes")
            }
            remaining -= n
        }
    }

    /** Creates data sources; the key stays out of the URI. */
    class Factory(
        private val httpClient: OkHttpClient,
        /** Resolved per request so a Settings change takes effect without a restart. */
        private val bearer: () -> String,
        /**
         * Resolved on every open, never captured once: the service can outlive
         * a lock, and a stale key would decrypt ciphertext into garbage that
         * looks like a corrupt file.
         */
        private val aesKey: () -> ByteArray,
        private val baseUrl: () -> String,
    ) : DataSource.Factory {

        override fun createDataSource(): EncryptedStreamDataSource =
            EncryptedStreamDataSource(httpClient, bearer, aesKey, baseUrl)

        companion object {
            /** Multi-part stream URI: the whole logical file, in order. */
            fun uriFor(parts: List<PayloadPart>): Uri =
                Uri.parse("aegisvault-stream://item").buildUpon()
                    .appendQueryParameter("p", PayloadUriCodec.encode(parts))
                    .build()

            /** Legacy single-segment URI, kept for existing callers/tests. */
            fun uriFor(messageId: Long, ivHex: String, sizeBytes: Long): Uri =
                uriFor(
                    listOf(
                        PayloadPart(
                            messageId = messageId,
                            ivHex = ivHex,
                            storedSizeBytes = sizeBytes,
                            plainSizeBytes = sizeBytes,
                            format = PayloadFormat.LEGACY,
                        ),
                    ),
                )
        }
    }

    private companion object {
        const val DISCARD_BUFFER = 8192
    }
}
