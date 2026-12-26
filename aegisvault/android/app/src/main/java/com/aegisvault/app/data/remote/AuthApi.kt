package com.aegisvault.app.data.remote

import com.aegisvault.app.data.remote.dto.BackendSessionResponse
import com.aegisvault.app.data.remote.dto.ExchangeSessionRequest
import com.aegisvault.app.data.remote.dto.RefreshSessionRequest
import com.aegisvault.app.data.remote.dto.DeviceListResponse
import com.aegisvault.app.data.remote.dto.MeResponse
import com.aegisvault.app.data.remote.dto.RevokeDeviceResponse
import com.aegisvault.app.data.remote.dto.RevokeOthersResponse
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.GET
import retrofit2.http.DELETE
import retrofit2.http.Path

/**
 * Retrofit contract for the bridge's account-auth routes (`/auth/...`).
 *
 * Deliberately separate from [VaultApi]: these routes authenticate with a
 * Firebase ID token (exchange) or a TELEVAULT session token
 * (logout), never with the legacy vault secret, and they must stay usable
 * while vault routes still run on the legacy secret
 * (`AUTH_REQUIRED=false`, pre-migration).
 */
interface AuthApi {

    /** Exchange a verified Firebase ID token for a bridge session pair. */
    @POST("auth/session")
    suspend fun exchangeSession(@Body body: ExchangeSessionRequest): Response<BackendSessionResponse>

    /** Rotate a single-use refresh token into a fresh session pair. */
    @POST("auth/refresh")
    suspend fun refreshSession(@Body body: RefreshSessionRequest): Response<BackendSessionResponse>

    /** Revoke the session identified by its access token. 204 on success. */
    @POST("auth/logout")
    suspend fun logout(@Header("Authorization") bearer: String): Response<ResponseBody>

    /** Bridge-side account metadata for the profile dashboard. */
    @GET("auth/me")
    suspend fun me(@Header("Authorization") bearer: String): Response<MeResponse>

    /** This account's live sessions (devices). No token material. */
    @GET("auth/devices")
    suspend fun devices(@Header("Authorization") bearer: String): Response<DeviceListResponse>

    /** Revoke one other device session. */
    @DELETE("auth/devices/{id}")
    suspend fun revokeDevice(
        @Header("Authorization") bearer: String,
        @Path("id") id: String,
    ): Response<RevokeDeviceResponse>

    /** Revoke every session except the requesting one. */
    @POST("auth/devices/revoke-others")
    suspend fun revokeOtherDevices(
        @Header("Authorization") bearer: String,
    ): Response<RevokeOthersResponse>
}
