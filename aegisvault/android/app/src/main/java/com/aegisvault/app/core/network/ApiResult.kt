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
        message = parsed?.error?.message ?: httpFailureMessage(code(), "HTTP ${code()} ${message()}".trim()),
        status = code(),
        code = parsed?.error?.code,
        retryAfterSeconds = parsed?.error?.retryAfter,
    )
}

/**
 * Plain-language text for an HTTP failure that carried no bridge error body
 * (a platform error page, a proxy, a timeout page). Bridge errors keep their own
 * message; this only fills the gap so the UI never shows a bare status line.
 */
fun httpFailureMessage(status: Int, fallback: String): String = when (status) {
    401, 403 -> "The secret was rejected. Check it in Settings."
    404 -> "The server has no such route. Check the server address in Settings."
    408, 504 -> "The server took too long to answer. It may be waking up — try again."
    413 -> "That file is larger than the server accepts."
    429 -> "Too many requests. Wait a moment and try again."
    502, 503 -> "The server is starting up. Try again in a moment."
    else -> fallback
}

/** Plain-language text for a socket-level failure. */
fun describeNetworkError(error: Throwable): String = when (error) {
    is java.net.UnknownHostException ->
        "Can't find the server. Check the address in Settings and your internet connection."
    is java.net.SocketTimeoutException ->
        "The server took too long to answer. It may be waking up — try again in a minute."
    is javax.net.ssl.SSLException ->
        "Secure connection failed. Check the address starts with https:// and the phone's date and time are correct."
    is java.net.ConnectException ->
        "Couldn't reach the server. Check the address and your internet connection."
    is java.net.SocketException ->
        "The connection dropped. Check your network and try again."
    is java.io.InterruptedIOException ->
        "The request timed out. Try again."
    is IllegalArgumentException ->
        "The address or secret can't be sent as written. Check both in Settings."
    else -> "Network problem: ${error.message ?: error.javaClass.simpleName}"
}

/** Wraps a suspending network call so IOExceptions become typed failures. */
suspend fun <T> safeApiCall(block: suspend () -> ApiResult<T>): ApiResult<T> =
    try {
        block()
    } catch (io: java.io.IOException) {
        ApiResult.Failure(
            message = describeNetworkError(io),
            cause = io,
        )
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        ApiResult.Failure(t.message ?: "Unexpected error", cause = t)
    }
