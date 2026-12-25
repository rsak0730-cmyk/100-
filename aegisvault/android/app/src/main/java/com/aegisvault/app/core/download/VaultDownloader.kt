package com.aegisvault.app.core.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext

/**
 * Streams an encrypted blob out of `/stream/:messageId`, decrypts it on the fly
 * and writes the plaintext straight into `Downloads/AegisVault/`.
 *
 * ## Why chunked
 *
 * A 900 MB video cannot be decrypted into a `ByteArray`. The pipeline here is:
 *
 * ```
 * HTTP body (ciphertext, 64 KB at a time)
 *   -> Cipher.update()      (AES-256-CTR, keystream continues across chunks)
 *   -> OutputStream         (MediaStore Downloads, no temp file)
 * ```
 *
 * Memory use is constant regardless of file size, and nothing plaintext is ever
 * written to app storage — the bytes go directly into the public Downloads
 * collection, which is the user's own storage area.
 *
 * ## Cancellation
 *
 * [download] is a suspend function that checks for cancellation between chunks.
 * When the caller cancels, the partially written MediaStore entry is deleted so
 * the Downloads folder is never left with a corrupt half-file.
 */
class VaultDownloader(
    private val context: Context,
    private val httpClient: OkHttpClient,
    /**
     * SAF tree URI the user chose as the download destination, or null for
     * the default MediaStore Downloads/AegisVault. Read per download so a
     * change in the Download center applies to the next transfer.
     */
    private val treeUriProvider: () -> String? = { null },
) {

    /** Live state of one download, emitted from a background thread. */
    data class Progress(
        val bytesWritten: Long,
        val totalBytes: Long,
        /** Fraction complete, 0..1. */
        val fraction: Float,
        /** Smoothed throughput in bytes/second. */
        val bytesPerSecond: Long,
        val fileName: String,
        /** Seconds left at the current speed; -1 when unknown (no speed yet). */
        val etaSeconds: Long = -1,
    ) {
        val megabytesPerSecond: Double
            get() = bytesPerSecond / (1024.0 * 1024.0)

        val megabytesWritten: Double
            get() = bytesWritten / (1024.0 * 1024.0)

        val megabytesTotal: Double
            get() = totalBytes / (1024.0 * 1024.0)
    }

    /**
     * One ciphertext part of a download: its Telegram message, CTR IV and
     * plaintext length. Whole files are a one-element list (see [download]).
     *
     * [sizeBytes] is the stored (ciphertext) length; [plainSizeBytes] is this
     * segment's plaintext length. They are equal for legacy CTR parts and
     * differ for authenticated v2 segments (header + chunk tags), whose
     * decryption verifies every chunk before releasing plaintext.
     * [channelId]/[itemId] scope the stream URL to the exact row — Telegram
     * message ids repeat across channels.
     */
    data class PartRef(
        val messageId: Long,
        val ivHex: String,
        /** Stored ciphertext length of this part. */
        val sizeBytes: Long,
        /** Plaintext length of this part (defaults to the stored length). */
        val plainSizeBytes: Long = sizeBytes,
        val format: PayloadFormat = PayloadFormat.LEGACY,
        val channelId: String? = null,
        val itemId: String? = null,
    )

    /** A file that finished downloading and is visible in Downloads. */
    data class Result(
        val uri: Uri,
        val fileName: String,
        val bytes: Long,
        val mimeType: String,
    )

    /**
     * Downloads and decrypts one whole-file item.
     *
     * Thin wrapper over [downloadParts] with a single part; kept so existing
     * callers (and their progress semantics) are unchanged.
     *
     * @param messageId Telegram message id of the ciphertext blob.
     * @param ivHex the 16-byte AES-CTR IV as hex.
     * @param aesKey the vault payload key.
     * @param totalBytes plaintext length, used for progress and to stop early.
     * @param fileName name to show in Downloads; the extension is preserved.
     * @param mimeType MIME type for the MediaStore row and the share intent.
     * @param bearerProvider resolved lazily so a settings change mid-session is
     *        picked up and the token never sits in a captured string.
     * @param baseUrlProvider resolved per download for the same reason.
     * @param onProgress invoked on `Dispatchers.IO` roughly every 64 KB.
     * @param gate optional pause/cancel/policy gate, consulted between chunks
     *        (download engine); null = ungated one-shot calls.
     */
    suspend fun download(
        messageId: Long,
        ivHex: String,
        aesKey: ByteArray,
        totalBytes: Long,
        fileName: String,
        mimeType: String,
        bearerProvider: () -> String,
        baseUrlProvider: () -> String,
        onProgress: (Progress) -> Unit,
        gate: TransferGate? = null,
        plainSizeBytes: Long = totalBytes,
        format: PayloadFormat = PayloadFormat.LEGACY,
        channelId: String? = null,
        itemId: String? = null,
    ): Result = downloadParts(
        parts = listOf(
            PartRef(messageId, ivHex, totalBytes, plainSizeBytes, format, channelId, itemId),
        ),
        aesKey = aesKey,
        fileName = fileName,
        mimeType = mimeType,
        bearerProvider = bearerProvider,
        baseUrlProvider = baseUrlProvider,
        onProgress = onProgress,
        gate = gate,
    )

    /**
     * Downloads and decrypts a (possibly split) file part by part.
     *
     * Split uploads store each part as its own Telegram document under its
     * own CTR IV, so reassembly is: fetch part, decrypt with that part's IV,
     * append the plaintext, repeat in order. Each part gets a fresh [Cipher]
     * (CTR keystream state must never carry across an IV boundary) and is
     * length-checked before the next part starts, so a dropped connection
     * mid-file fails the whole download instead of leaving a silently
     * truncated file. Any failure — HTTP, truncation, cancellation — deletes
     * the pending MediaStore entry.
     *
     * @param parts ciphertext parts in file order.
     * @param onProgress reports whole-file bytes/fraction (summed across
     *   parts), invoked on `Dispatchers.IO` roughly every 64 KB.
     * @param gate optional pause/cancel/policy gate (download engine),
     *        consulted between chunks; a cancelled gate fails the download
     *        and the pending MediaStore entry is deleted as usual.
     */
    suspend fun downloadParts(
        parts: List<PartRef>,
        aesKey: ByteArray,
        fileName: String,
        mimeType: String,
        bearerProvider: () -> String,
        baseUrlProvider: () -> String,
        onProgress: (Progress) -> Unit,
        gate: TransferGate? = null,
    ): Result = withContext(Dispatchers.IO) {
        require(aesKey.size == 32) { "AES-256 needs a 32-byte key" }
        require(parts.isNotEmpty()) { "No parts to download" }
        // Progress and the finishEntry byte count are plaintext totals:
        // for legacy CTR parts plain == stored, for v2 stored is larger.
        val grandTotal = parts.sumOf { it.plainSizeBytes }

        val safeName = sanitizeFileName(fileName)
        val pending = createPendingEntry(safeName, mimeType)
        val uri = pending.uri

        try {
            // Hoisted out of the `use` block: the byte count has to survive the
            // output being closed, because it is what we report to MediaStore.
            var writtenBytes = 0L

            val output = openOutputStream(uri)
                ?: throw IOException("Could not open $uri for writing")
            val downloadContext = coroutineContext
            output.use { out ->
                var segmentPlainOffset = 0L
                parts.forEachIndexed { position, part ->
                    val request = Request.Builder()
                        .url(streamUrl(baseUrlProvider(), part))
                        .header("Authorization", bearerProvider())
                        .header("Accept-Encoding", "identity")
                        .build()

                    val resp = httpClient.newCall(request).execute()
                    resp.use {
                        if (!resp.isSuccessful) {
                            val where = if (parts.size > 1) " on part ${position + 1}/${parts.size}" else ""
                            throw IOException("Stream failed with HTTP ${resp.code}$where")
                        }
                        val body = resp.body ?: throw IOException("Empty response body")
                        val declared = body.contentLength().takeIf { it > 0 }

                        val partWritten = when (part.format) {
                            PayloadFormat.LEGACY -> {
                                val iv = VaultCryptoEngine.fromHex(part.ivHex)
                                require(iv.size == AesCtrEngine.BLOCK_SIZE) { "Part IV must be 16 bytes" }
                                val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
                                    init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
                                }
                                val pumped = pump(
                                    cipher = cipher,
                                    input = body.byteStream(),
                                    output = out,
                                    baseWritten = writtenBytes,
                                    grandTotal = grandTotal,
                                    isLastPart = position == parts.lastIndex,
                                    fileName = safeName,
                                    onProgress = onProgress,
                                    gate = gate,
                                )
                                // A short read means the connection dropped mid-part.
                                // Succeeding here would hand the user a file whose tail
                                // is simply missing, in CTR indistinguishable from a
                                // corrupt file. The declared length wins when the
                                // server sent one (it is the length Telegram actually
                                // holds); otherwise the part's recorded size is the
                                // check. Either way the whole download fails, never
                                // just the rest of the file.
                                val expected = declared ?: part.sizeBytes
                                if (expected > 0 && pumped != expected) {
                                    val where = if (parts.size > 1) "part ${position + 1}/${parts.size}: " else ""
                                    throw IOException("Truncated download: ${where}got $pumped of $expected bytes")
                                }
                                pumped
                            }

                            PayloadFormat.V2 -> {
                                // The stored size Telegram holds must be the
                                // recorded segment size before any plaintext
                                // is trusted; chunk tags then authenticate
                                // the content itself (decryptSegment throws
                                // without releasing unverified bytes).
                                if (declared != null && declared != part.sizeBytes) {
                                    val where = if (parts.size > 1) "part ${position + 1}/${parts.size}: " else ""
                                    throw IOException(
                                        "${where}stored size $declared does not match the recorded ${part.sizeBytes}",
                                    )
                                }
                                var plainWritten = 0L
                                val counting = object : OutputStream() {
                                    override fun write(b: Int) {
                                        out.write(b)
                                        plainWritten++
                                    }

                                    override fun write(b: ByteArray, off: Int, len: Int) {
                                        out.write(b, off, len)
                                        plainWritten += len
                                    }

                                    override fun flush() = out.flush()
                                }
                                var windowStart = System.currentTimeMillis()
                                var windowBytes = 0L
                                var smoothed = 0L
                                fun report(final: Boolean) {
                                    val total = writtenBytes + plainWritten
                                    onProgress(
                                        Progress(
                                            bytesWritten = total,
                                            totalBytes = if (grandTotal > 0) grandTotal else total,
                                            fraction = when {
                                                grandTotal > 0 ->
                                                    (total.toFloat() / grandTotal).coerceIn(0f, 1f)
                                                final && position == parts.lastIndex -> 1f
                                                else -> 0f
                                            },
                                            bytesPerSecond = smoothed,
                                            fileName = safeName,
                                            etaSeconds = if (smoothed > 0L && grandTotal > total) {
                                                (grandTotal - total) / smoothed
                                            } else {
                                                -1L
                                            },
                                        ),
                                    )
                                }
                                val written = AuthenticatedPayload.decryptSegment(
                                    input = body.byteStream(),
                                    aesKey = aesKey,
                                    expectedSegmentIndex = position,
                                    expectedTotalParts = parts.size,
                                    expectedSegmentOffset = segmentPlainOffset,
                                    expectedSegmentPlainSize = part.plainSizeBytes,
                                    expectedTotalPlainSize = grandTotal,
                                    output = counting,
                                    onChunkPlain = { chunkBytes ->
                                        downloadContext.ensureActive()
                                        gate?.awaitOpen()
                                        gate?.acquireBandwidth(chunkBytes.toLong())
                                        windowBytes += chunkBytes
                                        val now = System.currentTimeMillis()
                                        val elapsed = now - windowStart
                                        if (elapsed >= SPEED_WINDOW_MS) {
                                            val instant = (windowBytes * 1000L) /
                                                elapsed.coerceAtLeast(1L)
                                            smoothed = if (smoothed == 0L) instant
                                            else (smoothed * 2 + instant) / 3
                                            windowStart = now
                                            windowBytes = 0L
                                            report(final = false)
                                        }
                                    },
                                )
                                report(final = true)
                                written
                            }
                        }
                        writtenBytes += partWritten
                    }
                    segmentPlainOffset += part.plainSizeBytes
                }
            }

            finishEntry(pending, safeName, mimeType, writtenBytes)
            Result(uri, safeName, writtenBytes, mimeType)
        } catch (t: Throwable) {
            // Never leave a half-written file in the user's Downloads folder.
            runCatching { context.contentResolver.delete(uri, null, null) }
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "download failed for $safeName", t)
            throw t
        }
    }

    /** Row-scoped stream URL: item/channel disambiguate repeated message ids. */
    private fun streamUrl(baseUrl: String, part: PartRef): String {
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
     * Streams `input` through `cipher` into `output`; returns the plaintext
     * bytes written for THIS part. Progress is reported against the whole
     * file: [baseWritten] is every previous part's plaintext and [grandTotal]
     * the reassembled size (0 when unknown).
     */
    private suspend fun pump(
        cipher: Cipher,
        input: java.io.InputStream,
        output: OutputStream,
        baseWritten: Long,
        grandTotal: Long,
        isLastPart: Boolean,
        fileName: String,
        onProgress: (Progress) -> Unit,
        gate: TransferGate? = null,
    ): Long {
        val buffer = ByteArray(CHUNK)
        var written = 0L
        var windowStart = System.currentTimeMillis()
        var windowBytes = 0L
        var smoothed = 0L

        fun report(final: Boolean) {
            val total = baseWritten + written
            onProgress(
                Progress(
                    bytesWritten = total,
                    totalBytes = if (grandTotal > 0) grandTotal else total,
                    fraction = when {
                        grandTotal > 0 -> (total.toFloat() / grandTotal).coerceIn(0f, 1f)
                        // Unknown size: only the last part may claim 100% —
                        // an intermediate part reporting 1f would lie about
                        // a split file that is nowhere near done.
                        final && isLastPart -> 1f
                        else -> 0f
                    },
                    bytesPerSecond = smoothed,
                    fileName = fileName,
                    etaSeconds = if (smoothed > 0L && grandTotal > total) {
                        (grandTotal - total) / smoothed
                    } else {
                        -1L
                    },
                ),
            )
        }

        while (true) {
            // Cooperative cancellation: between 64 KB chunks is frequent enough
            // that Cancel feels instant, and it costs nothing when never used.
            coroutineContext.ensureActive()

            // Pause/policy gate (download engine): blocks this IO thread while
            // paused or while Wi-Fi/charging constraints are unmet; a cancelled
            // gate throws IOException, which the caller turns into a deleted
            // pending entry — never a half-written visible file.
            gate?.awaitOpen()

            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue

            val plain = cipher.update(buffer, 0, read)
            if (plain != null && plain.isNotEmpty()) {
                output.write(plain)
                written += plain.size
                windowBytes += plain.size
                // Bandwidth ceiling after the write (see EncryptingRequestBody).
                gate?.acquireBandwidth(plain.size.toLong())
            }

            val now = System.currentTimeMillis()
            val elapsed = now - windowStart
            if (elapsed >= SPEED_WINDOW_MS) {
                val instant = (windowBytes * 1000L) / elapsed.coerceAtLeast(1L)
                // Exponential moving average keeps the MB/s readout from jittering.
                smoothed = if (smoothed == 0L) instant else (smoothed * 2 + instant) / 3
                windowStart = now
                windowBytes = 0L
                report(final = false)
            }
        }

        val tail = cipher.doFinal()
        if (tail != null && tail.isNotEmpty()) {
            output.write(tail)
            written += tail.size
        }
        output.flush()

        report(final = true)

        // Must be an explicit `return`: a bare trailing expression after a
        // Unit-returning call reads as unreachable-by-type, not as a result.
        return written
    }

    // ------------------------------------------------------------------
    // MediaStore plumbing
    // ------------------------------------------------------------------

    private data class PendingEntry(val uri: Uri, val isMediaStore: Boolean)

    /**
     * Creates the destination row with `IS_PENDING = 1` (API 29+) so no other app
     * can see a partially written file. On API 26–28 there is no pending flag,
     * so the row is written directly; the delete-on-failure path covers that.
     */
    private fun createPendingEntry(fileName: String, mimeType: String): PendingEntry {
        // SAF destination picked in the Download center: create the document
        // inside the user's tree. No IS_PENDING equivalent exists there, so
        // the partial file is visible while downloading (deleted on any
        // failure, like the MediaStore path) — the trade for writing where
        // the user actually asked us to write.
        val treeUriString = treeUriProvider()?.takeIf { it.isNotBlank() }
        if (treeUriString != null) {
            val resolver = context.contentResolver
            val treeUri = Uri.parse(treeUriString)
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val docMime = mimeType.takeIf { it.isNotBlank() && it != "*/*" }
                ?: "application/octet-stream"
            val uri = DocumentsContract.createDocument(resolver, parentUri, docMime, fileName)
                ?: throw IOException("The chosen folder refused to create $fileName")
            return PendingEntry(uri, isMediaStore = false)
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            // Pre-Q has no Downloads collection in MediaStore; fall back to the
            // legacy external storage path and a file:// row.
            MediaStore.Files.getContentUri("external")
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                put(
                    MediaStore.MediaColumns.DATA,
                    "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)}" +
                        "/$SUBDIR/$fileName",
                )
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values)
            ?: throw IOException("MediaStore refused to create $fileName")
        return PendingEntry(uri, isMediaStore = true)
    }

    private fun openOutputStream(uri: Uri): OutputStream? =
        context.contentResolver.openOutputStream(uri, "w")

    /** Clears the pending flag so the entry becomes visible to other apps. */
    private fun finishEntry(pending: PendingEntry, fileName: String, mimeType: String, bytes: Long) {
        // SAF documents are visible immediately and carry their own size;
        // only the MediaStore pending flag needs clearing.
        if (!pending.isMediaStore) {
            Log.i(TAG, "saved $fileName ($bytes bytes, $mimeType) to the chosen folder")
            return
        }
        val uri = pending.uri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.SIZE, bytes)
            }
            runCatching { context.contentResolver.update(uri, values, null, null) }
        }
        Log.i(TAG, "saved $fileName ($bytes bytes, $mimeType) to Downloads/$SUBDIR")
    }

    /** Strips path separators and control characters so a name cannot escape the folder. */
    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace('/', '_')
            .replace('\\', '_')
            .filter { it.code >= 0x20 }
            .trim()
            .takeLast(MAX_NAME)
            .ifBlank { "aegisvault-${System.currentTimeMillis()}" }
        return cleaned
    }

    /** MIME type derived from the extension when the item has none. */
    fun mimeFor(fileName: String, fallback: String?): String {
        if (!fallback.isNullOrBlank() && fallback != "application/octet-stream") return fallback
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt", "md" -> "text/plain"
            "json" -> "application/json"
            else -> "application/octet-stream"
        }
    }

    companion object {
        private const val TAG = "VaultDownloader"
        private const val SUBDIR = "AegisVault"

        /** 64 KB: the sweet spot between syscall overhead and memory pressure. */
        const val CHUNK = 64 * 1024

        private const val SPEED_WINDOW_MS = 250L
        private const val MAX_NAME = 120
    }
}
