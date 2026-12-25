package com.aegisvault.app.core.crypto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Builds very small (< 25 KB target) thumbnails for images and videos.
 *
 * Everything happens locally: the thumbnail is downscaled, JPEG-compressed,
 * encrypted with AES-GCM and only then uploaded, so the server never sees a
 * preview of the user's content.
 */
object ThumbnailFactory {

    private const val TAG = "ThumbnailFactory"
    private const val MAX_EDGE_PX = 320
    private const val MAX_BYTES = 25 * 1024
    private const val QUALITY = 62

    /** Ciphertext plus the IV the backend needs in `thumb_iv_hex`. */
    data class EncryptedThumbnail(val bytes: ByteArray, val ivHex: String, val plainBytes: Int)

    /**
     * Builds and encrypts a thumbnail for [uri].
     * Returns null when the mime type has no preview or decoding failed.
     */
    fun encryptedThumbnail(
        context: Context,
        uri: Uri,
        mimeType: String,
        thumbKey: ByteArray,
    ): EncryptedThumbnail? {
        val raw = when {
            mimeType.startsWith("image/") -> imageThumbnail(context, uri)
            mimeType.startsWith("video/") -> videoThumbnail(context, uri)
            else -> null
        } ?: return null

        return try {
            val iv = VaultCryptoEngine.newGcmIv()
            val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(thumbKey, iv, raw)
            EncryptedThumbnail(sealed, VaultCryptoEngine.toHex(iv), raw.size)
        } catch (error: Exception) {
            Log.w(TAG, "thumbnail encryption failed", error)
            null
        }
    }

    private fun imageThumbnail(context: Context, uri: Uri): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val scaled = scaleToMaxEdge(bitmap)
        compress(scaled)
    }.getOrNull()

    private fun videoThumbnail(context: Context, uri: Uri): ByteArray? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            // A frame roughly one second in is usually representative.
            // 1 s in is usually representative; fall back to the very first frame
            // for clips shorter than that.
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            compress(scaleToMaxEdge(frame))
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    private fun computeInSampleSize(width: Int, height: Int): Int {
        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= MAX_EDGE_PX && h / 2 >= MAX_EDGE_PX) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    private fun scaleToMaxEdge(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAX_EDGE_PX) return bitmap
        val ratio = MAX_EDGE_PX.toFloat() / longest
        val targetWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    /** Compresses to JPEG, lowering quality until the target size is met. */
    private fun compress(bitmap: Bitmap): ByteArray {
        var quality = QUALITY
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            quality -= 8
        } while (bytes.size > MAX_BYTES && quality >= 24)
        return bytes
    }

    /**
     * Encrypts an already-prepared image (e.g. album art pulled out of an audio
     * file) so it can go through exactly the same upload path as a thumbnail.
     */
    fun encryptRaw(plainBytes: ByteArray, thumbKey: ByteArray): EncryptedThumbnail {
        val iv = VaultCryptoEngine.newGcmIv()
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(thumbKey, iv, plainBytes)
        return EncryptedThumbnail(sealed, VaultCryptoEngine.toHex(iv), plainBytes.size)
    }

    /** Decrypts an encrypted thumbnail (iv is stored in `thumb_iv_hex`). */
    fun decryptThumbnail(thumbKey: ByteArray, ivHex: String, encrypted: ByteArray): ByteArray? =
        runCatching {
            VaultCryptoEngine.aesGcmDecryptWithIv(thumbKey, VaultCryptoEngine.fromHex(ivHex), encrypted)
        }.getOrNull()

    /** Temporary file helper for streaming decrypted thumbnails into Coil. */
    fun writeTemp(context: Context, bytes: ByteArray): File {
        val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
        return File(dir, "thumb-${System.nanoTime()}.jpg").apply { writeBytes(bytes) }
    }
}
