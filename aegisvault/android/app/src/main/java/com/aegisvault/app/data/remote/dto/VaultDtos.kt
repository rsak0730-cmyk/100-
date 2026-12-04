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
)

data class ItemsResponse(
    @SerializedName("items") val items: List<VaultItemDto> = emptyList(),
    @SerializedName("count") val count: Int = 0,
    @SerializedName("limit") val limit: Int = 0,
    @SerializedName("offset") val offset: Int = 0,
)

data class ItemResponse(
    @SerializedName("item") val item: VaultItemDto,
)

data class DeleteResponse(
    @SerializedName("deleted") val deleted: Boolean = false,
    @SerializedName("id") val id: String? = null,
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
