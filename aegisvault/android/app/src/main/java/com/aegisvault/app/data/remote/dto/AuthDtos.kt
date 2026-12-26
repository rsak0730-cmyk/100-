package com.aegisvault.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Bridge account-auth DTOs (`/auth/...`, Batch 2 server / Batch 3 client).
 *
 * The account object is the bridge's own account (keyed by verified
 * Firebase UID server-side), never a client-supplied identity. The client
 * only ever sends a Firebase ID token in and receives opaque session
 * tokens out — see `auth/BackendAuthClient.kt`.
 */

data class AuthAccountDto(
    @SerializedName("id") val id: String = "",
    @SerializedName("email") val email: String? = null,
    @SerializedName("emailVerified") val emailVerified: Boolean = false,
    @SerializedName("providers") val providers: List<String> = emptyList(),
    @SerializedName("status") val status: String? = null,
    @SerializedName("quotaBytes") val quotaBytes: Long? = null,
    @SerializedName("createdAt") val createdAt: String? = null,
    @SerializedName("lastLoginAt") val lastLoginAt: String? = null,
)

/** GET /auth/me payload: { account } and nothing else. */
data class MeResponse(
    @SerializedName("account") val account: AuthAccountDto? = null,
)

/** One bridge session from GET /auth/devices. NEVER carries tokens. */
data class BackendDeviceResponse(
    @SerializedName("id") val id: String = "",
    @SerializedName("deviceLabel") val deviceLabel: String? = null,
    @SerializedName("createdAt") val createdAt: String? = null,
    @SerializedName("lastUsedAt") val lastUsedAt: String? = null,
    @SerializedName("current") val current: Boolean = false,
)

data class DeviceListResponse(
    @SerializedName("devices") val devices: List<BackendDeviceResponse> = emptyList(),
)

data class RevokeDeviceResponse(
    @SerializedName("revoked") val revoked: Boolean = false,
)

data class RevokeOthersResponse(
    @SerializedName("revoked") val revoked: Int = 0,
)

data class BackendSessionResponse(
    @SerializedName("account") val account: AuthAccountDto? = null,
    @SerializedName("accessToken") val accessToken: String = "",
    @SerializedName("refreshToken") val refreshToken: String = "",
    /** ISO-8601 instants from the bridge; parsed to epoch ms by the client. */
    @SerializedName("accessExpiresAt") val accessExpiresAt: String? = null,
    @SerializedName("refreshExpiresAt") val refreshExpiresAt: String? = null,
)

data class ExchangeSessionRequest(
    /** Verified Firebase ID token — the ONLY credential the bridge accepts here. */
    @SerializedName("idToken") val idToken: String,
    @SerializedName("deviceLabel") val deviceLabel: String? = null,
)

data class RefreshSessionRequest(
    @SerializedName("refreshToken") val refreshToken: String,
)
