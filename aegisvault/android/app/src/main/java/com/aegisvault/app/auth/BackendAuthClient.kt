package com.aegisvault.app.auth

import com.aegisvault.app.data.remote.AuthApi
import com.aegisvault.app.data.remote.dto.BackendSessionResponse
import com.aegisvault.app.data.remote.dto.ExchangeSessionRequest
import com.aegisvault.app.data.remote.dto.RefreshSessionRequest
import com.aegisvault.app.data.remote.dto.RevokeOthersResponse
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * Client half of the Firebase → TELEVAULT-backend session exchange
 * (Batch 3).
 *
 * Flow: Firebase proves identity (email/password or Google) → this client
 * presents the Firebase ID token to `POST /auth/session` → the bridge
 * verifies it server-side (RS256 + issuer/audience/expiry) and returns an
 * opaque, revocable session pair. The pair is what [AuthSessionStore]
 * persists and what vault calls present; `AppContainer.vaultBearer`
 * prefers it whenever stored and the OkHttp authenticator renews it
 * single-flight on a 401, so access-token expiry mid-session is invisible.
 *
 * Failures are typed ([BackendAuthException]) so the ViewModel can route
 * `EMAIL_NOT_VERIFIED` back to the verify screen and treat
 * `AUTH_NOT_CONFIGURED` (bridge has no `FIREBASE_PROJECT_ID` yet) as a
 * soft, legacy-secret fallback rather than a sign-in blocker.
 */
data class BackendSession(
    val accessToken: String,
    val accessExpiresAtMs: Long,
    val refreshToken: String,
    val refreshExpiresAtMs: Long,
)

/** One live bridge session as the profile dashboard shows it. */
data class BackendDevice(
    val id: String,
    val deviceLabel: String?,
    val createdAtMs: Long,
    val lastUsedAtMs: Long,
    val current: Boolean,
)

/** Bridge account metadata for the profile header (no secrets, ever). */
data class BackendAccountProfile(
    val status: String?,
    val quotaBytes: Long?,
    val createdAtMs: Long?,
    val lastLoginAtMs: Long?,
)

class BackendAuthException(
    /** HTTP status from the bridge, or null when no response was received. */
    val httpStatus: Int?,
    /** Stable machine code from the bridge error body, when present. */
    val code: String?,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    val isNotConfigured: Boolean get() = httpStatus == 501 || code == "AUTH_NOT_CONFIGURED"
    val isEmailNotVerified: Boolean get() = code == "EMAIL_NOT_VERIFIED"

    /**
     * True when the failure says nothing about the session's validity:
     * no response at all (offline, timeout, bridge asleep), rate limited,
     * or a server/platform error. Transient failures must NEVER be
     * presented to the user as an expired session or trigger sign-out.
     */
    val isTransient: Boolean
        get() = httpStatus == null || httpStatus == 429 || httpStatus >= 500
}

interface BackendSessionClient {
    /** Exchange a Firebase ID token for a fresh backend session pair. */
    suspend fun exchange(idToken: String, deviceLabel: String?): BackendSession

    /** Rotate a still-valid refresh token into a fresh pair. */
    suspend fun refresh(refreshToken: String): BackendSession

    /** Best-effort server-side revocation of the given access token's session. */
    suspend fun logout(accessToken: String)

    /** Account metadata (status/quota/dates) for the profile dashboard. */
    suspend fun me(accessToken: String): BackendAccountProfile =
        throw BackendAuthException(null, "UNSUPPORTED", "Account lookup is not available")

    /** This account's live sessions, current one flagged. */
    suspend fun devices(accessToken: String): List<BackendDevice> =
        throw BackendAuthException(null, "UNSUPPORTED", "Device list is not available")

    /** Revoke one device session by id. */
    suspend fun revokeDevice(accessToken: String, deviceId: String): Unit =
        throw BackendAuthException(null, "UNSUPPORTED", "Device revocation is not available")

    /** Revoke every session except the caller's. Returns the count. */
    suspend fun revokeOtherDevices(accessToken: String): Int =
        throw BackendAuthException(null, "UNSUPPORTED", "Device revocation is not available")
}

