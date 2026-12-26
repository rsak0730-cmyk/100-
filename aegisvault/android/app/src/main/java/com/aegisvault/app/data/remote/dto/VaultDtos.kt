package com.aegisvault.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/** Response of `GET /ping` (public, wakes the Render instance). */
data class PingResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("service") val service: String? = null,
    @SerializedName("uptimeSeconds") val uptimeSeconds: Long = 0,
    @SerializedName("time") val time: String? = null,
)

/** Row in the `vault_items` table as returned by the bridge. */
data class VaultItemDto(
    @SerializedName("id") val id: String,
    @SerializedName("encrypted_name") val encryptedName: String,
    @SerializedName("category") val category: String?,
    @SerializedName("folder_id") val folderId: String?,
    @SerializedName("tags") val tags: List<String>?,
    @SerializedName("mime_type") val mimeType: String?,
    @SerializedName("size_bytes") val sizeBytes: Long,
    @SerializedName("iv_hex") val ivHex: String,
    @SerializedName("thumb_iv_hex") val thumbIvHex: String?,
    @SerializedName("tg_message_id") val tgMessageId: Long,
    @SerializedName("thumb_message_id") val thumbMessageId: Long?,
    @SerializedName("created_at") val createdAt: String?,
    @SerializedName("updated_at") val updatedAt: String?,
    // --- multi-channel routing & split uploads (server >= 1.1) --------------
    /** `-100...` id of the channel holding this item's blobs; null = default. */
    @SerializedName("channel_id") val channelId: String? = null,
    /** Ciphertext-of-plaintext digest, used for duplicate detection. */
    @SerializedName("content_sha256") val contentSha256: String? = null,
    /** 0-based index when the payload was split into parts, else null. */
    @SerializedName("part_index") val partIndex: Int? = null,
    /** Total number of parts when split, else null. */
    @SerializedName("total_parts") val totalParts: Int? = null,
    /** True while the item sits in the 30-day trash window. */
    @SerializedName("is_trashed") val isTrashed: Boolean = false,
)

data class ItemsResponse(
    @SerializedName("items") val items: List<VaultItemDto> = emptyList(),
    @SerializedName("count") val count: Int = 0,
    @SerializedName("limit") val limit: Int = 0,
    @SerializedName("offset") val offset: Int = 0,
)

/**
 * One entry of `GET /items/changes`: a full item row, or a tombstone
 * (`deleted=true`, only id + changed_at present) for a hard-deleted item.
 * Ordered by (changed_at, id) ascending across both kinds.
 */
data class SyncChangeDto(
    @SerializedName("id") val id: String,
    @SerializedName("deleted") val deleted: Boolean = false,
    @SerializedName("changed_at") val changedAt: String? = null,
    @SerializedName("encrypted_name") val encryptedName: String = "",
    @SerializedName("category") val category: String? = null,
    @SerializedName("folder_id") val folderId: String? = null,
    @SerializedName("tags") val tags: List<String>? = null,
    @SerializedName("mime_type") val mimeType: String? = null,
    @SerializedName("size_bytes") val sizeBytes: Long = 0,
    @SerializedName("iv_hex") val ivHex: String = "",
    @SerializedName("thumb_iv_hex") val thumbIvHex: String? = null,
    @SerializedName("tg_message_id") val tgMessageId: Long = 0,
    @SerializedName("thumb_message_id") val thumbMessageId: Long? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null,
    @SerializedName("channel_id") val channelId: String? = null,
    @SerializedName("content_sha256") val contentSha256: String? = null,
    @SerializedName("part_index") val partIndex: Int? = null,
    @SerializedName("total_parts") val totalParts: Int? = null,
    @SerializedName("is_trashed") val isTrashed: Boolean = false,
) {
    fun toItemDto(): VaultItemDto = VaultItemDto(
        id = id,
        encryptedName = encryptedName,
        category = category,
        folderId = folderId,
        tags = tags,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        ivHex = ivHex,
        thumbIvHex = thumbIvHex,
        tgMessageId = tgMessageId,
        thumbMessageId = thumbMessageId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        channelId = channelId,
        contentSha256 = contentSha256,
        partIndex = partIndex,
        totalParts = totalParts,
        isTrashed = isTrashed,
    )
}

