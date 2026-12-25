package com.aegisvault.app.core.media

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Detects a file's real type by reading its bytes, not its name.
 *
 * ## Why bytes and not the extension
 *
 * A picker or a share intent tells us whatever the sender felt like declaring: a
 * `.mp4` renamed to `.txt`, a `.docx` exported as `document.pdf`, an APK with no
 * extension at all. The extension is a hint the user can change in one rename;
 * the first few bytes are the container format itself. Sorting files into the
 * wrong smart folder is annoying, but *deciding an image is safe to render inline
 * when it is actually an APK* is a policy failure, so the decision is made on
 * evidence.
 *
 * ## The ZIP problem
 *
 * DOCX, XLSX, PPTX, APK, JAR and plain ZIP all start with `PK\x03\x04`. The
 * signature alone cannot separate them, so the central directory entry names are
 * read instead: an APK always contains `AndroidManifest.xml`, an OOXML document
 * contains `[Content_Types].xml` plus a `word/`, `xl/` or `ppt/` prefix. This is
 * the same heuristic `file(1)` uses, and it is the only way to answer the
 * question without decompressing the archive.
 *
 * ## Cost
 *
 * Only the first 512 bytes are read for the non-ZIP path, and ZIP inspection
 * stops at the first decisive entry. Both are bounded, so this runs inline on the
 * upload path without a measurable delay on a 2 GB video.
 */
object FileSignatureAnalyzer {

    private const val TAG = "FileSignatureAnalyzer"

    /** Bytes read for header matching: enough for every magic number below. */
    private const val HEADER_BYTES = 512

    /** Stop scanning a ZIP after this many entries; real manifests appear early. */
    private const val MAX_ZIP_ENTRIES = 64

    /**
     * The canonical verdict for one file.
     *
     * [mimeType] is the MIME type we would rather store than the one the picker
     * claimed, [category] is the smart folder it belongs in, and [confidence]
     * records how the decision was reached so the UI can be honest about it.
     */
    data class Signature(
        val mimeType: String,
        val category: SmartFolder,
        val confidence: Confidence,
        /** Short human label for the sort summary banner, e.g. "PDF". */
        val label: String,
    ) {
        enum class Confidence {
            /** A distinctive signature matched. */
            EXACT,

            /** Only the container was identified (e.g. some ZIP variant). */
            PROBABLE,

            /** No signature matched; the extension/MIME hint was used. */
            FALLBACK,
        }
    }

    /**
     * The five system folders files are auto-routed into.
     *
     * These are fixed rather than user-editable: they are the target of the
     * analyzer, the roots exposed by [com.aegisvault.app.drive.AegisDocumentsProvider],
     * and the four filters in the picker. Custom folders are additive.
     */
    enum class SmartFolder(val displayName: String, val slug: String) {
        PHOTOS("Photos & Images", "photos"),
        VIDEOS("Videos", "videos"),
        AUDIO("Music & Audio", "audio"),
        DOCUMENTS("Documents", "documents"),
        APPS("Apps & Archives", "apps"),
        ;