/** [BackendSessionClient] over the Retrofit [AuthApi]. */
class RetrofitBackendSessionClient(
    private val api: AuthApi,
    private val defaultDeviceLabel: String? = null,
) : BackendSessionClient {

    override suspend fun exchange(idToken: String, deviceLabel: String?): BackendSession {
        val response = call { api.exchangeSession(ExchangeSessionRequest(idToken, deviceLabel ?: defaultDeviceLabel)) }
        return response.toSession()
    }

    override suspend fun refresh(refreshToken: String): BackendSession {
        val response = call { api.refreshSession(RefreshSessionRequest(refreshToken)) }
        return response.toSession()
    }

    override suspend fun me(accessToken: String): BackendAccountProfile {
        val account = request { api.me("Bearer $accessToken") }.account
        fun ms(iso: String?): Long? = iso?.let { parseIsoMs(it).takeIf { v -> v > 0 } }
        return BackendAccountProfile(
            status = account?.status,
            quotaBytes = account?.quotaBytes,
            createdAtMs = ms(account?.createdAt),
            lastLoginAtMs = ms(account?.lastLoginAt),
        )
    }

    override suspend fun devices(accessToken: String): List<BackendDevice> =
        request { api.devices("Bearer $accessToken") }.devices.map { d ->
            BackendDevice(
                id = d.id,
                deviceLabel = d.deviceLabel,
                createdAtMs = parseIsoMs(d.createdAt),
                lastUsedAtMs = parseIsoMs(d.lastUsedAt),
                current = d.current,
            )
        }

    override suspend fun revokeDevice(accessToken: String, deviceId: String) {
        request { api.revokeDevice("Bearer $accessToken", deviceId) }
    }

    override suspend fun revokeOtherDevices(accessToken: String): Int =
        request { api.revokeOtherDevices("Bearer $accessToken") }.revoked

    private suspend fun <T> request(
        block: suspend () -> retrofit2.Response<T>,
    ): T {
        val response = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw BackendAuthException(
                httpStatus = null,
                code = null,
                message = "Backend unreachable",
                cause = e,
            )
        }
        val body = response.body()
        if (response.isSuccessful && body != null) return body
        val errorBody = runCatching { response.errorBody()?.string() }.getOrNull().orEmpty()
        throw BackendAuthException(
            httpStatus = response.code(),
            code = extractErrorCode(errorBody),
            message = "Backend session request failed (${response.code()})",
        )
    }

    override suspend fun logout(accessToken: String) {
        // Fire-and-forget revocation: the caller has already decided to sign
        // out locally, and a sleeping Render instance must not strand the
        // user on the sign-in screen. The tokens expire regardless.
        runCatching { api.logout("Bearer $accessToken") }
    }

    private suspend fun call(block: suspend () -> retrofit2.Response<BackendSessionResponse>): BackendSessionResponse {
        val response = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw BackendAuthException(
                httpStatus = null,
                code = null,
                message = "Backend unreachable",
                cause = e,
            )
        }
        val body = response.body()
        if (response.isSuccessful && body != null && body.accessToken.isNotBlank()) return body
        val errorBody = runCatching { response.errorBody()?.string() }.getOrNull().orEmpty()
        throw BackendAuthException(
            httpStatus = response.code(),
            code = extractErrorCode(errorBody),
            message = "Backend session request failed (${response.code()})",
        )
    }

    private fun BackendSessionResponse.toSession(): BackendSession = BackendSession(
        accessToken = accessToken,
        accessExpiresAtMs = parseIsoMs(accessExpiresAt),
        refreshToken = refreshToken,
        refreshExpiresAtMs = parseIsoMs(refreshExpiresAt),
    )

    private fun parseIsoMs(value: String?): Long =
        if (value.isNullOrBlank()) 0L
        else runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

    private fun extractErrorCode(errorBody: String): String? =
        Regex("\"code\"\\s*:\\s*\"([^\"]+)\"").find(errorBody)?.groupValues?.getOrNull(1)
}
