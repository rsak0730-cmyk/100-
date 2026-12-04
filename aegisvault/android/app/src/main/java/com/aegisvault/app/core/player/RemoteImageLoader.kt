package com.aegisvault.app.core.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Downloads the encrypted ciphertext of an image, decrypts it in memory and
 * returns a Bitmap. Nothing is written to disk in clear; the decoded Bitmap
 * lives only as long as the viewer's composition.
 *
 * For very large images the full ciphertext is still needed (an AES-CTR slice
 * cannot be decoded independently), so callers should cap size before use.
 */
class RemoteImageLoader(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val bearer: String,
    private val baseUrl: () -> String,
) {

    data class Loaded(val bitmap: Bitmap, val bytes: Int)

    /**
     * @param maxBytes refuse to download more than this (default 32 MB)
     * @param targetSize optional downsample target; 0 decodes full resolution
     */
    fun load(
        messageId: Long,
        ivHex: String,
        sizeBytes: Long,
        aesKey: ByteArray,
        maxBytes: Long = 32L * 1024 * 1024,
        targetSize: Int = 0,
    ): Result<Loaded> = runCatching {
        if (sizeBytes > maxBytes) {
            throw IOException("Image is ${sizeBytes / (1024 * 1024)} MB, above the in-memory preview limit")
        }

        val request = Request.Builder()
            .url("${baseUrl().trimEnd('/')}/stream/$messageId")
            .header("Authorization", bearer)
            .header("Range", "bytes=0-${sizeBytes - 1}")
            .header("Accept-Encoding", "identity")
            .build()

        val ciphertext = httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} while fetching image")
            response.body?.bytes() ?: throw IOException("Empty image body")
        }
        if (ciphertext.size.toLong() != sizeBytes) {
            Log.w(TAG, "size mismatch: expected $sizeBytes got ${ciphertext.size}")
        }

        val plain = AesCtrEngine.decryptBytes(aesKey, VaultCryptoEngine.fromHex(ivHex), ciphertext)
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
        val bitmap = BitmapFactory.decodeByteArray(plain, 0, plain.size, decodeOptions)
            ?: throw IOException("Could not decode decrypted image")
        Loaded(bitmap, plain.size)
    }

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
        file
    }

    private companion object {
        const val TAG = "RemoteImageLoader"
    }
}
