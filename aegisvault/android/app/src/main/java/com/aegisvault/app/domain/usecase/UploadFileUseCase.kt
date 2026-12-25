package com.aegisvault.app.domain.usecase

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AudioMetadataReader
import com.aegisvault.app.core.crypto.ChunkPlanner
import com.aegisvault.app.core.crypto.ExifScrubber
import com.aegisvault.app.core.crypto.MetadataCodec
import com.aegisvault.app.core.crypto.ThumbnailFactory
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.ByteArrayRequestBody
import com.aegisvault.app.core.network.EncryptingRequestBody
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.core.network.describeNetworkError
import com.aegisvault.app.core.network.toApiResult
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.domain.model.UploadReceipt
import com.aegisvault.app.domain.model.VaultCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import java.io.File
import java.security.MessageDigest
import java.util.UUID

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
        /**
         * Re-encode photos without EXIF before encryption. Defaults to true:
         * GPS coordinates inside an encrypted blob are still published to
         * whoever can read that blob.
         */
        val stripExif: Boolean = true,
        /**
         * Called with the plaintext digest and length before anything is
         * encrypted. Returning true means "a live item already has exactly
         * these bytes", and the upload is skipped.
         *
         * A callback rather than a DAO injected here: the use case deliberately
         * knows nothing about Room, and the caller already has the database.
         */
        val isDuplicate: (suspend (sha256: String, sizeBytes: Long) -> Boolean)? = null,
        /** Invoked once the digest is known, so the caller can store it. */
        val onDigest: ((sha256: String) -> Unit)? = null,
        /**
         * Pause/cancel gate for this transfer (set by the upload engine per
         * attempt; retry installs a fresh one). Null = ungated one-shot calls.
         */
        val gate: TransferGate? = null,
    )

    data class Progress(
        val uri: Uri,
        val displayName: String,
        val bytesSent: Long,
        val totalBytes: Long,
        val stage: Stage,
        /** Set while a > 1.9 GB file is being uploaded as several documents. */
        val partLabel: String? = null,
    ) {
        enum class Stage {
            PREPARING, ENCRYPTING_UPLOADING, SPLITTING, FINALISING, DONE, FAILED,

            /** The same bytes are already in the vault; nothing was uploaded. */
            DUPLICATE,
        }
        val fraction: Float
            get() = if (totalBytes <= 0) 0f else (bytesSent.toFloat() / totalBytes).coerceIn(0f, 1f)
    }

    /**
     * Uploads a payload larger than Telegram's single-document ceiling.
     *
     * Each part is a *separate* vault item: its own IV, its own Telegram message,
     * its own row. That is a deliberate trade. The alternative — one row holding
     * an array of message ids — would need a schema change, a new DTO and a new
     * download path, and would make a single failed part unretryable without
     * re-uploading everything.
     *
     * Linking: every part sends `part_index`/`total_parts` on the wire and
     * carries the same freshly minted `groupId` inside its encrypted metadata,
     * so the parts can be found, ordered and reassembled after a reinstall —
     * the name alone cannot do that job (different files share names). Every
     * part also shares the same encrypted name and tags.
     *
     * Failure is all-or-nothing from the user's perspective: if part 3 of 5
     * fails, the already-uploaded parts are deleted from Telegram so the vault
     * never accumulates orphaned fragments of a file that cannot be reassembled.
     */
    private suspend fun uploadSplit(
        request: Request,
        file: File,
        displayName: String,
        mimeType: String,
        category: VaultCategory,
        sizeBytes: Long,
        audio: com.aegisvault.app.domain.model.AudioMetadata?,
        onProgress: (Progress) -> Unit,
    ): ApiResult<UploadReceipt> {
        val parts = ChunkPlanner.plan(sizeBytes)
        val totalParts = parts.size
        // One group id for the whole upload, minted before the first part so
        // every part's metadata carries the same value (see SplitGroups).
        val groupId = UUID.randomUUID().toString()

        val codec = MetadataCodec(request.metasKey)
        val uploaded = mutableListOf<UploadReceipt>()

        onProgress(
            Progress(
                request.uri,
                displayName,
                0,
                sizeBytes,
                Progress.Stage.SPLITTING,
                partLabel = "0/$totalParts",
            ),
        )

        try {
            for (part in parts) {
                val partLabel = ChunkPlanner.label(part, totalParts)

                // Each part gets its own IV. Reusing one across parts would
                // repeat the CTR keystream between them, which leaks the XOR of
                // two plaintext regions.
                val iv = AesCtrEngine.newIv()
                val ivHex = VaultCryptoEngine.toHex(iv)

                // The metadata is encrypted once per part because the server
                // stores it per row; the plaintext name is identical so the
                // reassembled item presents one filename.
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
                    groupId = groupId,
                )

                val filePart = MultipartBody.Part.createFormData(
                    name = "file",
                    filename = "payload.bin",
                    body = EncryptingRequestBody(
                        file = file,
                        aesKey = request.aesKey,
                        iv = iv,
                        offset = part.offset,
                        length = part.length,
                        gate = request.gate,
                        onProgress = { written ->
                            // Report progress across the whole file, not per
                            // part, so the bar does not restart five times.
                            val overall = part.offset + written
                            onProgress(
                                Progress(
                                    request.uri,
                                    displayName,
                                    overall,
                                    sizeBytes,
                                    Progress.Stage.ENCRYPTING_UPLOADING,
                                    partLabel = partLabel,
                                ),
                            )
                        },
                    ),
                )

                val response = api.upload(
                    bearer = bearerProvider(),
                    file = filePart,
                    thumbnail = null, // the thumbnail belongs to part 0 only
                    encryptedName = ByteArrayRequestBody.text(codec.encryptMetadata(metadata)),
                    category = ByteArrayRequestBody.text(category.name),
                    folderId = request.folderId?.let { ByteArrayRequestBody.text(it) },
                    tags = ByteArrayRequestBody.text(codec.encryptTags(request.tags)),
                    mimeType = ByteArrayRequestBody.text(mimeType),
                    sizeBytes = ByteArrayRequestBody.text(part.length.toString()),
                    ivHex = ByteArrayRequestBody.text(ivHex),
                    thumbIvHex = null,
                    partIndex = ByteArrayRequestBody.text(part.index.toString()),
                    totalParts = ByteArrayRequestBody.text(totalParts.toString()),
                )

                when (val result = response.toApiResult { it.item }) {
                    is ApiResult.Success -> {
                        // Integrity: the stored row must match the part just
                        // encrypted, or the reassembled file would be corrupt
                        // with no signal anywhere. Fail + roll back instead.
                        val storedSize = response.body()?.item?.sizeBytes
                        if (storedSize != null && storedSize != part.length) {
                            rollbackParts(uploaded)
                            return ApiResult.Failure(
                                message = "$partLabel failed: server stored $storedSize bytes, expected ${part.length}",
                                code = INTEGRITY_CODE,
                            )
                        }
                        uploaded += UploadReceipt(
                            id = result.value.id,
                            tgMessageId = result.value.tgMessageId,
                            displayName = displayName,
                        )
                    }
                    is ApiResult.Failure -> {
                        rollbackParts(uploaded)
                        return ApiResult.Failure(
                            message = "$partLabel failed: ${result.message}",
                            status = result.status,
                            code = result.code,
                            cause = result.cause,
                        )
                    }
                }
            }

            onProgress(
                Progress(
                    request.uri,
                    displayName,
                    sizeBytes,
                    sizeBytes,
                    Progress.Stage.DONE,
                    partLabel = "$totalParts/$totalParts",
                ),
            )
            // The first part is the handle the rest of the app uses.
            return ApiResult.Success(uploaded.first())
        } catch (t: Throwable) {
            // A throw mid-loop (gate cancel, network death, coroutine
            // cancellation) must not strand already-stored parts. The
            // clean-failure branch above already rolled back and returned,
            // so reaching here means the loop never got to report — roll
            // back under NonCancellable (a cancelled coroutine cannot run
            // the DELETE calls otherwise) and rethrow untouched.
            withContext(NonCancellable) { rollbackParts(uploaded) }
            throw t
        } finally {
            // The plaintext spool is the largest thing on disk; drop it even on
            // cancellation.
            runCatching { file.delete() }
        }
    }

    /**
     * Best-effort cleanup of parts already accepted by the server.
     *
     * A failure here is logged rather than surfaced: the user's actionable
     * problem is the failed part, and orphaned fragments are recoverable by
     * deleting them from the vault list.
     */
    private suspend fun rollbackParts(receipts: List<UploadReceipt>) {
        val bearer = bearerProvider()
        receipts.forEach { receipt ->
            runCatching { api.deleteItem(bearer, receipt.id) }
                .onFailure { Log.w(TAG, "could not roll back split part ${receipt.id}", it) }
        }
    }

    /**
     * @param onProgress called from a background thread on every 64 KB chunk
     */
    suspend fun execute(
        request: Request,
        onProgress: (Progress) -> Unit,
    ): ApiResult<UploadReceipt> {
        val localCopy: File? = null
        var workingFile: File? = null
        var displayName = "file"
        // Everything that can fail is inside the try — including the
        // content-resolver metadata queries that used to sit above it.
        // getType() threw SecurityException for an expired URI grant, which
        // escaped execute() and killed the process from the Vault screen's
        // unguarded app-scope launch ("crash on upload"). The other two
        // callers happened to guard their calls, which is why only the main
        // upload path crashed.
        return try {
            val resolver = context.contentResolver
            displayName = queryDisplayName(request.uri) ?: "encrypted-${System.currentTimeMillis()}.bin"
            // Retain read access for the whole upload where the provider allows
            // it. Picker grants are temporary by default and lapse when the
            // granting activity goes away; a queued batch must outlive that.
            // Providers without persistable grants throw here instead — expected,
            // ignored: the copy below still runs under the temporary grant.
            if (request.uri.scheme == "content") {
                runCatching {
                    resolver.takePersistableUriPermission(
                        request.uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            // Guarded: SecurityException (expired grant) and provider
            // misbehaviour degrade to the extension guess, never propagate.
            val mimeType = resolveMimeType({ resolver.getType(request.uri) }, displayName)
            val category = VaultCategory.classify(mimeType, displayName)

            onProgress(Progress(request.uri, displayName, 0, 0, Progress.Stage.PREPARING))
            // Stream the content URI into app cache so a RequestBody can read it
            // with random access and report an exact content length.
            val file = copyToCache(request.uri, displayName)
            workingFile = file
            val sizeBytes = file.length()
            if (sizeBytes <= 0L) {
                return ApiResult.Failure("File is empty or unreadable: $displayName", status = 400)
            }

            // Strip EXIF/GPS before anything is encrypted. This must happen
            // before the size is taken and before the split decision, because a
            // re-encode changes both.
            var plaintextFile = file
            if (request.stripExif && ExifScrubber.supports(mimeType)) {
                val scrubbed = ExifScrubber.scrub(context, request.uri, mimeType)
                if (scrubbed.bytes != null && !scrubbed.passedThrough) {
                    val replacement = File(file.parentFile, "scrubbed-${file.name}").apply {
                        writeBytes(scrubbed.bytes)
                    }
                    // Replace rather than upload both: the original still holds
                    // the GPS block we just removed.
                    if (!file.delete()) Log.w(TAG, "could not delete the pre-scrub copy")
                    plaintextFile = replacement
                    workingFile = replacement
                } else if (scrubbed.warning != null) {
                    Log.w(TAG, "keeping original metadata: ${scrubbed.warning}")
                }
            }
            val plaintextSize = plaintextFile.length()
            if (plaintextSize <= 0L) {
                return ApiResult.Failure("File is empty after processing: $displayName", status = 400)
            }

            // Hash the bytes that are about to be encrypted, not the original:
            // after EXIF scrubbing the file on disk is what the user will find
            // in their vault, so that is the thing a second copy would duplicate.
            //
            // The hash is taken here rather than after encryption because
            // ciphertext differs on every upload (fresh IV per file), so a
            // ciphertext digest could never match anything.
            val digest = withContext(Dispatchers.IO) { sha256Of(plaintextFile) }
            request.onDigest?.invoke(digest)

            val duplicate = request.isDuplicate?.invoke(digest, plaintextSize) ?: false
            if (duplicate) {
                onProgress(
                    Progress(
                        request.uri,
                        displayName,
                        plaintextSize,
                        plaintextSize,
                        Progress.Stage.DUPLICATE,
                    ),
                )
                return ApiResult.Failure(
                    "\"$displayName\" is already in your vault.",
                    status = 409,
                )
            }

            // Telegram rejects a single document above 2 GB, and the bridge
            // caps at MAX_UPLOAD_MB. Split first so the failure mode is a slow
            // upload rather than a rejected one after an hour of encryption.
            if (ChunkPlanner.requiresSplit(plaintextSize)) {
                return uploadSplit(
                    request = request,
                    file = plaintextFile,
                    displayName = displayName,
                    mimeType = mimeType,
                    category = category,
                    sizeBytes = plaintextSize,
                    audio = null,
                    onProgress = onProgress,
                )
            }
            // Everything below reads the scrubbed file.
            val uploadFile = plaintextFile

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
                plainSizeBytes = plaintextSize,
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
                    file = uploadFile,
                    aesKey = request.aesKey,
                    iv = iv,
                    gate = request.gate,
                    onProgress = { written ->
                        onProgress(
                            Progress(
                                request.uri,
                                displayName,
                                written,
                                plaintextSize,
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

            onProgress(
                Progress(request.uri, displayName, plaintextSize, plaintextSize, Progress.Stage.FINALISING),
            )

            val response = api.upload(
                bearer = bearerProvider(),
                file = filePart,
                thumbnail = thumbPart,
                encryptedName = ByteArrayRequestBody.text(encryptedName),
                category = ByteArrayRequestBody.text(category.name),
                folderId = request.folderId?.let { ByteArrayRequestBody.text(it) },
                tags = ByteArrayRequestBody.text(encryptedTags),
                mimeType = ByteArrayRequestBody.text(mimeType),
                // The server validates this against the multipart part length,
                // so it must be the scrubbed size that is actually uploaded.
                sizeBytes = ByteArrayRequestBody.text(plaintextSize.toString()),
                ivHex = ByteArrayRequestBody.text(ivHex),
                thumbIvHex = encryptedThumb?.let { ByteArrayRequestBody.text(it.ivHex) },
                partIndex = null,
                totalParts = null,
            )

            val mapped = response.toApiResult { body ->
                UploadReceipt(
                    id = body.item.id,
                    tgMessageId = body.item.tgMessageId,
                    displayName = displayName,
                )
            }
            // Integrity: the bridge echoes the stored row; its size must be
            // the plaintext size just encrypted. A mismatch means something
            // between socket and storage mangled the upload — report it
            // instead of filing a corrupt copy as success. (The row does
            // exist server-side; a retry is caught by duplicate detection
            // rather than double-storing.)
            val result = if (mapped is ApiResult.Success) {
                val storedSize = response.body()?.item?.sizeBytes
                if (storedSize != null && storedSize != plaintextSize) {
                    ApiResult.Failure(
                        message = "Server stored $storedSize bytes but $plaintextSize were sent",
                        code = INTEGRITY_CODE,
                    )
                } else {
                    mapped
                }
            } else {
                mapped
            }
            result.also { res ->
                val stage = if (res.isSuccess) Progress.Stage.DONE else Progress.Stage.FAILED
                onProgress(Progress(request.uri, displayName, sizeBytes, sizeBytes, stage))
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "upload failed for $displayName", t)
            ApiResult.Failure(
                message = describeUploadFailure(t),
                cause = t,
            )
        } finally {
            localCopy?.delete()
            workingFile?.delete()
        }
    }

    /**
     * Streams the file through SHA-256 without loading it into memory.
     *
     * A 2 GB video hashed with `readBytes()` would be an instant OOM on a phone;
     * a 64 KB buffer keeps it at constant memory and still touches every byte.
     */
    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
            // The buffer held plaintext; clear it on the way out.
            buffer.fill(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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

    companion object {
        private const val TAG = "UploadFileUseCase"

        /** ApiResult code for a stored-size mismatch (see integrity checks). */
        const val INTEGRITY_CODE = "INTEGRITY_MISMATCH"
        private const val DEFAULT_BUFFER = 128 * 1024

        /**
         * Resolves a MIME type from the provider, falling back to the file
         * extension when the provider has none — or throws. [getType] goes
         * through a content provider: SecurityException when the read grant
         * has expired, IllegalArgumentException/RemoteException from
         * misbehaving providers. Either must degrade to the extension guess
         * rather than escape and crash the caller.
         */
        internal fun resolveMimeType(getType: () -> String?, displayName: String): String =
            runCatching { getType() }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: guessMimeType(displayName)

        /** Plain-language upload failure text; expired grants say to re-pick. */
        internal fun describeUploadFailure(t: Throwable): String = when (t) {
            is SecurityException ->
                "Couldn't read that file - the app's permission to it has expired. Please pick the file again."
            is java.io.IOException -> describeNetworkError(t)
            else -> t.message ?: "Upload failed"
        }

    internal fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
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

    }
}
