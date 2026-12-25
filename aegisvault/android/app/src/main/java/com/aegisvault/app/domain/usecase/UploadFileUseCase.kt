package com.aegisvault.app.domain.usecase

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.aegisvault.app.core.crypto.AesCtrEngine
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.crypto.AudioMetadataReader
import com.aegisvault.app.core.crypto.ChunkPlanner
import com.aegisvault.app.core.crypto.ByteSource
import com.aegisvault.app.core.crypto.FileByteSource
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
import com.aegisvault.app.data.remote.dto.UploadSessionInitRequest
import com.aegisvault.app.domain.model.UploadReceipt
import com.aegisvault.app.domain.model.VaultCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * One resumable-upload session: its server id plus the hex IV its
 * ciphertext is being produced with. IVs are not secret; key material
 * never appears here (that is what makes persisting this safe).
 */
data class ResumeSession(val sessionId: String, val ivHex: String)

/**
 * End-to-end upload for one picked/shared file:
 *
 *  1. resolve a real file on disk (content:// URIs are copied to cache)
 *  2. classify by MIME type
 *  3. build an encrypted thumbnail (images/videos only, < 25 KB)
 *  4. stream the file through the authenticated v2 segment format
 *     (AES-256-GCM chunks) straight into the multipart body or resumable spool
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
        /**
         * Resumable-upload sessions already started server-side for this
         * file, keyed by part ("single" or "part-<index>"). Supplied when
         * restoring after process death; updated live via [onResumeSession]
         * as sessions start so an engine retry resumes mid-file instead of
         * restarting. Pass a concurrent map to observe those updates.
         */
        val resumeSessions: Map<String, ResumeSession> = emptyMap(),
        /** Notified whenever a resumable session starts (intent persistence). */
        val onResumeSession: ((partKey: String, session: ResumeSession) -> Unit)? = null,
        /**
         * Prefer the resumable chunked protocol. Bridges predating it
         * answer 404 on init and the upload falls back to single-shot
         * POST /upload for that attempt.
         */
        val resumableUploads: Boolean = true,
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
        contentSha256: String?,
        fileNonce: ByteArray,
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

                val partKey = "part-${part.index}"
                val existingSession = request.resumeSessions[partKey]
                    ?.takeIf { resumeIv(it) != null }

                // Each part gets its own IV. Reusing one across parts would
                // repeat the CTR keystream between them, which leaks the XOR of
                // two plaintext regions. A resumed session reuses ITS IV: the
                // spooled ciphertext was produced with exactly those bytes.
                val iv = existingSession?.let { resumeIv(it)!! } ?: AesCtrEngine.newIv()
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
                    // Authenticated v2 linkage: this row's segment slice of
                    // the logical file, cross-checked against the segment
                    // header on every read.
                    payloadFormat = "v2",
                    segmentPlainSizeBytes = part.length,
                    segmentPlainOffsetBytes = part.offset,
                    totalPlainSizeBytes = sizeBytes,
                )
                val encryptedName = codec.encryptMetadata(metadata)
                val encryptedTags = codec.encryptTags(request.tags)

                // Resumable chunks first; bridges without /uploads routes
                // answer 404 on init and fall back to the legacy part upload.
                // The v2 segment for this part: shared file nonce, part's own
                // slice recorded in the header (and in the metadata above).
                val partHeader = AuthenticatedPayload.Header(
                    fileNonce = fileNonce,
                    totalPlainSize = sizeBytes,
                    segmentIndex = part.index,
                    totalParts = totalParts,
                    segmentOffset = part.offset,
                    segmentPlainSize = part.length,
                    chunkSize = AuthenticatedPayload.DEFAULT_CHUNK_SIZE,
                )
                val partHeaderBytes = AuthenticatedPayload.buildHeader(partHeader)
                val partStoredSize = AuthenticatedPayload.storedSize(part.length)

                val partResult: ApiResult<UploadReceipt> = if (request.resumableUploads) {
                    when (
                        val chunked = uploadRegionResumable(
                            file = file,
                            regionLength = partStoredSize,
                            existing = existingSession,
                            producer = producerFingerprint(fileNonce, partKey),
                            gate = request.gate,
                            produceBytes = v2Producer(
                                request.aesKey, partHeaderBytes, partHeader, part.offset,
                            ),
                            plainProgress = { storedOff ->
                                AuthenticatedPayload.plainBytesForStoredOffset(partHeader, storedOff)
                            },
                            onSession = { sid ->
                                rememberSession(request, partKey, ResumeSession(sid, ivHex))
                            },
                            onProgress = { regionBytes ->
                                onProgress(
                                    Progress(
                                        request.uri,
                                        displayName,
                                        part.offset + regionBytes,
                                        sizeBytes,
                                        Progress.Stage.ENCRYPTING_UPLOADING,
                                        partLabel = partLabel,
                                    ),
                                )
                            },
                        )
                    ) {
                        is ChunkOutcome.Done -> completeResumable(
                            sessionId = chunked.sessionId,
                            thumbnail = null,
                            encryptedName = encryptedName,
                            encryptedTags = encryptedTags,
                            category = category,
                            folderId = request.folderId,
                            mimeType = mimeType,
                            ivHex = ivHex,
                            thumbIvHex = null,
                            partIndex = part.index,
                            totalParts = totalParts,
                            expectedSize = partStoredSize,
                            contentSha256 = contentSha256,
                            displayName = displayName,
                        )
                        ChunkOutcome.Unsupported -> legacyPartUpload(
                            file = file,
                            aesKey = request.aesKey,
                            iv = iv,
                            offset = part.offset,
                            length = part.length,
                            gate = request.gate,
                            encryptedName = encryptedName,
                            encryptedTags = encryptedTags,
                            category = category,
                            folderId = request.folderId,
                            mimeType = mimeType,
                            ivHex = ivHex,
                            partIndex = part.index,
                            totalParts = totalParts,
                            totalPlainSizeBytes = sizeBytes,
                            fileNonce = fileNonce,
                            contentSha256 = contentSha256,
                            displayName = displayName,
                            onProgress = { overall ->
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
                        )
                        is ChunkOutcome.Failed -> chunked.failure
                    }
                } else {
                    legacyPartUpload(
                        file = file,
                        aesKey = request.aesKey,
                        iv = iv,
                        offset = part.offset,
                        length = part.length,
                        gate = request.gate,
                        encryptedName = encryptedName,
                        encryptedTags = encryptedTags,
                        category = category,
                        folderId = request.folderId,
                        mimeType = mimeType,
                        ivHex = ivHex,
                        partIndex = part.index,
                        totalParts = totalParts,
                        totalPlainSizeBytes = sizeBytes,
                        fileNonce = fileNonce,
                        contentSha256 = contentSha256,
                        displayName = displayName,
                        onProgress = { overall ->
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
                    )
                }

                when (val result = partResult) {
                    is ApiResult.Success -> uploaded += result.value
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


    // ------------------------------------------------------------------
    // Resumable chunked transport
    //
    // The legacy single-shot POST /upload loses everything on a dropped
    // connection. The resumable protocol spools ciphertext server-side chunk
    // by chunk under absolute offsets: after any failure the client polls
    // the session status and continues from the server's byte count. V2
    // segment encryption is deterministic per chunk (nonces derived from
    // the file nonce), so any stored range can be re-derived on demand and
    // a resumed session continues byte-identically (see v2Producer). Old
    // bridges 404 on init -> Unsupported -> the single-shot path below.
    // ------------------------------------------------------------------

    private sealed interface ChunkOutcome {
        data class Done(val sessionId: String) : ChunkOutcome

        /** Bridge predates /uploads routes; caller falls back to legacy. */
        data object Unsupported : ChunkOutcome

        data class Failed(val failure: ApiResult.Failure) : ChunkOutcome
    }

    private sealed interface InitOutcome {
        data class Started(val sessionId: String) : InitOutcome
        data object Unsupported : InitOutcome
        data class Failed(val failure: ApiResult.Failure) : InitOutcome
    }

    private sealed interface Resync {
        data class Offset(val offset: Long) : Resync
        data object Gone : Resync
        data object Unknown : Resync
    }

    private sealed interface ChunkSend {
        data class Sent(val received: Long) : ChunkSend
        data object Gone : ChunkSend
        data class Retryable(val failure: ApiResult.Failure) : ChunkSend
    }

    /**
     * Fingerprint of the byte producer for one region: binds the payload
     * format, this attempt's per-file nonce, and the part key. Stored by
     * the server at session init and checked before a restored session is
     * appended to. A restarted attempt (process death, engine retry) mints
     * a fresh file nonce, so its fingerprint differs from the spooled
     * session's and the client aborts + restarts instead of splicing two
     * producers' bytes into one payload. Within one attempt the nonce is
     * constant, so in-attempt chunk retries still resume mid-file.
     */
    private fun producerFingerprint(fileNonce: ByteArray, partKey: String): String {
        val material = "aegisvault-producer-v2|" +
            VaultCryptoEngine.toHex(fileNonce) + "|" + partKey
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
        return VaultCryptoEngine.toHex(digest)
    }

    /** The IV bytes of a stored resume session, or null when unusable. */
    private fun resumeIv(session: ResumeSession): ByteArray? =
        runCatching { VaultCryptoEngine.fromHex(session.ivHex) }.getOrNull()
            ?.takeIf { it.size == AesCtrEngine.BLOCK_SIZE }

    /** Records a freshly started session in the request + its persistence hook. */
    private fun rememberSession(request: Request, partKey: String, session: ResumeSession) {
        (request.resumeSessions as? MutableMap<String, ResumeSession>)?.put(partKey, session)
        request.onResumeSession?.invoke(partKey, session)
    }

    private fun chunkBackoffMs(failures: Int): Long =
        minOf(30_000L, 1_000L * (1L shl failures.coerceAtMost(5)))

    private suspend fun initResumableSession(
        bearer: String,
        regionLength: Long,
        producer: String? = null,
    ): InitOutcome {
        val response = try {
            api.initUploadSession(bearer, UploadSessionInitRequest(regionLength, producer))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return InitOutcome.Failed(ApiResult.Failure(describeUploadFailure(t), cause = t))
        }
        return when (val mapped = response.toApiResult { it.uploadId }) {
            is ApiResult.Success -> InitOutcome.Started(mapped.value)
            is ApiResult.Failure ->
                if (mapped.status == 404) InitOutcome.Unsupported else InitOutcome.Failed(mapped)
        }
    }

    private suspend fun resumeOffset(
        bearer: String,
        sessionId: String,
        regionLength: Long,
        expectedProducer: String? = null,
    ): Resync {
        val response = try {
            api.uploadSessionStatus(bearer, sessionId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return Resync.Unknown
        }
        if (!response.isSuccessful) {
            return if (response.code() == 404) Resync.Gone else Resync.Unknown
        }
        val body = response.body() ?: return Resync.Unknown
        val producerMatches = expectedProducer == null || body.producer == expectedProducer
        return if (body.sizeBytes == regionLength && body.receivedBytes in 0..regionLength &&
            producerMatches
        ) {
            Resync.Offset(body.receivedBytes)
        } else {
            Resync.Unknown
        }
    }

    /**
     * Builds the resumable byte producer for one v2 segment: any stored
     * range of the segment, re-derived deterministically from the plaintext
     * source. Encryption is identical on every call, so a resumed session
     * continues byte-for-byte where the previous attempt spooled to.
     */
    private fun v2Producer(
        aesKey: ByteArray,
        headerBytes: ByteArray,
        header: AuthenticatedPayload.Header,
        segmentPlainOffset: Long,
    ): (ByteSource, Long, Int) -> ByteArray = { source, storedOffset, length ->
        AuthenticatedPayload.storedRangeBytes(
            aesKey = aesKey,
            headerBytes = headerBytes,
            header = header,
            source = source,
            segmentPlainOffset = segmentPlainOffset,
            storedOffset = storedOffset,
            length = length,
        )
    }

    private suspend fun trySendChunk(
        bearer: String,
        sessionId: String,
        produceBytes: (ByteSource, Long, Int) -> ByteArray,
        source: FileByteSource,
        chunkLen: Int,
        regionOffset: Long,
        regionLength: Long,
    ): ChunkSend {
        val ciphertext = try {
            withContext(Dispatchers.IO) {
                produceBytes(source, regionOffset, chunkLen)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return ChunkSend.Retryable(ApiResult.Failure(describeUploadFailure(t), cause = t))
        }
        val range = "bytes $regionOffset-${regionOffset + chunkLen - 1}/$regionLength"
        val response = try {
            api.uploadChunk(
                bearer,
                sessionId,
                range,
                ByteArrayRequestBody(ciphertext, ByteArrayRequestBody.OCTET_STREAM),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return ChunkSend.Retryable(ApiResult.Failure(describeUploadFailure(t), cause = t))
        }
        if (response.isSuccessful) {
            val received = response.body()?.receivedBytes
            val advanced = if (received != null && received in regionOffset..regionLength) {
                received
            } else {
                regionOffset + chunkLen
            }
            return ChunkSend.Sent(advanced)
        }
        if (response.code() == 404) return ChunkSend.Gone
        val failure = response.toApiResult { it } as ApiResult.Failure
        return ChunkSend.Retryable(failure)
    }

    /**
     * Pushes one stored region through resumable sessions, resuming
     * [existing] when the bridge still holds it. [produceBytes] turns a
     * stored-range request into bytes; [plainProgress] maps a stored offset
     * to the plaintext bytes it covers (identity for formats whose stored
     * and plain sizes coincide). [onProgress] reports plaintext bytes
     * within the region; [onSession] fires for every newly started session
     * so the caller can persist the resume pointer.
     */
    private suspend fun uploadRegionResumable(
        file: File,
        regionLength: Long,
        existing: ResumeSession?,
        producer: String? = null,
        gate: TransferGate?,
        produceBytes: (ByteSource, Long, Int) -> ByteArray,
        plainProgress: (storedOffset: Long) -> Long = { it },
        onSession: (sessionId: String) -> Unit,
        onProgress: (regionBytes: Long) -> Unit,
    ): ChunkOutcome {
        val bearer = bearerProvider()
        var sessionId: String? = null
        var offset = 0L

        if (existing != null) {
            // Strict producer check: a restored session is only appended to
            // when the server confirms the same producer filled it. Null
            // (legacy session/bridge) or a different fingerprint aborts it
            // below and starts fresh under the current producer.
            when (
                val resync = resumeOffset(
                    bearer, existing.sessionId, regionLength, expectedProducer = producer,
                )
            ) {
                is Resync.Offset -> {
                    sessionId = existing.sessionId
                    offset = resync.offset
                    onProgress(plainProgress(offset))
                }
                else -> runCatching { api.abortUploadSession(bearer, existing.sessionId) }
            }
        }

        suspend fun startSession(): ChunkOutcome? =
            when (val init = initResumableSession(bearer, regionLength, producer)) {
                is InitOutcome.Started -> {
                    sessionId = init.sessionId
                    offset = 0L
                    onSession(init.sessionId)
                    null
                }
                InitOutcome.Unsupported -> ChunkOutcome.Unsupported
                is InitOutcome.Failed -> ChunkOutcome.Failed(init.failure)
            }

        if (sessionId == null) {
            startSession()?.let { return it }
        }

        val source = FileByteSource(file)
        try {
            var failures = 0
            while (offset < regionLength) {
                // Pause/cancel/policy gate between chunks. A cancelled gate
                // throws IOException out of the loop (split rollback and the
                // engine's CANCELLED handling take it from there); a policy
                // hold simply waits here with the session spooled safely.
                gate?.awaitOpen()
                val chunkLen = minOf(RESUMABLE_CHUNK_BYTES.toLong(), regionLength - offset).toInt()
                when (
                    val send = trySendChunk(
                        bearer = bearer,
                        sessionId = sessionId!!,
                        produceBytes = produceBytes,
                        source = source,
                        chunkLen = chunkLen,
                        regionOffset = offset,
                        regionLength = regionLength,
                    )
                ) {
                    is ChunkSend.Sent -> {
                        offset = send.received
                        failures = 0
                        onProgress(plainProgress(offset))
                    }
                    ChunkSend.Gone -> {
                        runCatching { api.abortUploadSession(bearer, sessionId!!) }
                        startSession()?.let { return it }
                    }
                    is ChunkSend.Retryable -> {
                        failures++
                        if (failures > MAX_CHUNK_FAILURES) return ChunkOutcome.Failed(send.failure)
                        delay(chunkBackoffMs(failures))
                        when (val resync = resumeOffset(bearer, sessionId!!, regionLength)) {
                            is Resync.Offset -> offset = resync.offset
                            Resync.Gone -> {
                                startSession()?.let { return it }
                            }
                            Resync.Unknown -> Unit // keep offset; retry the chunk
                        }
                    }
                }
            }
            return ChunkOutcome.Done(sessionId!!)
        } finally {
            source.close()
        }
    }

    /**
     * Finalizes one resumable region. Integrity-checked exactly like the
     * legacy path: the stored row's size must equal [expectedSize] (the
     * segment's stored/ciphertext size for v2).
     */
    private suspend fun completeResumable(
        sessionId: String,
        thumbnail: MultipartBody.Part?,
        encryptedName: String,
        encryptedTags: String,
        category: VaultCategory,
        folderId: String?,
        mimeType: String,
        ivHex: String,
        thumbIvHex: String?,
        partIndex: Int?,
        totalParts: Int?,
        expectedSize: Long,
        contentSha256: String? = null,
        displayName: String,
    ): ApiResult<UploadReceipt> {
        val response = api.completeUploadSession(
            bearer = bearerProvider(),
            id = sessionId,
            thumbnail = thumbnail,
            encryptedName = ByteArrayRequestBody.text(encryptedName),
            category = ByteArrayRequestBody.text(category.name),
            folderId = folderId?.let { ByteArrayRequestBody.text(it) },
            tags = ByteArrayRequestBody.text(encryptedTags),
            mimeType = ByteArrayRequestBody.text(mimeType),
            sizeBytes = ByteArrayRequestBody.text(expectedSize.toString()),
            ivHex = ByteArrayRequestBody.text(ivHex),
            thumbIvHex = thumbIvHex?.let { ByteArrayRequestBody.text(it) },
            partIndex = partIndex?.let { ByteArrayRequestBody.text(it.toString()) },
            totalParts = totalParts?.let { ByteArrayRequestBody.text(it.toString()) },
            contentSha256 = contentSha256?.let { ByteArrayRequestBody.text(it) },
        )
        val mapped = response.toApiResult { body ->
            UploadReceipt(
                id = body.item.id,
                tgMessageId = body.item.tgMessageId,
                displayName = displayName,
            )
        }
        if (mapped is ApiResult.Success) {
            val storedSize = response.body()?.item?.sizeBytes
            if (storedSize != null && storedSize != expectedSize) {
                return ApiResult.Failure(
                    message = "Server stored $storedSize bytes but $expectedSize were sent",
                    code = INTEGRITY_CODE,
                )
            }
        }
        return mapped
    }

    /**
     * Single-shot POST /upload for one split part: the transport the
     * resumable protocol replaces, kept as fallback for bridges without
     * /uploads routes. [onProgress] reports whole-file bytes.
     */
    private suspend fun legacyPartUpload(
        file: File,
        aesKey: ByteArray,
        iv: ByteArray,
        offset: Long,
        length: Long,
        gate: TransferGate?,
        encryptedName: String,
        encryptedTags: String,
        category: VaultCategory,
        folderId: String?,
        mimeType: String,
        ivHex: String,
        partIndex: Int,
        totalParts: Int,
        totalPlainSizeBytes: Long,
        fileNonce: ByteArray,
        contentSha256: String?,
        displayName: String,
        onProgress: (overallBytes: Long) -> Unit,
    ): ApiResult<UploadReceipt> {
        // Single-shot, but still v2: the segment format is opaque to any
        // bridge, old or new, and the stored size differs from plaintext.
        val storedSize = AuthenticatedPayload.storedSize(length)
        val filePart = MultipartBody.Part.createFormData(
            name = "file",
            filename = "payload.bin",
            body = EncryptingRequestBody(
                file = file,
                aesKey = aesKey,
                iv = iv,
                offset = offset,
                length = length,
                gate = gate,
                v2FileNonce = fileNonce,
                v2TotalPlainSizeBytes = totalPlainSizeBytes,
                v2SegmentIndex = partIndex,
                v2TotalParts = totalParts,
                onProgress = { written -> onProgress(offset + written) },
            ),
        )
        val response = api.upload(
            bearer = bearerProvider(),
            file = filePart,
            thumbnail = null, // the thumbnail belongs to part 0 only
            encryptedName = ByteArrayRequestBody.text(encryptedName),
            category = ByteArrayRequestBody.text(category.name),
            folderId = folderId?.let { ByteArrayRequestBody.text(it) },
            tags = ByteArrayRequestBody.text(encryptedTags),
            mimeType = ByteArrayRequestBody.text(mimeType),
            sizeBytes = ByteArrayRequestBody.text(storedSize.toString()),
            ivHex = ByteArrayRequestBody.text(ivHex),
            thumbIvHex = null,
            partIndex = ByteArrayRequestBody.text(partIndex.toString()),
            totalParts = ByteArrayRequestBody.text(totalParts.toString()),
            contentSha256 = contentSha256?.let { ByteArrayRequestBody.text(it) },
        )
        val mapped = response.toApiResult { body ->
            UploadReceipt(
                id = body.item.id,
                tgMessageId = body.item.tgMessageId,
                displayName = displayName,
            )
        }
        if (mapped is ApiResult.Success) {
            val reportedSize = response.body()?.item?.sizeBytes
            if (reportedSize != null && reportedSize != storedSize) {
                return ApiResult.Failure(
                    message = "Server stored $reportedSize bytes but $storedSize were sent",
                    code = INTEGRITY_CODE,
                )
            }
        }
        return mapped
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
                    contentSha256 = digest,
                    fileNonce = AuthenticatedPayload.newFileNonce(),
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

            // Authenticated v2 segment identity for this upload. One file
            // nonce per logical file (shared by every split part above);
            // per-chunk nonces derive from it deterministically.
            val fileNonce = AuthenticatedPayload.newFileNonce()
            val segmentHeader = AuthenticatedPayload.Header(
                fileNonce = fileNonce,
                totalPlainSize = plaintextSize,
                segmentIndex = 0,
                totalParts = 1,
                segmentOffset = 0,
                segmentPlainSize = plaintextSize,
                chunkSize = AuthenticatedPayload.DEFAULT_CHUNK_SIZE,
            )
            val segmentHeaderBytes = AuthenticatedPayload.buildHeader(segmentHeader)
            val expectedStoredSize = AuthenticatedPayload.storedSize(plaintextSize)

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
                payloadFormat = "v2",
                segmentPlainSizeBytes = plaintextSize,
                segmentPlainOffsetBytes = 0L,
                totalPlainSizeBytes = plaintextSize,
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
                    v2FileNonce = fileNonce,
                    v2TotalPlainSizeBytes = plaintextSize,
                    v2SegmentIndex = 0,
                    v2TotalParts = 1,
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

            // Resumable chunked transport first; a bridge predating /uploads
            // answers 404 on init and this attempt falls back to the legacy
            // single-shot upload below, byte-for-byte the old behavior.
            val resumableResult: ApiResult<UploadReceipt>? = if (request.resumableUploads) {
                val existingSession = request.resumeSessions[SINGLE_PART_KEY]
                    ?.takeIf { resumeIv(it) != null }
                when (
                    val chunked = uploadRegionResumable(
                        file = uploadFile,
                        regionLength = expectedStoredSize,
                        existing = existingSession,
                        producer = producerFingerprint(fileNonce, SINGLE_PART_KEY),
                        gate = request.gate,
                        produceBytes = v2Producer(
                            request.aesKey, segmentHeaderBytes, segmentHeader, 0L,
                        ),
                        plainProgress = { storedOff ->
                            AuthenticatedPayload.plainBytesForStoredOffset(segmentHeader, storedOff)
                        },
                        onSession = { sid ->
                            rememberSession(
                                request,
                                SINGLE_PART_KEY,
                                ResumeSession(sid, ivHex),
                            )
                        },
                        onProgress = { regionBytes ->
                            onProgress(
                                Progress(
                                    request.uri,
                                    displayName,
                                    regionBytes,
                                    plaintextSize,
                                    Progress.Stage.ENCRYPTING_UPLOADING,
                                ),
                            )
                        },
                    )
                ) {
                    is ChunkOutcome.Done -> {
                        val completed = completeResumable(
                            sessionId = chunked.sessionId,
                            thumbnail = thumbPart,
                            encryptedName = encryptedName,
                            encryptedTags = encryptedTags,
                            category = category,
                            folderId = request.folderId,
                            mimeType = mimeType,
                            ivHex = ivHex,
                            thumbIvHex = encryptedThumb?.ivHex,
                            partIndex = null,
                            totalParts = null,
                            expectedSize = expectedStoredSize,
                            contentSha256 = digest,
                            displayName = displayName,
                        )
                        onProgress(
                            Progress(
                                request.uri,
                                displayName,
                                plaintextSize,
                                plaintextSize,
                                if (completed.isSuccess) Progress.Stage.DONE else Progress.Stage.FAILED,
                            ),
                        )
                        completed
                    }
                    ChunkOutcome.Unsupported -> null
                    is ChunkOutcome.Failed -> chunked.failure
                }
            } else {
                null
            }

            val result: ApiResult<UploadReceipt> = resumableResult ?: run {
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
                // so it must be the stored (v2 ciphertext) size uploaded.
                sizeBytes = ByteArrayRequestBody.text(expectedStoredSize.toString()),
                ivHex = ByteArrayRequestBody.text(ivHex),
                thumbIvHex = encryptedThumb?.let { ByteArrayRequestBody.text(it.ivHex) },
                partIndex = null,
                totalParts = null,
                contentSha256 = ByteArrayRequestBody.text(digest),
            )

            val mapped = response.toApiResult { body ->
                UploadReceipt(
                    id = body.item.id,
                    tgMessageId = body.item.tgMessageId,
                    displayName = displayName,
                )
            }
            // Integrity: the bridge echoes the stored row; its size must be
            // the stored size just encrypted. A mismatch means something
            // between socket and storage mangled the upload — report it
            // instead of filing a corrupt copy as success. (The row does
            // exist server-side; a retry is caught by duplicate detection
            // rather than double-storing.)
            val legacyResult = if (mapped is ApiResult.Success) {
                val storedSize = response.body()?.item?.sizeBytes
                if (storedSize != null && storedSize != expectedStoredSize) {
                    ApiResult.Failure(
                        message = "Server stored $storedSize bytes but $expectedStoredSize were sent",
                        code = INTEGRITY_CODE,
                    )
                } else {
                    mapped
                }
            } else {
                mapped
            }
            legacyResult.also { res ->
                val stage = if (res.isSuccess) Progress.Stage.DONE else Progress.Stage.FAILED
                onProgress(Progress(request.uri, displayName, sizeBytes, sizeBytes, stage))
            }
            legacyResult
            }
            result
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

        /** Part key for whole-file resumable sessions in [Request.resumeSessions]. */
        const val SINGLE_PART_KEY = "single"

        /** Ciphertext chunk pushed per resumable request (4 MiB). */
        const val RESUMABLE_CHUNK_BYTES: Int = 4 * 1024 * 1024

        /** Consecutive chunk failures tolerated before the upload fails. */
        const val MAX_CHUNK_FAILURES: Int = 5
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
