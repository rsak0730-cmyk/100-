package com.aegisvault.app.core.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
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
    ) {
        val megabytesPerSecond: Double
            get() = bytesPerSecond / (1024.0 * 1024.0)

        val megabytesWritten: Double
            get() = bytesWritten / (1024.0 * 1024.0)

        val megabytesTotal: Double
            get() = totalBytes / (1024.0 * 1024.0)
    }

    /** A file that finished downloading and is visible in Downloads. */
    data class Result(
        val uri: Uri,
        val fileName: String,
        val bytes: Long,
        val mimeType: String,
    )

    /**
     * Downloads and decrypts one item.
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
    ): Result = withContext(Dispatchers.IO) {
        require(aesKey.size == 32) { "AES-256 needs a 32-byte key" }
        val iv = VaultCryptoEngine.fromHex(ivHex)
        require(iv.size == AesCtrEngine.BLOCK_SIZE) { "IV must be 16 bytes" }

        val safeName = sanitizeFileName(fileName)
        val pending = createPendingEntry(safeName, mimeType)
        val uri = pending.uri

        try {
            val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
            }

            val request = Request.Builder()
                .url("${baseUrlProvider().trimEnd('/')}/stream/$messageId")
                .header("Authorization", bearerProvider())
                .header("Accept-Encoding", "identity")
                .build()

            // Hoisted out of the `use` block: the byte count has to survive the
            // response being closed, because it is what we report to MediaStore.
            var writtenBytes = 0L
            var expectedBytes = totalBytes

            val response = httpClient.newCall(request).execute()
            response.use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Stream failed with HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IOException("Empty response body")
                val contentLength = body.contentLength().takeIf { it > 0 } ?: totalBytes
                expectedBytes = contentLength
                val output = openOutputStream(uri)
                    ?: throw IOException("Could not open $uri for writing")

                writtenBytes = output.use { out ->
                    pump(cipher, body.byteStream(), out, contentLength, safeName, onProgress)
                }
            }

            // A short read means the connection dropped mid-body. Succeeding here
            // would hand the user a file whose length does not match its size and,
            // because CTR is a stream cipher, whose tail is simply missing — it
            // would parse as corrupt media with no explanation. The check only
            // runs when the server actually declared a length.
            if (expectedBytes > 0 && writtenBytes != expectedBytes) {
                throw IOException(
                    "Truncated download: got $writtenBytes of $expectedBytes bytes",
                )
            }

            finishEntry(uri, safeName, mimeType, writtenBytes)
            Result(uri, safeName, writtenBytes, mimeType)
        } catch (t: Throwable) {
            // Never leave a half-written file in the user's Downloads folder.
            runCatching { context.contentResolver.delete(uri, null, null) }
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "download failed for $safeName", t)
            throw t
        }
    }

    /** The decrypt loop; kept separate so the happy path reads linearly. */
    /** Streams `input` through `cipher` into `output`; returns plaintext bytes written. */
    private suspend fun pump(
        cipher: Cipher,
        input: java.io.InputStream,
        output: OutputStream,
        totalBytes: Long,
        fileName: String,
        onProgress: (Progress) -> Unit,
    ): Long {
        val buffer = ByteArray(CHUNK)
        var written = 0L
        var windowStart = System.currentTimeMillis()
        var windowBytes = 0L
        var smoothed = 0L

        while (true) {
            // Cooperative cancellation: between 64 KB chunks is frequent enough
            // that Cancel feels instant, and it costs nothing when never used.
            coroutineContext.ensureActive()

            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue

            val plain = cipher.update(buffer, 0, read)
            if (plain != null && plain.isNotEmpty()) {
                output.write(plain)
                written += plain.size
                windowBytes += plain.size
            }

            val now = System.currentTimeMillis()
            val elapsed = now - windowStart
            if (elapsed >= SPEED_WINDOW_MS) {
                val instant = (windowBytes * 1000L) / elapsed.coerceAtLeast(1L)
                // Exponential moving average keeps the MB/s readout from jittering.
                smoothed = if (smoothed == 0L) instant else (smoothed * 2 + instant) / 3
                windowStart = now
                windowBytes = 0L
                onProgress(
                    Progress(
                        bytesWritten = written,
                        totalBytes = totalBytes,
                        fraction = if (totalBytes > 0) (written.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f,
                        bytesPerSecond = smoothed,
                        fileName = fileName,
                    ),
                )
            }
        }

        val tail = cipher.doFinal()
        if (tail != null && tail.isNotEmpty()) {
            output.write(tail)
            written += tail.size
        }
        output.flush()

        onProgress(
            Progress(
                bytesWritten = written,
                totalBytes = if (totalBytes > 0) totalBytes else written,
                fraction = 1f,
                bytesPerSecond = smoothed,
                fileName = fileName,
            ),
        )

        // Must be an explicit `return`: a bare trailing expression after a
        // Unit-returning call reads as unreachable-by-type, not as a result.
        return written
    }

    // ------------------------------------------------------------------
    // MediaStore plumbing
    // ------------------------------------------------------------------

    private data class PendingEntry(val uri: Uri)

    /**
     * Creates the destination row with `IS_PENDING = 1` (API 29+) so no other app
     * can see a partially written file. On API 26–28 there is no pending flag,
     * so the row is written directly; the delete-on-failure path covers that.
     */
    private fun createPendingEntry(fileName: String, mimeType: String): PendingEntry {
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
        return PendingEntry(uri)
    }

    private fun openOutputStream(uri: Uri): OutputStream? =
        context.contentResolver.openOutputStream(uri, "w")

    /** Clears the pending flag so the entry becomes visible to other apps. */
    private fun finishEntry(uri: Uri, fileName: String, mimeType: String, bytes: Long) {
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
