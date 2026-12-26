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
    @SerializedName("createdAt") val createdAt: String? = null,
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
