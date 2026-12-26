package com.aegisvault.app.auth

import com.aegisvault.app.data.remote.AuthApi
import com.aegisvault.app.data.remote.dto.BackendSessionResponse
import com.aegisvault.app.data.remote.dto.ExchangeSessionRequest
import com.aegisvault.app.data.remote.dto.RefreshSessionRequest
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
 * persists and what vault calls present once the migration flips the
 * bridge to `AUTH_REQUIRED=true`; while the bridge still runs on the
 * legacy secret, vault calls keep using it (see `AppContainer.vaultBearer`).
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
}

interface BackendSessionClient {
    /** Exchange a Firebase ID token for a fresh backend session pair. */
    suspend fun exchange(idToken: String, deviceLabel: String?): BackendSession

    /** Rotate a still-valid refresh token into a fresh pair. */
    suspend fun refresh(refreshToken: String): BackendSession

    /** Best-effort server-side revocation of the given access token's session. */
    suspend fun logout(accessToken: String)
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
