package com.aegisvault.app.core.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.storage.CacheBudgets
import com.aegisvault.app.core.storage.DirEviction
import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.domain.model.PayloadLayout
import com.aegisvault.app.domain.model.PayloadPart
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Downloads encrypted ciphertext, decrypts it in memory and hands back
 * plaintext (or a decoded Bitmap). Nothing is written to disk in clear; the
 * decoded Bitmap lives only as long as the viewer's composition.
 *
 * All payload entry points take the ordered [PayloadPart] list of the
 * logical file, so split uploads reassemble here exactly as they do in the
 * downloader and the player: legacy CTR segments decrypt with their own
 * IVs, v2 segments are authenticated chunk by chunk before any plaintext
 * is released. The older single-message signatures delegate with a
 * one-part legacy list.
 *
 * For very large images the full plaintext is still needed (a decoder
 * cannot consume a slice), so callers cap size before use.
 */
class RemoteImageLoader(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val bearer: () -> String,
    private val baseUrl: () -> String,
) {

    data class Loaded(val bitmap: Bitmap, val bytes: Int)

    /**
     * Fetches and decrypts a whole logical file into memory.
     *
     * @return plaintext; the caller owns it and must zero it when done
     * @throws IOException when the plaintext exceeds [maxBytes] (checked
     *         before any network traffic), a segment is truncated, or a v2
     *         chunk fails authentication
     */
    fun fetchPlainBytes(parts: List<PayloadPart>, aesKey: ByteArray, maxBytes: Long): ByteArray {
        require(parts.isNotEmpty()) { "No parts to fetch" }
        val totalPlain = PayloadLayout.totalPlainSize(parts)
        if (totalPlain > maxBytes) {
            throw IOException(
                "File is ${totalPlain / (1024 * 1024)} MB, above the in-memory limit",
            )
        }
        if (totalPlain > Int.MAX_VALUE) {
            throw IOException("File is too large for an in-memory preview")
        }
        val out = ByteArrayOutputStream(totalPlain.toInt().coerceAtLeast(1))
        var segmentOffset = 0L
        parts.forEachIndexed { index, part ->
            val request = Request.Builder()
                .url(streamUrlFor(baseUrl(), part))
                .header("Authorization", bearer())
                .header("Accept-Encoding", "identity")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException(
                        "HTTP ${response.code} while fetching segment ${index + 1}/${parts.size}",
                    )
                }
                val body = response.body ?: throw IOException("Empty response body")
                when (part.format) {
                    PayloadFormat.LEGACY -> {
                        val ciphertext = body.bytes()
                        try {
                            if (ciphertext.size.toLong() != part.storedSizeBytes) {
                                throw IOException(
                                    "Segment ${index + 1} truncated: " +
                                        "${ciphertext.size} of ${part.storedSizeBytes} bytes",
                                )
                            }
                            out.write(
                                AesCtrEngine.decryptBytes(
                                    aesKey,
                                    VaultCryptoEngine.fromHex(part.ivHex),
                                    ciphertext,
                                ),
                            )
                        } finally {
                            ciphertext.fill(0)
                        }
                    }

                    PayloadFormat.V2 -> {
                        AuthenticatedPayload.decryptSegment(
                            input = body.byteStream(),
                            aesKey = aesKey,
                            expectedSegmentIndex = index,
                            expectedTotalParts = parts.size,
                            expectedSegmentOffset = segmentOffset,
                            expectedSegmentPlainSize = part.plainSizeBytes,
                            expectedTotalPlainSize = totalPlain,
                            output = out,
                        )
                    }
                }
            }
            segmentOffset += part.plainSizeBytes
        }
        return out.toByteArray()
    }

    /**
     * @param maxBytes refuse to download more than this (default 32 MB)
     * @param targetSize optional downsample target; 0 decodes full resolution
     */
    fun load(
        parts: List<PayloadPart>,
        aesKey: ByteArray,
        maxBytes: Long = 32L * 1024 * 1024,
        targetSize: Int = 0,
    ): Result<Loaded> = runCatching {
        val plain = fetchPlainBytes(parts, aesKey, maxBytes)
        val bytes = plain.size
        try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(plain, 0, plain.size, options)

            var sample = 1
            if (targetSize > 0 && options.outWidth > 0 && options.outHeight > 0) {
                while (options.outWidth / (sample * 2) >= targetSize &&
                    options.outHeight / (sample * 2) >= targetSize
                ) {
                    sample *= 2
                }
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            // BitmapFactory copies the pixels it needs into the Bitmap, so once
            // this returns the source array is dead weight — and it is the one
            // buffer in the whole viewer that held a complete, undecoded photo.
            // BitmapFactory returns null for formats it was not built with (HEIC,
            // AVIF on many builds) and for damaged data. ImageDecoder covers the
            // former; the message below tells the two apart for the latter.
            val bitmap = BitmapFactory.decodeByteArray(plain, 0, plain.size, decodeOptions)
                ?: decodeWithImageDecoder(plain, targetSize)
                ?: throw IOException(
                    "Could not decode the image (${plain.size} bytes after decryption, " +
                        "starts with ${headerHex(plain)})",
                )
            Loaded(bitmap, bytes)
        } finally {
            // Zeroing beats letting the array be collected: the JVM gives no
            // guarantee about when freed heap is reused, so an unzeroed photo
            // can sit in memory long after the viewer closed, visible to a heap
            // dump or a later out-of-bounds read in a native library.
            java.util.Arrays.fill(plain, 0.toByte())
        }
    }

    /** Legacy single-message image load; see [load] with a parts list. */
    fun load(
        messageId: Long,
        ivHex: String,
        sizeBytes: Long,
        aesKey: ByteArray,
        maxBytes: Long = 32L * 1024 * 1024,
        targetSize: Int = 0,
    ): Result<Loaded> = load(
        parts = listOf(
            PayloadPart(
                messageId = messageId,
                ivHex = ivHex,
                storedSizeBytes = sizeBytes,
                plainSizeBytes = sizeBytes,
            ),
        ),
        aesKey = aesKey,
        maxBytes = maxBytes,
        targetSize = targetSize,
    )

    /**
     * Downloads and decrypts arbitrary bytes without decoding them as an image.
     *
     * Used by the PDF viewer, which needs the whole document in memory to hand to
     * [android.graphics.pdf.PdfRenderer]. Separate from [load] because that one
     * decodes to a Bitmap and would waste the decode work.
     *
     * @return decrypted bytes; the caller owns them and must zero them
     */
    fun loadPlainBytes(
        parts: List<PayloadPart>,
        aesKey: ByteArray,
        maxBytes: Long = 64L * 1024 * 1024,
    ): Result<ByteArray> = runCatching { fetchPlainBytes(parts, aesKey, maxBytes) }

    /** Legacy single-message variant; see [loadPlainBytes] with a parts list. */
    fun loadPlainBytes(
        messageId: Long,
        ivHex: String,
        sizeBytes: Long,
        aesKey: ByteArray,
        maxBytes: Long = 64L * 1024 * 1024,
    ): Result<ByteArray> = loadPlainBytes(
        parts = listOf(
            PayloadPart(
                messageId = messageId,
                ivHex = ivHex,
                storedSizeBytes = sizeBytes,
                plainSizeBytes = sizeBytes,
            ),
        ),
        aesKey = aesKey,
        maxBytes = maxBytes,
    )

    /** Decrypts to a temporary JPEG so Coil/Image can display it. */
    fun loadToTempFile(
        messageId: Long,
        ivHex: String,
        sizeBytes: Long,
        aesKey: ByteArray,
    ): Result<java.io.File> = load(messageId, ivHex, sizeBytes, aesKey).mapCatching { loaded ->
        val out = ByteArrayOutputStream()
        loaded.bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        val dir = java.io.File(context.cacheDir, "previews").apply { mkdirs() }
        val file = java.io.File(dir, "preview-$messageId.jpg")
        file.writeBytes(out.toByteArray())
        // Bound decrypted-preview growth; the startup sweep is the backstop
        // for entries written by a process that died before this ran.
        DirEviction.evict(
            dir,
            CacheBudgets.PREVIEW_MAX_BYTES,
            CacheBudgets.PREVIEW_MAX_AGE_MS,
            System.currentTimeMillis(),
        )
        file
    }

    /**
     * Downloads raw encrypted bytes without decrypting them.
     *
     * For thumbnails: they are AES-GCM-sealed (ThumbnailFactory), not CTR
     * payloads, so they cannot go through [load]'s CTR path — doing so
     * garbles them and covers never render (B1). Callers decrypt with
     * `ThumbnailFactory.decryptThumbnail` instead.
     */
    fun downloadEncrypted(
        messageId: Long,
        rangeBytes: Long,
        maxBytes: Long = 64L * 1024 * 1024,
        channelId: String? = null,
        itemId: String? = null,
    ): Result<ByteArray> = runCatching {
        val request = Request.Builder()
            .url(
                streamUrlFor(
                    baseUrl(),
                    PayloadPart(
                        itemId = itemId,
                        channelId = channelId,
                        messageId = messageId,
                        ivHex = "",
                        storedSizeBytes = rangeBytes,
                        plainSizeBytes = rangeBytes,
                    ),
                ),
            )
            .header("Authorization", bearer())
            .header("Range", "bytes=0-${rangeBytes - 1}")
            .header("Accept-Encoding", "identity")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} while fetching thumbnail")
            }
            val bytes = response.body?.bytes() ?: throw IOException("Empty response body")
            if (bytes.size.toLong() > maxBytes) {
                throw IOException("Thumbnail of ${bytes.size} bytes exceeds the size budget")
            }
            bytes
        }
    }

    /** The first bytes of the decrypted data, so a failure shows what the file really is. */
    private fun headerHex(bytes: ByteArray): String =
        bytes.take(12).joinToString(" ") { "%02X".format(it) }

    /** API 28+ decoder that understands HEIF/AVIF; null when it cannot either. */
    private fun decodeWithImageDecoder(bytes: ByteArray, targetSize: Int): Bitmap? {
        if (android.os.Build.VERSION.SDK_INT < 28) return null
        return runCatching {
            val source = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
            android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                if (targetSize > 0) {
                    val longest = maxOf(info.size.width, info.size.height).toFloat()
                    val scale = longest / targetSize
                    if (scale > 1f) {
                        decoder.setTargetSize(
                            (info.size.width / scale).toInt().coerceAtLeast(1),
                            (info.size.height / scale).toInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        }.getOrNull()
    }

    private companion object {
        const val TAG = "RemoteImageLoader"
    }
}