data class SyncCursorDto(
    @SerializedName("updated_at") val updatedAt: String? = null,
    @SerializedName("id") val id: String? = null,
)

data class SyncChangesResponse(
    @SerializedName("changes") val changes: List<SyncChangeDto> = emptyList(),
    @SerializedName("has_more") val hasMore: Boolean = false,
    @SerializedName("next_cursor") val nextCursor: SyncCursorDto? = null,
)

data class ItemResponse(
    @SerializedName("item") val item: VaultItemDto,
)

/**
 * Init body for a resumable upload session (POST /uploads/sessions).
 *
 * [producer] is an opaque fingerprint of the exact byte producer that will
 * fill the spool (payload format + per-file nonce + part key). The server
 * stores and echoes it; the client refuses to append to a restored session
 * whose fingerprint differs, so chunks from two producers can never splice.
 */
data class UploadSessionInitRequest(
    @SerializedName("size_bytes") val sizeBytes: Long,
    @SerializedName("producer") val producer: String? = null,
)

/** Session state returned by init/status/chunk calls on the resumable routes. */
data class UploadSessionResponse(
    @SerializedName("upload_id") val uploadId: String,
    @SerializedName("received_bytes") val receivedBytes: Long = 0,
    @SerializedName("size_bytes") val sizeBytes: Long = 0,
    /** Producer fingerprint stored at init; null on pre-guard bridges/sessions. */
    @SerializedName("producer") val producer: String? = null,
)

data class DeleteResponse(
    @SerializedName("deleted") val deleted: Boolean = false,
    @SerializedName("id") val id: String? = null,
)

data class TrashPurgeResponse(
    @SerializedName("purged") val purged: Int = 0,
    @SerializedName("ids") val ids: List<String> = emptyList(),
    /** Dry-run preview count (step 1 of the two-step purge); unused on a real purge. */
    @SerializedName("count") val count: Int = 0,
)

data class PatchItemRequest(
    @SerializedName("encrypted_name") val encryptedName: String? = null,
    @SerializedName("category") val category: String? = null,
    @SerializedName("folder_id") val folderId: String? = null,
    @SerializedName("tags") val tags: List<String>? = null,
)

data class ApiErrorBody(
    @SerializedName("error") val error: ApiError? = null,
)

data class ApiError(
    @SerializedName("message") val message: String? = null,
    @SerializedName("code") val code: String? = null,
    @SerializedName("field") val field: String? = null,
    @SerializedName("retryAfter") val retryAfter: Int? = null,
)

data class HealthResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("store") val store: String? = null,
    @SerializedName("memoryMb") val memoryMb: Int? = null,
)


/** Response of `POST /backup-index` and `GET /latest-index`. */
data class IndexBackupResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("backup") val backup: IndexBackupInfo? = null,
)

/** Response of `POST /key-backup` and `GET /key-backup/latest`. */
data class KeyBackupResponse(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("key_backup") val keyBackup: KeyBackupInfo? = null,
)

data class KeyBackupInfo(
    /** Null when the authoritative copy is the backend record and the Telegram fallback upload failed. */
    @SerializedName("message_id") val messageId: Long? = null,
    @SerializedName("size_bytes") val sizeBytes: Long = 0,
    @SerializedName("sha256") val sha256: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("channel_id") val channelId: String? = null,
    /** Dedicated-record generation (1-based); null for channel-only copies. */
    @SerializedName("record_version") val recordVersion: Int? = null,
    /** "database" (authoritative record) or "telegram" (fallback copy). */
    @SerializedName("source") val source: String? = null,
    /** True when this upload rotated current -> previous on the server. */
    @SerializedName("rotated") val rotated: Boolean? = null,
)

data class IndexBackupInfo(
    @SerializedName("message_id") val messageId: Long = 0,
    @SerializedName("size_bytes") val sizeBytes: Long = 0,
    @SerializedName("sha256") val sha256: String? = null,
    @SerializedName("version") val version: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("channel_id") val channelId: String? = null,
)
