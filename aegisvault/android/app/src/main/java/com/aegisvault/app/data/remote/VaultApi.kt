package com.aegisvault.app.data.remote

import com.aegisvault.app.data.remote.dto.DeleteResponse
import com.aegisvault.app.data.remote.dto.HealthResponse
import com.aegisvault.app.data.remote.dto.IndexBackupResponse
import com.aegisvault.app.data.remote.dto.KeyBackupResponse
import com.aegisvault.app.data.remote.dto.ItemResponse
import com.aegisvault.app.data.remote.dto.ItemsResponse
import com.aegisvault.app.data.remote.dto.PatchItemRequest
import com.aegisvault.app.data.remote.dto.PingResponse
import com.aegisvault.app.data.remote.dto.SyncChangesResponse
import com.aegisvault.app.data.remote.dto.ReconcileResponse
import com.aegisvault.app.data.remote.dto.TrashPurgeResponse
import com.aegisvault.app.data.remote.dto.UploadSessionInitRequest
import com.aegisvault.app.data.remote.dto.UploadSessionResponse
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/**
 * Retrofit contract for the AegisVault Bridge.
 *
 * `@Streaming` is mandatory for `/stream/:id`: without it Retrofit buffers the
 * whole body before returning, which defeats byte-range video playback.
 */
interface VaultApi {

    @GET("ping")
    suspend fun ping(): Response<PingResponse>

    @GET("health")
    suspend fun health(@Header("Authorization") bearer: String): Response<HealthResponse>

    @GET("items")
    suspend fun items(
        @Header("Authorization") bearer: String,
        @Query("category") category: String? = null,
        @Query("folder_id") folderId: String? = null,
        @Query("tag") tag: String? = null,
        @Query("limit") limit: Int = 500,
        @Query("offset") offset: Int = 0,
        /** `1` switches to the 30-day trash view. */
        @Query("trashed") trashed: Int? = null,
    ): Response<ItemsResponse>

    /**
     * Incremental sync feed: rows changed since the cursor plus deletion
     * tombstones, in (changed_at, id) ascending order. Bridges predating
     * the feed answer 404/501; the client falls back to a full snapshot.
     */
    @GET("items/changes")
    suspend fun changes(
        @Header("Authorization") bearer: String,
        @Query("after") after: String? = null,
        @Query("after_id") afterId: String = "",
        @Query("limit") limit: Int = 500,
    ): Response<SyncChangesResponse>