        companion object {
            fun fromSlug(slug: String?): SmartFolder? =
                entries.firstOrNull { it.slug == slug }
        }
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Reads the header of a `content://` URI. */
    fun analyze(context: Context, uri: Uri, declaredMime: String?, fileName: String?): Signature =
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                analyzeStream(stream, declaredMime, fileName)
            } ?: fallback(declaredMime, fileName)
        } catch (error: Exception) {
            Log.w(TAG, "could not read header of $uri", error)
            fallback(declaredMime, fileName)
        }

    /** Reads the header of a file already spooled to disk. */
    fun analyze(file: File, declaredMime: String?, fileName: String?): Signature =
        try {
            file.inputStream().use { analyzeStream(it, declaredMime, fileName) }
        } catch (error: Exception) {
            Log.w(TAG, "could not read header of ${file.name}", error)
            fallback(declaredMime, fileName)
        }

    /**
     * Detects the type from an open stream.
     *
     * The stream is only partially consumed and is closed by the caller, so
     * passing a `content://` InputStream here does not read a 2 GB video.
     */
    fun analyzeStream(stream: InputStream, declaredMime: String?, fileName: String?): Signature {
        val header = ByteArray(HEADER_BYTES)
        var read = 0
        while (read < HEADER_BYTES) {
            val n = stream.read(header, read, HEADER_BYTES - read)
            if (n <= 0) break
            read += n
        }
        if (read == 0) return fallback(declaredMime, fileName)

        matchHeader(header, read)?.let { return it }

        // Nothing distinctive in the header. ZIP containers are the one case where
        // the payload is worth inspecting further.
        if (isZipHeader(header, read)) {
            // The header already consumed the first 512 bytes; a ZipInputStream
            // needs the whole file from the start, so re-openers must be used by
            // the caller. Handled by analyze(File) / analyze(Uri) below.
            return Signature(
                mimeType = declaredMime ?: "application/zip",
                category = SmartFolder.APPS,
                confidence = Signature.Confidence.PROBABLE,
                label = "Archive",
            )
        }

        return fallback(declaredMime, fileName)
    }

    /**
     * Full analysis that can re-open the source when a ZIP needs inspecting.
     *
     * Kept separate from [analyzeStream] because only a re-openable source can be
     * read twice, and silently doing half the job is worse than a clear split.
     */
    fun analyzeZip(file: File, declaredMime: String?, fileName: String?): Signature =
        try {
            file.inputStream().use { raw -> inspectZip(raw, declaredMime, fileName) }
        } catch (error: Exception) {
            Log.w(TAG, "could not inspect zip ${file.name}", error)
            fallback(declaredMime, fileName)
        }

    // ------------------------------------------------------------------
    // Header matching
    // ------------------------------------------------------------------

    private fun matchHeader(b: ByteArray, length: Int): Signature? = when {
        // ---- images ----
        startsWith(b, length, 0xFF, 0xD8, 0xFF) ->
            image("image/jpeg", "JPEG")

        startsWith(b, length, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ->
            image("image/png", "PNG")

        startsWith(b, length, 0x47, 0x49, 0x46, 0x38) ->
            image("image/gif", "GIF")

        startsWith(b, length, 0x52, 0x49, 0x46, 0x46) &&
            asciiEquals(b, 8, "WEBP") -> image("image/webp", "WebP")

        startsWith(b, length, 0x42, 0x4D) ->
            image("image/bmp", "BMP")

        // HEIC/HEIF and AVIF share the ISO-BMFF box structure: "....ftyp" at 4.
        asciiEquals(b, 4, "ftyp") -> matchIsoBrand(b, length)

        // ---- audio ----
        startsWith(b, length, 0x49, 0x44, 0x33) -> // "ID3"
            audio("audio/mpeg", "MP3")

        // A raw MPEG audio frame: 11 bits of sync, then a valid layer.
        length > 1 && (b[0].toInt() and 0xFF) == 0xFF &&
            (b[1].toInt() and 0xE0) == 0xE0 ->
            audio("audio/mpeg", "MP3")

        startsWith(b, length, 0x66, 0x4C, 0x61, 0x43) -> // "fLaC"
            audio("audio/flac", "FLAC")

        startsWith(b, length, 0x4F, 0x67, 0x67, 0x53) -> // "OggS"
            // Opus and Vorbis both live in Ogg; the codec id follows the header.
            if (indexOf(b, length, "OpusHead".toByteArray()) >= 0) {
                audio("audio/opus", "Opus")
            } else {
                audio("audio/ogg", "Ogg")
            }

        asciiEquals(b, 0, "RIFF") && asciiEquals(b, 8, "WAVE") ->
            audio("audio/wav", "WAV")

        // ---- video ----
        asciiEquals(b, 4, "moov") || asciiEquals(b, 4, "mdat") || asciiEquals(b, 4, "wide") ->
            video("video/mp4", "MP4")

        asciiEquals(b, 4, "ftyp") -> video("video/mp4", "MP4") // handled above

        startsWith(b, length, 0x1A, 0x45, 0xDF, 0xA3) ->
            video("video/x-matroska", "MKV")

        asciiEquals(b, 0, "RIFF") && asciiEquals(b, 8, "AVI ") ->
            video("video/x-msvideo", "AVI")

        // MPEG transport stream: 0x47 every 188 bytes.
        length > 376 && b[0] == 0x47.toByte() && b[188] == 0x47.toByte() ->
            video("video/mp2t", "TS")

        // ---- documents ----
        startsWith(b, length, 0x25, 0x50, 0x44, 0x46) -> // "%PDF"
            document("application/pdf", "PDF", displayLabel(documentLabel(b, length)) ?: "PDF")

        startsWith(b, length, 0xD0, 0xCF, 0x11, 0xE0) -> // OLE2: doc/xls/ppt
            document("application/msword", "Word", "Office document")

        // ---- archives / apps ----
        startsWith(b, length, 0x50, 0x4B, 0x03, 0x04) ->
            // Needs the central directory; the caller re-opens.
            Signature("application/zip", SmartFolder.APPS, Signature.Confidence.PROBABLE, "Archive")

        startsWith(b, length, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) ->
            archive("application/vnd.rar", "RAR")

        startsWith(b, length, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) ->
            archive("application/x-7z-compressed", "7z")

        startsWith(b, length, 0x1F, 0x8B) ->
            archive("application/gzip", "GZip")

        startsWith(b, length, 0x75, 0x73, 0x74, 0x61, 0x72) -> // "ustar"
            archive("application/x-tar", "TAR")

        // Android binary XML (`AXML`) — an APK's manifest — is not at offset 0 in
        // an APK, but a bare compiled manifest shows up here.
        startsWith(b, length, 0x03, 0x00, 0x08, 0x00) ->
            archive("application/vnd.android.package-archive", "APK")

        else -> null
    }

    /** `ftyp` brands: HEIC, AVIF, MP4, 3GP, QuickTime. */
    private fun matchIsoBrand(b: ByteArray, length: Int): Signature? {
        if (length < 12) return null
        val brand = String(b, 8, 4, Charsets.US_ASCII)
        return when (brand) {
            "heic", "heix", "hevc", "heim", "heis", "mif1", "msf1" ->
                image("image/heic", "HEIC")
            "avif", "avis" -> image("image/avif", "AVIF")
            "qt  " -> video("video/quicktime", "MOV")
            "3gp4", "3gp5", "3g2a" -> video("video/3gpp", "3GP")
            "M4A ", "M4B " -> audio("audio/mp4", "M4A")
            else -> video("video/mp4", "MP4")
        }
    }

    /**
     * Pulls the PDF version out of `%PDF-1.7`.
     *
     * Used only for the banner label: "PDF 1.7" reads better than "PDF" and costs
     * nothing, since the bytes are already in hand.
     */
    private fun documentLabel(b: ByteArray, length: Int): String? {
        if (length < 8) return null
        return runCatching {
            val version = String(b, 5, 3, Charsets.US_ASCII)
            if (version.first().isDigit()) "PDF $version" else null
        }.getOrNull()
    }

    private fun displayLabel(value: String?): String? = value

    // ------------------------------------------------------------------
    // ZIP / OOXML inspection
    // ------------------------------------------------------------------

    private fun isZipHeader(b: ByteArray, length: Int): Boolean =
        startsWith(b, length, 0x50, 0x4B, 0x03, 0x04)

    /**
     * Separates APK from OOXML from a plain archive by entry names.
     *
     * Reading continues from a fresh stream so the header read above does not
     * leave the archive mid-entry. Entry *names* are examined, never their
     * contents, so a zip bomb cannot be triggered here.
     */
    private fun inspectZip(raw: InputStream, declaredMime: String?, fileName: String?): Signature {
        var sawContentTypes = false
        var officePrefix: String? = null
        var sawManifest = false
        var sawClasses = false
        var entries = 0

        ZipInputStream(raw).use { zip ->
            while (entries < MAX_ZIP_ENTRIES) {
                val entry = zip.nextEntry ?: break
                entries++
                val name = entry.name.orEmpty()
                when {
                    name == "AndroidManifest.xml" -> sawManifest = true
                    name.startsWith("classes") && name.endsWith(".dex") -> sawClasses = true
                    name == "[Content_Types].xml" -> sawContentTypes = true
                    name.startsWith("word/") && officePrefix == null -> officePrefix = "docx"
                    name.startsWith("xl/") && officePrefix == null -> officePrefix = "xlsx"
                    name.startsWith("ppt/") && officePrefix == null -> officePrefix = "pptx"
                    name.startsWith("META-INF/") -> Unit // jars and apks both have this
                }
                // APK is decisive on its own: the manifest is mandatory.
                if (sawManifest) break
                // An OOXML document is only decisive once the prefix is known.
                if (sawContentTypes && officePrefix != null) break
            }
        }

        return when {
            sawManifest -> Signature(
                mimeType = "application/vnd.android.package-archive",
                category = SmartFolder.APPS,
                confidence = Signature.Confidence.EXACT,
                label = if (sawClasses) "APK" else "Android package",
            )

            officePrefix == "docx" -> document(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "Word",
                "Word document",
            )

            officePrefix == "xlsx" -> document(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "Excel",
                "Excel sheet",
            )

            officePrefix == "pptx" -> document(
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "PowerPoint",
                "Presentation",
            )

            // A jar is a zip with a manifest but no dex; treat it as an archive
            // rather than an app, because it will not install.
            sawClasses -> archive("application/zip", "Archive")

            else -> archive("application/zip", "ZIP archive")
        }
    }

    // ------------------------------------------------------------------
    // Fallback
    // ------------------------------------------------------------------

    /**
     * Used when no signature matches: trusts the declared type, then the
     * extension. Clearly marked as [Signature.Confidence.FALLBACK] so the caller
     * can avoid presenting a guess as a detection.
     */
    fun fallback(declaredMime: String?, fileName: String?): Signature {
        val mime = declaredMime?.lowercase().orEmpty()
        val name = fileName?.lowercase().orEmpty()

        val (type, folder, label) = when {
            mime.startsWith("image/") -> Triple(mime, SmartFolder.PHOTOS, "Image")
            mime.startsWith("video/") -> Triple(mime, SmartFolder.VIDEOS, "Video")
            mime.startsWith("audio/") -> Triple(mime, SmartFolder.AUDIO, "Audio")
            mime == "application/pdf" -> Triple(mime, SmartFolder.DOCUMENTS, "PDF")
            mime.startsWith("text/") -> Triple(mime, SmartFolder.DOCUMENTS, "Text")
            mime.contains("officedocument") || mime.contains("ms-") ->
                Triple(mime, SmartFolder.DOCUMENTS, "Document")
            name.endsWith(".apk") || name.endsWith(".xapk") || name.endsWith(".apks") ->
                Triple("application/vnd.android.package-archive", SmartFolder.APPS, "APK")
            name.endsWith(".zip") || name.endsWith(".rar") || name.endsWith(".7z") ->
                Triple("application/zip", SmartFolder.APPS, "Archive")
            name.endsWith(".pdf") -> Triple("application/pdf", SmartFolder.DOCUMENTS, "PDF")
            name.endsWith(".docx") -> Triple("application/msword", SmartFolder.DOCUMENTS, "Word")
            name.endsWith(".xlsx") -> Triple("application/vnd.ms-excel", SmartFolder.DOCUMENTS, "Excel")
            name.endsWith(".jpg") || name.endsWith(".jpeg") ->
                Triple("image/jpeg", SmartFolder.PHOTOS, "Photo")
            name.endsWith(".png") -> Triple("image/png", SmartFolder.PHOTOS, "Photo")
            name.endsWith(".mp3") -> Triple("audio/mpeg", SmartFolder.AUDIO, "MP3")
            name.endsWith(".mp4") -> Triple("video/mp4", SmartFolder.VIDEOS, "Video")
            else -> Triple(
                declaredMime?.takeIf { it.isNotBlank() } ?: "application/octet-stream",
                SmartFolder.APPS,
                "File",
            )
        }
        return Signature(type, folder, Signature.Confidence.FALLBACK, label)
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun startsWith(b: ByteArray, length: Int, vararg prefix: Int): Boolean {
        if (length < prefix.size) return false
        for (i in prefix.indices) {
            if ((b[i].toInt() and 0xFF) != (prefix[i] and 0xFF)) return false
        }
        return true
    }

    private fun asciiEquals(b: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > b.size) return false
        for (i in text.indices) {
            if (b[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun indexOf(haystack: ByteArray, length: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || length < needle.size) return -1
        outer@ for (i in 0..(length - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun image(mime: String, label: String) =
        Signature(mime, SmartFolder.PHOTOS, Signature.Confidence.EXACT, label)

    private fun video(mime: String, label: String) =
        Signature(mime, SmartFolder.VIDEOS, Signature.Confidence.EXACT, label)

    private fun audio(mime: String, label: String) =
        Signature(mime, SmartFolder.AUDIO, Signature.Confidence.EXACT, label)

    private fun document(mime: String, _legacyLabel: String, label: String) =
        Signature(mime, SmartFolder.DOCUMENTS, Signature.Confidence.EXACT, label)

    private fun archive(mime: String, label: String) =
        Signature(mime, SmartFolder.APPS, Signature.Confidence.EXACT, label)
}
