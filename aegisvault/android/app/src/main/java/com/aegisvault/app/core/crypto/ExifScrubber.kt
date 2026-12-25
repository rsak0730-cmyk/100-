package com.aegisvault.app.core.crypto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Removes EXIF metadata — GPS most of all — from photos before they are
 * encrypted.
 *
 * ## The leak this closes
 *
 * A photo's EXIF block routinely carries GPS coordinates, the device model, the
 * exact capture time and a lens serial. Encrypting the pixels but shipping the
 * EXIF inside the same file would preserve all of it: the vault would hide the
 * image and publish the location. Since the whole premise here is zero-knowledge
 * storage, metadata that survives encryption is metadata the server can read.
 *
 * ## Why a re-encode rather than an EXIF rewrite
 *
 * `ExifInterface` can strip tags in place, but a re-encode is the only way to be
 * sure nothing survives: it drops thumbnails, maker notes and any proprietary
 * blocks that a tag-level edit would leave behind. The cost is one lossy
 * generation for JPEG, which is the honest trade — a phone photo is already
 * JPEG, so this is a second compression of an already-compressed source.
 *
 * ## Orientation
 *
 * EXIF also holds the rotation needed to display the image upright. Stripping it
 * without applying the rotation would show every portrait photo sideways, so the
 * transform is baked into the pixels first.
 */
object ExifScrubber {

    private const val TAG = "ExifScrubber"

    /** Do not attempt to re-encode absurdly large images in memory. */
    private const val MAX_PIXELS = 80_000_000 // ~80 MP

    /** JPEG quality for the scrubbed copy; high enough to avoid visible loss. */
    private const val QUALITY = 95

    data class Result(
        /** Scrubbed bytes, or null when the input could not be processed. */
        val bytes: ByteArray?,
        /** True when the original was returned unchanged (non-image or failure). */
        val passedThrough: Boolean,
        /** Human-readable reason when the image could not be scrubbed. */
        val warning: String? = null,
    )

    /** MIME types this can safely re-encode. */
    fun supports(mimeType: String?): Boolean =
        mimeType != null && (
            mimeType.equals("image/jpeg", true) ||
                mimeType.equals("image/jpg", true) ||
                mimeType.equals("image/webp", true) ||
                mimeType.equals("image/png", true)
                )

    /**
     * Re-encodes [uri] without EXIF.
     *
     * Returns the original bytes untouched when the input is not an image this
     * can handle, or when decoding fails: a vault that silently drops a photo it
     * cannot parse is worse than one that stores it with metadata intact and says
     * so.
     */
    fun scrub(context: Context, uri: Uri, mimeType: String?): Result {
        if (!supports(mimeType)) return Result(null, passedThrough = true)

        return try {
            // First pass: read just the bounds, so an enormous image is rejected
            // before a full decode allocates hundreds of megabytes.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (pixels <= 0) {
                return Result(null, passedThrough = true, warning = "unreadable image")
            }
            if (pixels > MAX_PIXELS) {
                return Result(
                    null,
                    passedThrough = true,
                    warning = "image is too large to scrub (${bounds.outWidth}x${bounds.outHeight})",
                )
            }

            val orientation = readOrientation(context, uri)

            val decodeOptions = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            } ?: return Result(null, passedThrough = true, warning = "could not decode image")

            // Apply EXIF rotation so the scrubbed copy still displays upright.
            val upright = applyOrientation(decoded, orientation)
            if (upright !== decoded) decoded.recycle()

            val output = ByteArrayOutputStream(upright.byteCount.coerceAtMost(8 * 1024 * 1024))
            val format = if (mimeType?.contains("png", true) == true) {
                Bitmap.CompressFormat.PNG
            } else {
                Bitmap.CompressFormat.JPEG
            }
            upright.compress(format, QUALITY, output)
            upright.recycle()

            Result(output.toByteArray(), passedThrough = false)
        } catch (error: OutOfMemoryError) {
            // A 512 MB device can fail here even below the pixel cap.
            Log.w(TAG, "ran out of memory scrubbing EXIF", error)
            Result(null, passedThrough = true, warning = "not enough memory to scrub metadata")
        } catch (error: Exception) {
            Log.w(TAG, "could not scrub EXIF", error)
            Result(null, passedThrough = true, warning = "metadata could not be removed")
        }
    }

    /** Reads the EXIF orientation tag, defaulting to "already upright". */
    private fun readOrientation(context: Context, uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (error: Exception) {
        // Some providers refuse a second open; upright is the safe default.
        Log.w(TAG, "could not read EXIF orientation", error)
        ExifInterface.ORIENTATION_NORMAL
    }

    /** Bakes the EXIF rotation/flip into the bitmap. */
    private fun applyOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }
}
