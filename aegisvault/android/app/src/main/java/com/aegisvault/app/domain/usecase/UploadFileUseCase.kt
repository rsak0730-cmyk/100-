package com.aegisvault.app.domain.usecase

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AudioMetadataReader
import com.aegisvault.app.core.crypto.MetadataCodec
import com.aegisvault.app.core.crypto.ThumbnailFactory
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.ByteArrayRequestBody
import com.aegisvault.app.core.network.EncryptingRequestBody
import com.aegisvault.app.core.network.toApiResult
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.domain.model.UploadReceipt
import com.aegisvault.app.domain.model.VaultCategory
import okhttp3.MultipartBody
import java.io.File

/**
 * End-to-end upload for one picked/shared file:
 *
 *  1. resolve a real file on disk (content:// URIs are copied to cache)
 *  2. classify by MIME type
 *  3. build an encrypted thumbnail (images/videos only, < 25 KB)
 *  4. stream the file through AES-256-CTR straight into the multipart body
 *  5. POST /upload, map the response to a domain receipt
 *  6. (optional) offer to delete the original via MediaStore
 */
class UploadFileUseCase(
    private val context: Context,
    private val api: VaultApi,
    private val bearerProvider: () -> String,
) {

    data class Request(
        val uri: Uri,
        val metasKey: ByteArray,
        val aesKey: ByteArray,
        val folderId: String?,
        val tags: List<String> = emptyList(),
        /** Playlist to file the track into; ignored for non-audio. */
        val playlistId: String? = null,
    )

    data class Progress(
        val uri: Uri,
        val displayName: String,
        val bytesSent: Long,
        val totalBytes: Long,
        val stage: Stage,
    ) {
        enum class Stage { PREPARING, ENCRYPTING_UPLOADING, FINALISING, DONE, FAILED }
        val fraction: Float
            get() = if (totalBytes <= 0) 0f else (bytesSent.toFloat() / totalBytes).coerceIn(0f, 1f)
    }

    /**
     * @param onProgress called from a background thread on every 64 KB chunk
     */
    suspend fun execute(
        request: Request,
        onProgress: (Progress) -> Unit,
    ): ApiResult<UploadReceipt> {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(request.uri) ?: "encrypted-${System.currentTimeMillis()}.bin"
        val mimeType = resolver.getType(request.uri) ?: guessMime(displayName)
        val category = VaultCategory.classify(mimeType, displayName)

        onProgress(Progress(request.uri, displayName, 0, 0, Progress.Stage.PREPARING))

        val localCopy: File? = null
        var workingFile: File? = null
        return try {
            // Stream the content URI into app cache so a RequestBody can read it
            // with random access and report an exact content length.
            val file = copyToCache(request.uri, displayName)
            workingFile = file
            val sizeBytes = file.length()
            if (sizeBytes <= 0L) {
                return ApiResult.Failure("File is empty or unreadable: $displayName", status = 400)
            }

            val iv = AesCtrEngine.newIv()
            val ivHex = VaultCryptoEngine.toHex(iv)

            // Audio gets its tags read first: the title replaces the file name in
            // the UI, and the embedded cover becomes the thumbnail.
            val audio = if (category == VaultCategory.MUSIC) {
                AudioMetadataReader.read(
                    context,
                    request.uri,
                    AudioMetadataReader.fallbackTitle(displayName),
                )
            } else {
                null
            }

            val codec = MetadataCodec(request.metasKey)
            val metadata = MetadataCodec.FileMetadata(
                name = displayName,
                tags = request.tags,
                folderId = request.folderId,
                plainSizeBytes = sizeBytes,
                createdAtEpochMs = System.currentTimeMillis(),
                artist = audio?.artist,
                album = audio?.album,
                durationMs = audio?.durationMs ?: 0L,
                playlistId = request.playlistId,
            )
            val encryptedName = codec.encryptMetadata(metadata)
            val encryptedTags = codec.encryptTags(request.tags)

            // Thumbnail (encrypted locally, uploaded only if it fits our budget).
            // Music prefers the embedded cover art; images/videos get a frame.
            val encryptedThumb = runCatching {
                val art = audio?.albumArtBytes
                if (category == VaultCategory.MUSIC && art != null) {
                    ThumbnailFactory.encryptRaw(art, request.aesKey)
                } else {
                    ThumbnailFactory.encryptedThumbnail(context, request.uri, mimeType, request.aesKey)
                }
            }.getOrNull()

            val filePart = MultipartBody.Part.createFormData(
                name = "file",
                filename = "payload.bin",
                body = EncryptingRequestBody(
                    file = file,
                    aesKey = request.aesKey,
                    iv = iv,
                    onProgress = { written ->
                        onProgress(
                            Progress(
                                request.uri,
                                displayName,
                                written,
                                sizeBytes,
                                Progress.Stage.ENCRYPTING_UPLOADING,
                            ),
                        )
                    },
                ),
            )

            val thumbPart = encryptedThumb?.let {
                MultipartBody.Part.createFormData(
                    "thumbnail",
                    "thumb.bin",
                    ByteArrayRequestBody(it.bytes, ByteArrayRequestBody.OCTET_STREAM),
                )
            }

            onProgress(Progress(request.uri, displayName, sizeBytes, sizeBytes, Progress.Stage.FINALISING))

            val response = api.upload(
                bearer = bearerProvider(),
                file = filePart,
                thumbnail = thumbPart,
                encryptedName = ByteArrayRequestBody.text(encryptedName),
                category = ByteArrayRequestBody.text(category.name),
                folderId = request.folderId?.let { ByteArrayRequestBody.text(it) },
                tags = ByteArrayRequestBody.text(encryptedTags),
                mimeType = ByteArrayRequestBody.text(mimeType),
                sizeBytes = ByteArrayRequestBody.text(sizeBytes.toString()),
                ivHex = ByteArrayRequestBody.text(ivHex),
                thumbIvHex = encryptedThumb?.let { ByteArrayRequestBody.text(it.ivHex) },
            )

            response.toApiResult { body ->
                UploadReceipt(
                    id = body.item.id,
                    tgMessageId = body.item.tgMessageId,
                    displayName = displayName,
                )
            }.also { result ->
                val stage = if (result.isSuccess) Progress.Stage.DONE else Progress.Stage.FAILED
                onProgress(Progress(request.uri, displayName, sizeBytes, sizeBytes, stage))
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "upload failed for $displayName", t)
            ApiResult.Failure(t.message ?: "Upload failed", cause = t)
        } finally {
            localCopy?.delete()
            workingFile?.delete()
        }
    }

    /** Copies a content:// URI into cacheDir, preserving the display name. */
    private fun copyToCache(uri: Uri, displayName: String): File {
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(96)
        val dir = File(context.cacheDir, "uploads").apply { mkdirs() }
        val target = File(dir, "${System.nanoTime()}-$safeName")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output, DEFAULT_BUFFER) }
        } ?: error("Cannot open $uri")
        return target
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme != "content") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/aac"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "apk" -> "application/vnd.android.package-archive"
        "txt", "md", "log" -> "text/plain"
        "json" -> "application/json"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    companion object {
        private const val TAG = "UploadFileUseCase"
        private const val DEFAULT_BUFFER = 128 * 1024
    }
}
