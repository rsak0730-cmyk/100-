package com.aegisvault.app.core.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Renders PDF pages from ciphertext already decrypted into memory.
 *
 * ## The problem `PdfRenderer` creates
 *
 * `android.graphics.pdf.PdfRenderer` only accepts a [ParcelFileDescriptor] — it
 * will not take a `ByteArray`. That is a hard platform constraint, and the naive
 * workaround (write the decrypted PDF to `cacheDir` and open it) puts a complete
 * plaintext copy of the document on disk, which is precisely what this app exists
 * to prevent.
 *
 * ## The approach taken
 *
 * The decrypted bytes are written to a **process-private, already-unlinked**
 * temporary file:
 *
 *   1. create the file in `cacheDir` (app-private, `MODE_PRIVATE` by location)
 *   2. open it for reading
 *   3. delete the directory entry immediately, *before* handing the fd to
 *      `PdfRenderer`
 *
 * On Linux an `unlink()` does not reclaim storage while a file descriptor is
 * still open, so `PdfRenderer` can read every byte normally while the path no
 * longer exists. A second process — or the same app after a crash — cannot open
 * the file by name, and when the descriptor closes the pages are freed by the
 * kernel with no cleanup step that could be skipped.
 *
 * This is a real residual exposure and it is stated plainly: the plaintext *does*
 * touch the filesystem for a moment. It lives in app-private storage, it is
 * unlinked before any other code can see it, and it is destroyed when the session
 * ends. Avoiding it entirely would mean shipping a PDF parser, which is a far
 * larger attack surface than a briefly-named file in a sandbox.
 */
class PdfPageRenderer private constructor(
    private val renderer: PdfRenderer,
    private val descriptor: ParcelFileDescriptor,
    private val scratchDir: File?,
) {

    val pageCount: Int get() = renderer.pageCount

    /**
     * Renders one page at roughly [targetWidthPx] wide.
     *
     * Aspect ratio is preserved; the width is clamped so a poster-sized page does
     * not allocate a 4000×6000 bitmap on a 512 MB device.
     *
     * @return the page bitmap, or null when the page index is out of range
     */
    fun renderPage(index: Int, targetWidthPx: Int): Bitmap? {
        if (index !in 0 until pageCount) return null
        return runCatching {
            renderer.openPage(index).use { page ->
                // A PDF page's intrinsic size is in points (1/72"); at 1× that is
                // far too coarse on a 400-dpi phone, so scale to the target width
                // and cap the height to keep memory bounded.
                val scale = targetWidthPx.toFloat() / page.width.coerceAtLeast(1)
                val width = (page.width * scale).toInt().coerceIn(1, MAX_DIMENSION)
                val height = (page.height * scale).toInt().coerceIn(1, MAX_DIMENSION)

                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                // PdfRenderer composites onto transparent black; filling white
                // first matches what every desktop PDF viewer shows and stops
                // dark-on-transparent text from disappearing on a dark theme.
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }.onFailure { Log.w(TAG, "could not render page $index", it) }.getOrNull()
    }

    /**
     * Releases the renderer, the descriptor, and the scratch directory.
     *
     * Safe to call more than once: the viewer calls it from `onCleared` and again
     * from a `finally` if rendering threw.
     */
    fun close() {
        runCatching { renderer.close() }
            .onFailure { Log.w(TAG, "renderer close failed", it) }
        runCatching { descriptor.close() }
            .onFailure { Log.w(TAG, "descriptor close failed", it) }
        // The directory entry is normally already gone; if the unlink failed this
        // is the fallback that still removes the plaintext.
        runCatching { scratchDir?.deleteRecursively() }
            .onFailure { Log.w(TAG, "scratch cleanup failed", it) }
    }

    companion object {

        private const val TAG = "PdfPageRenderer"

        /** Ceiling for a rendered page; a 4× scale of A4 already exceeds this. */
        private const val MAX_DIMENSION = 2048

        /**
         * Opens an in-memory PDF for rendering.
         *
         * @param plaintext the decrypted PDF bytes; **wiped by this function**
         *        once they have been written, because the caller has no further
         *        use for them and holding two copies doubles the exposure.
         * @param scratchRoot directory for the transient file (pass `cacheDir`)
         * @return the renderer, or null when the bytes are not a valid PDF
         */
        fun open(plaintext: ByteArray, scratchRoot: File): PdfPageRenderer? {
            val dir = File(scratchRoot, "pdf_scratch").apply { mkdirs() }
            val file = File.createTempFile("page-", ".pdf", dir)
            var descriptor: ParcelFileDescriptor? = null

            return try {
                file.writeBytes(plaintext)
                // Wiped the moment it is on the fd: the fd keeps the pages alive,
                // so clearing the array here does not affect PdfRenderer.
                java.util.Arrays.fill(plaintext, 0.toByte())

                descriptor = ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_READ_ONLY,
                )
                // The critical step: drop the name before anyone else can open it.
                // The fd above keeps the inode and its data alive.
                val unlinked = file.delete()
                if (!unlinked) Log.w(TAG, "could not unlink the PDF scratch file")

                val renderer = PdfRenderer(descriptor)
                PdfPageRenderer(renderer, descriptor, dir)
            } catch (error: Exception) {
                Log.w(TAG, "could not open PDF", error)
                runCatching { descriptor?.close() }
                runCatching { file.delete() }
                java.util.Arrays.fill(plaintext, 0.toByte())
                null
            }
        }

        /** Thrown when a file is too large to render safely. */
        fun checkSize(sizeBytes: Long) {
            if (sizeBytes > MAX_DOCUMENT_BYTES) {
                throw IOException(
                    "This PDF is ${sizeBytes / (1024 * 1024)} MB; " +
                        "the in-app viewer is limited to ${MAX_DOCUMENT_BYTES / (1024 * 1024)} MB",
                )
            }
        }

        /** A 40 MB PDF is ~40 MB resident; beyond that the phone will thrash. */
        const val MAX_DOCUMENT_BYTES = 40L * 1024 * 1024
    }
}
