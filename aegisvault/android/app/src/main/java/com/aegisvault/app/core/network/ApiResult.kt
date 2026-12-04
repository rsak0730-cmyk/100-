package com.aegisvault.app.core.network

import com.aegisvault.app.data.remote.dto.ApiErrorBody
import com.google.gson.Gson
import retrofit2.Response

/**
 * Uniform result wrapper so ViewModels can render errors without knowing about
 * Retrofit or HTTP status codes.
 */
sealed interface ApiResult<out T> {
    data class Success<T>(val value: T, val status: Int = 200) : ApiResult<T>

    data class Failure(
        val message: String,
        val status: Int = 0,
        val code: String? = null,
        val retryAfterSeconds: Int? = null,
        val cause: Throwable? = null,
    ) : ApiResult<Nothing>

    val isSuccess: Boolean get() = this is Success
}

/** Converts a Retrofit response, extracting the bridge's error envelope. */
inline fun <T, R> Response<T>.toApiResult(transform: (T) -> R): ApiResult<R> {
    val body = body()
    if (isSuccessful && body != null) {
        return runCatching { ApiResult.Success(transform(body), code()) }
            .getOrElse { ApiResult.Failure(it.message ?: "Malformed response", code(), cause = it) }
    }
    val raw = errorBody()?.string()
    val parsed = runCatching { Gson().fromJson(raw, ApiErrorBody::class.java) }.getOrNull()
    return ApiResult.Failure(
        message = parsed?.error?.message ?: "HTTP ${code()} ${message()}".trim(),
        status = code(),
        code = parsed?.error?.code,
        retryAfterSeconds = parsed?.error?.retryAfter,
    )
}

/** Wraps a suspending network call so IOExceptions become typed failures. */
suspend fun <T> safeApiCall(block: suspend () -> ApiResult<T>): ApiResult<T> =
    try {
        block()
    } catch (io: java.io.IOException) {
        ApiResult.Failure(
            message = "Network unavailable. Check the server URL and connection.",
            cause = io,
        )
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        ApiResult.Failure(t.message ?: "Unexpected error", cause = t)
    }
