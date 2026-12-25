package com.aegisvault.app.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.aegisvault.app.core.crypto.ThumbnailFactory
import com.aegisvault.app.core.player.RemoteImageLoader
import com.aegisvault.app.core.storage.CacheBudgets
import com.aegisvault.app.core.storage.DirEviction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Materialises decrypted cover art as a cache file so the media notification and
 * the lock screen can display it.
 *
 * The platform loads notification artwork from a `Uri`, and the encrypted blob on
 * the server is not something `NotificationCompat` can decode. The only correct
 * sequence is therefore:
 *
 * ```
 * ciphertext thumb  ->  decrypt with thumbKey  ->  JPEG in cacheDir
 *                   ->  FileProvider content:// Uri  ->  MediaMetadata.artworkUri
 * ```
 *
 * Decrypted art is *plaintext on disk*, which is acceptable only because:
 *  - it lives in `cacheDir`, which Android excludes from backup,
 *  - it is deleted on lock ([clear]) along with the keys,
 *  - it is a 320 px JPEG of a thumbnail, not the original file,
 *  - the directory is byte/age-capped ([CacheBudgets.ARTWORK_MAX_BYTES]),
 *    enforced on every write and by the startup sweeper — lock-clearing
 *    alone let the directory grow without bound during a long session.
 *
 * Cache keys are the thumbnail message id, so re-opening a track reuses the file
 * instead of re-downloading and re-decrypting it.
 */
class ArtworkCache(
    private val context: Context,
    private val imageLoader: RemoteImageLoader,
) {

    /**
     * Returns a FileProvider URI for the decrypted cover, or null when the item
     * has no thumbnail or decryption failed. Never throws: a missing cover must
     * not break playback.
     */
    suspend fun artworkUri(
        thumbMessageId: Long?,
        thumbIvHex: String?,
        thumbKey: ByteArray?,
        channelId: String? = null,
    ): Uri? = withContext(Dispatchers.IO) {
        if (thumbMessageId == null || thumbIvHex.isNullOrBlank() || thumbKey == null) return@withContext null
        val file = fileFor(thumbMessageId)
        if (file.exists() && file.length() > 0) return@withContext uriFor(file)

        runCatching {
            // The thumbnail is small (< 25 KB), so fetching it whole is fine.
            // Thumbnails are AES-GCM-sealed at upload (ThumbnailFactory under
            // the payload aesKey), NOT CTR payloads: they must be downloaded
            // raw and opened with decryptThumbnail. Routing them through the
            // CTR image loader garbled every cover (B1).
            val encrypted = imageLoader.downloadEncrypted(
                messageId = thumbMessageId,
                rangeBytes = THUMB_BUDGET,
                maxBytes = THUMB_BUDGET,
                channelId = channelId,
            ).getOrThrow()
            val plain = ThumbnailFactory.decryptThumbnail(thumbKey, thumbIvHex, encrypted)
                ?: throw java.io.IOException("thumbnail decryption failed")
            try {
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(plain, 0, plain.size)
                    ?: throw java.io.IOException("thumbnail decode failed")
                val dir = cacheDir().apply { mkdirs() }
                if (!dir.exists()) return@withContext null
                file.outputStream().use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
                }
                bitmap.recycle()
                // Everyday cap (the startup sweep is only the backstop).
                // The just-written file is the newest, so the policy's
                // keep-newest rule protects it from self-eviction.
                DirEviction.evict(
                    cacheDir(),
                    CacheBudgets.ARTWORK_MAX_BYTES,
                    CacheBudgets.ARTWORK_MAX_AGE_MS,
                    System.currentTimeMillis(),
                )
                uriFor(file)
            } finally {
                java.util.Arrays.fill(plain, 0.toByte())
                encrypted.fill(0)
            }
        }.onFailure { Log.w(TAG, "could not build artwork for $thumbMessageId", it) }
            .getOrNull()
    }

    /** Deletes every decrypted cover. Called when the vault locks. */
    fun clear() {
        runCatching { cacheDir().listFiles()?.forEach { it.delete() } }
    }

    private fun uriFor(file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    private fun cacheDir(): File = File(context.cacheDir, DIR_NAME)

    private fun fileFor(thumbMessageId: Long): File =
        File(cacheDir(), "art-$thumbMessageId.jpg")

    private companion object {
        const val TAG = "ArtworkCache"
        const val DIR_NAME = "artwork"

        /**
         * Upper bound for the encrypted thumbnail. The client caps thumbnails at
         * 25 KB, so 64 KB leaves headroom for the GCM tag and base64 noise.
         */
        const val THUMB_BUDGET = 64L * 1024L
    }
}
