package com.aegisvault.app.core.crypto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.aegisvault.app.domain.model.AudioMetadata
import java.io.ByteArrayOutputStream

/**
 * Reads the tags a listener expects to see — title, artist, album, duration —
 * plus the embedded cover art, straight from the picked file.
 *
 * Everything here runs on the device before upload. The values are folded into
 * the encrypted metadata blob, so the bridge stores an opaque `v1:...` string
 * and never learns the song title.
 *
 * `MediaMetadataRetriever` is forgiving: it returns null for absent tags rather
 * than throwing, and some containers report garbage for `METADATA_KEY_DURATION`.
 * Each field is therefore validated and defaulted individually instead of
 * failing the whole upload when one tag is odd.
 */
object AudioMetadataReader {

    private const val TAG = "AudioMetadataReader"

    /** Covers above this size are downscaled so uploads stay under the byte budget. */
    private const val MAX_ART_BYTES = 22 * 1024
    private const val MAX_ART_EDGE = 512
    private const val ART_QUALITY = 80

    /**
     * Extracts tags and cover art from [uri].
     *
     * @param fallbackTitle used when the file carries no title tag; callers pass
     *        the display name with its extension stripped.
     * @return metadata with `albumArtBytes` already JPEG-compressed and bounded,
     *         or null when the retriever cannot open the source at all.
     */
    fun read(context: Context, uri: Uri, fallbackTitle: String): AudioMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            AudioMetadata(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: fallbackTitle,
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() },
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
                durationMs = parseDuration(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
                ),
                albumArtBytes = extractCoverArt(retriever),
            )
        } catch (error: Exception) {
            Log.w(TAG, "could not read audio metadata for $uri", error)
            // A file with no tags is still a valid track; keep the fallback title
            // so the library shows something meaningful.
            AudioMetadata(
                title = fallbackTitle,
                artist = null,
                album = null,
                durationMs = 0L,
                albumArtBytes = null,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Reads tags directly from a local file (used for shared audio streams). */
    fun read(filePath: String, fallbackTitle: String): AudioMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(filePath)
            AudioMetadata(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle,
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()?.takeIf { it.isNotEmpty() },
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.trim()?.takeIf { it.isNotEmpty() },
                durationMs = parseDuration(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
                ),
                albumArtBytes = extractCoverArt(retriever),
            )
        } catch (error: Exception) {
            Log.w(TAG, "could not read audio metadata for $filePath", error)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Returns the embedded cover as bounded JPEG bytes.
     *
     * Embedded art is often a 1500x1500 PNG; uploading that as a "thumbnail"
     * would cost more than the audio for a short track, so it is decoded,
     * downscaled to [MAX_ART_EDGE] and re-encoded as JPEG, lowering quality
     * until it fits [MAX_ART_BYTES].
     */
    private fun extractCoverArt(retriever: MediaMetadataRetriever): ByteArray? {
        val embedded = retriever.embeddedPicture ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(embedded, 0, embedded.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_ART_EDGE &&
                bounds.outHeight / (sample * 2) >= MAX_ART_EDGE
            ) {
                sample *= 2
            }

            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(embedded, 0, embedded.size, options)
                ?: return null

            val scaled = scaleToEdge(decoded)
            compressToBudget(scaled)
        }.getOrNull()
    }

    private fun scaleToEdge(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAX_ART_EDGE) return bitmap
        val ratio = MAX_ART_EDGE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun compressToBudget(bitmap: Bitmap): ByteArray {
        var quality = ART_QUALITY
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            quality -= 10
        } while (bytes.size > MAX_ART_BYTES && quality >= 30)
        return bytes
    }

    /**
     * Some encoders report "-1" or a wildly out-of-range duration. Anything
     * below a second or above 12 hours is treated as unknown rather than
     * poisoning the UI with a nonsense track length.
     */
    private fun parseDuration(raw: String?): Long {
        val parsed = raw?.toLongOrNull() ?: return 0L
        return if (parsed in 1_000..43_200_000) parsed else 0L
    }

    /** Strips the extension so `Song.mp3` becomes the fallback title `Song`. */
    fun fallbackTitle(displayName: String): String =
        displayName.substringBeforeLast('.', displayName).ifBlank { displayName }
}