    @GET("items/{id}")
    suspend fun item(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<ItemResponse>

    @PATCH("items/{id}")
    suspend fun patchItem(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
        @Body body: PatchItemRequest,
    ): Response<ItemResponse>

    /** Moves an item to the 30-day trash (soft delete; nothing is removed remotely). */
    @POST("items/{id}/trash")
    suspend fun trashItem(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<ItemResponse>

    /** Restores an item from the trash. */
    @POST("items/{id}/restore")
    suspend fun restoreItem(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<ItemResponse>

    /**
     * Permanently deletes every trashed item.
     *
     * `force=1` ignores the server's 30-day window, which is what the user means
     * by "empty trash". Two-step protocol: first a `dryRun=1` call returns the
     * authoritative count (deleting nothing), then the real call echoes that
     * count in `X-Purge-Confirm-Count`. The bridge refuses a purge without a
     * matching count, so no unattended caller can empty the trash. One
     * round-trip per step instead of one per item: each per-item delete costs
     * a Telegram `deleteMessages` call, so a large trash used to mean minutes
     * of sequential requests.
     */
    @POST("items/trash/purge")
    suspend fun purgeTrash(
        @Header("Authorization") bearer: String,
        @Query("force") force: Int = 1,
        @Query("dryRun") dryRun: Int = 0,
        @Header("X-Purge-Confirm-Count") confirmCount: Int = -1,
    ): Response<TrashPurgeResponse>

    /**
     * Asks the bridge to forget items whose Telegram message was deleted from the channel
     * (for example in the Telegram app itself) and returns the ids it removed.
     */
    @POST("items/reconcile")
    suspend fun reconcile(
        @Header("Authorization") bearer: String,
    ): Response<ReconcileResponse>

    @DELETE("items/{id}")
    suspend fun deleteItem(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<DeleteResponse>

    @Multipart
    @POST("upload")
    suspend fun upload(
        @Header("Authorization") bearer: String,
        @Part file: MultipartBody.Part,
        @Part thumbnail: MultipartBody.Part?,
        @Part("encrypted_name") encryptedName: RequestBody,
        @Part("category") category: RequestBody,
        @Part("folder_id") folderId: RequestBody?,
        @Part("tags") tags: RequestBody,
        @Part("mime_type") mimeType: RequestBody,
        @Part("size_bytes") sizeBytes: RequestBody,
        @Part("iv_hex") ivHex: RequestBody,
        @Part("thumb_iv_hex") thumbIvHex: RequestBody?,
        /** 0-based position within a split upload; null when sent whole. */
        @Part("part_index") partIndex: RequestBody?,
        /** Total parts of a split upload; null when sent whole. Pair with [partIndex]. */
        @Part("total_parts") totalParts: RequestBody?,
        /** Plaintext SHA-256 hex for cross-device duplicate detection; null on old builds. */
        @Part("content_sha256") contentSha256: RequestBody? = null,
    ): Response<ItemResponse>

    // --- resumable chunked uploads -------------------------------------
    // Ciphertext spools server-side chunk by chunk under absolute
    // Content-Range offsets; status reports the spooled byte count so a
    // restarted upload resumes instead of restarting. Bridges older than
    // this protocol answer 404 on init and the client falls back to /upload.

    @POST("uploads/sessions")
    suspend fun initUploadSession(
        @Header("Authorization") bearer: String,
        @Body body: UploadSessionInitRequest,
    ): Response<UploadSessionResponse>

    @GET("uploads/sessions/{id}")
    suspend fun uploadSessionStatus(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<UploadSessionResponse>

    @PUT("uploads/sessions/{id}/chunks")
    suspend fun uploadChunk(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
        @Header("Content-Range") contentRange: String,
        @Body body: RequestBody,
    ): Response<UploadSessionResponse>

    @Multipart
    @POST("uploads/sessions/{id}/complete")
    suspend fun completeUploadSession(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
        @Part thumbnail: MultipartBody.Part?,
        @Part("encrypted_name") encryptedName: RequestBody,
        @Part("category") category: RequestBody,
        @Part("folder_id") folderId: RequestBody?,
        @Part("tags") tags: RequestBody,
        @Part("mime_type") mimeType: RequestBody,
        @Part("size_bytes") sizeBytes: RequestBody,
        @Part("iv_hex") ivHex: RequestBody,
        @Part("thumb_iv_hex") thumbIvHex: RequestBody?,
        @Part("part_index") partIndex: RequestBody?,
        @Part("total_parts") totalParts: RequestBody?,
        @Part("content_sha256") contentSha256: RequestBody? = null,
    ): Response<ItemResponse>

    @DELETE("uploads/sessions/{id}")
    suspend fun abortUploadSession(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<ResponseBody>

    /** Range-capable ciphertext stream; used by the custom ExoPlayer source. */
    @Streaming
    @GET("stream/{messageId}")
    suspend fun stream(
        @Header("Authorization") bearer: String,
        @Path("messageId") messageId: Long,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    /**
     * Uploads the client-encrypted index snapshot.
     *
     * The blob is already AES-GCM ciphertext: the server stores it opaquely in
     * `TG_CHANNEL_ID` so the vault index can be rebuilt from Telegram alone.
     */
    @Multipart
    @POST("backup-index")
    suspend fun backupIndex(
        @Header("Authorization") bearer: String,
        @Part blob: MultipartBody.Part,
    ): Response<IndexBackupResponse>

    /** Metadata for the newest snapshot, without downloading it. */
    @GET("latest-index/index")
    suspend fun latestIndex(
        @Header("Authorization") bearer: String,
    ): Response<IndexBackupResponse>

    /** The newest snapshot itself, as raw ciphertext to decrypt locally. */
    @Streaming
    @GET("backup-index/latest/blob")
    suspend fun latestIndexBlob(
        @Header("Authorization") bearer: String,
    ): Response<ResponseBody>

    /**
     * Uploads the encrypted master-key backup envelope.
     *
     * The blob is client-encrypted JSON (Argon2id password wrap and/or
     * recovery-key wrap of the vault master key). The server stores it
     * opaquely in the primary channel so a reinstall can recover the ORIGINAL
     * key; it never sees a password, recovery key, or master key.
     */
    @Multipart
    @POST("key-backup")
    suspend fun uploadKeyBackup(
        @Header("Authorization") bearer: String,
        @Part blob: MultipartBody.Part,
    ): Response<KeyBackupResponse>

    /** Metadata for the newest master-key backup, without downloading it. */
    @GET("key-backup/latest")
    suspend fun latestKeyBackup(
        @Header("Authorization") bearer: String,
    ): Response<KeyBackupResponse>

    /** The newest master-key envelope itself, as raw bytes to unwrap locally. */
    @Streaming
    @GET("key-backup/latest/blob")
    suspend fun latestKeyBackupBlob(
        @Header("Authorization") bearer: String,
    ): Response<ResponseBody>

    /** Metadata for the previous (rotated-out) master-key backup. */
    @GET("key-backup/previous")
    suspend fun previousKeyBackup(
        @Header("Authorization") bearer: String,
    ): Response<KeyBackupResponse>

    /** The previous envelope itself — the rollback target when the newest won't unwrap. */
    @Streaming
    @GET("key-backup/previous/blob")
    suspend fun previousKeyBackupBlob(
        @Header("Authorization") bearer: String,
    ): Response<ResponseBody>

    /** Debug helper: how the server resolves a Range header. */
    @GET("stream/{messageId}/describe")
    suspend fun describeRange(
        @Header("Authorization") bearer: String,
        @Path("messageId") messageId: Long,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    companion object {
        fun bearer(secret: String): String = "Bearer $secret"
    }
}
