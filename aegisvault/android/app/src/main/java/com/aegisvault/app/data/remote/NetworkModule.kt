package com.aegisvault.app.data.remote

import com.aegisvault.app.data.prefs.SecureSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import kotlin.jvm.Volatile

/**
 * Builds OkHttp/Retrofit lazily because the base URL is user-configurable at
 * runtime (Settings screen). The client is rebuilt when the URL changes.
 *
 * Auth is applied per-call with an `Authorization` header rather than a global
 * interceptor: `/ping` must stay unauthenticated and the secret can be updated
 * without rebuilding the client.
 */
class NetworkModule(
    private val settings: SecureSettings,
    /**
     * Single-flight session renewal supplied by the auth layer: returns a
     * fresh backend access token, or null when renewal is impossible or
     * unnecessary. Null (the default) disables 401-retry entirely.
     */
    private val tokenRefresher: (suspend () -> String?)? = null,
    /** Latest stored backend access token (any expiry), for retry compare. */
    private val currentAccessToken: () -> String? = { null },
) {

    @Volatile
    private var cached: Retrofit? = null

    @Volatile
    private var cachedBaseUrl: String? = null

    @Volatile
    private var httpClient: OkHttpClient? = null

    fun retrofit(): Retrofit {
        val baseUrl = settings.normalizedBaseUrl()
        val existing = cached
        if (existing != null && cachedBaseUrl == baseUrl) return existing

        synchronized(this) {
            val current = cached
            if (current != null && cachedBaseUrl == baseUrl) return current
            // Reuse the shared client so streams/images share its connection pool.
            val client = client()
            val retrofit = Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .also {
                    cached = it
                    cachedBaseUrl = baseUrl
                }
            return retrofit
        }
    }

    fun api(): VaultApi = retrofit().create(VaultApi::class.java)

    /** Shared OkHttp client for callers that bypass Retrofit (streams, images). */
    fun client(): OkHttpClient =
        httpClient ?: okHttpClient().also { httpClient = it }

    private fun okHttpClient(): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            // Never log headers: the Authorization header holds the vault secret.
            level = if (settings.verboseLogging) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
            redactHeader("Authorization")
        }

        return OkHttpClient.Builder()
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    // The upload engine runs up to its concurrency cap
                    // (UploadEngine.MAX_CONCURRENT_CAP = 10) transfers in
                    // parallel; OkHttp's per-host default of 5 would silently
                    // re-serialise them. Streams/downloads share this client
                    // and are unaffected below the cap.
                    maxRequestsPerHost = 10
                },
            )
            // Unlimited transfer timeouts. A 1.9 GB upload over a slow mobile
            // link is legitimately hours long, and any read/write/call deadline
            // would abort it mid-transfer with no way to resume. The connect
            // timeout stays finite so an unreachable host still fails fast.
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(0, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            // Range requests and resumptions rely on retrying a dropped socket.
            .retryOnConnectionFailure(true)
            .authenticator(sessionAuthenticator())
            // Keep the pool warm between a stream and the image loads that
            // follow it; Render's cold start makes a fresh handshake expensive.
            .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
            .addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                    .header("User-Agent", "AegisVault-Android/1.0")
                // Only JSON calls advertise JSON. Sending
                // `Accept: application/json` on /stream makes the response
                // non-conformant for ExoPlayer's range requests, and the
                // multipart upload must keep its own boundary-bearing header.
                val treatsAsJson = !original.url.encodedPath.contains("/stream") &&
                    !original.url.encodedPath.contains("/upload") &&
                    !original.url.encodedPath.contains("/backup-index") &&
                    original.header("Accept") == null
                if (treatsAsJson) builder.header("Accept", "application/json")
                chain.proceed(builder.build())
            }
            // The toggle in Settings must take effect without a restart, and the
            // client is shared and long-lived, so the level is applied per call.
            .addInterceptor { chain ->
                logging.level = if (settings.verboseLogging) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
                chain.proceed(chain.request())
            }
            // Cold-start tolerance and finite timeouts for everything that is not a
            // bulk transfer. Registered after the header interceptor so retries
            // keep their headers.
            .addInterceptor { chain -> guardedCall(chain) }
            .addInterceptor(logging)
            .build()
    }

    /**
     * Gives ordinary API calls a deadline and retries platform hiccups.
     *
     * Transfers (upload, stream, index backup, trash purge) keep the unlimited
     * timeouts configured above. Everything else — list, health, ping, patch —
     * gets [SHORT_READ_TIMEOUT_S], so a dead connection cannot freeze a screen.
     *
     * Idempotent GETs are retried when Render's proxy answers 502/503/504 with a
     * non-JSON body (the instance is still waking) or the socket times out. A
     * 503 that carries the bridge's own JSON error is a real answer — it names
     * the failing check — and is returned immediately, not retried.
     */
    private fun guardedCall(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val transfer = isTransferPath(request.url.encodedPath)
        val retryable = request.method == "GET" && !transfer
        val timed = if (transfer) chain else chain.withReadTimeout(SHORT_READ_TIMEOUT_S, TimeUnit.SECONDS)

        for (attempt in 1..MAX_ATTEMPTS) {
            val last = attempt == MAX_ATTEMPTS
            try {
                val response = timed.proceed(request)
                val platformError = response.code in PLATFORM_ERROR_CODES &&
                    response.header("Content-Type")?.contains("json", ignoreCase = true) != true
                if (retryable && platformError && !last && !chain.call().isCanceled()) {
                    response.close()
                    pause(attempt)
                    continue
                }
                return response
            } catch (io: IOException) {
                if (!retryable || last || chain.call().isCanceled()) throw io
                pause(attempt)
            }
        }
        throw IOException("Request failed after $MAX_ATTEMPTS attempts")
    }

    private fun pause(attempt: Int) {
        try {
            Thread.sleep(RETRY_BASE_DELAY_MS * attempt)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while retrying", e)
        }
    }

    private fun isTransferPath(path: String): Boolean =
        path.contains("/stream") ||
            path.contains("/upload") ||
            path.contains("/backup-index") ||
            path.contains("/trash/purge")

    /**
     * 401 → renew → retry once. Vault calls attach their Authorization
     * header per call site (see [AppContainer.vaultBearer]) with whatever
     * token was stored when the call began; when that token has since
     * expired or been rotated, the bridge answers 401 and this
     * authenticator either retries with the token another thread already
     * refreshed, or runs the single-flight renewal and retries with its
     * result. The /auth/ endpoints are excluded (a rejected refresh must
     * surface to its own caller, and the refresher itself calls them), as
     * is /ping. Termination is guaranteed by token-value comparison: once
     * the stored token equals the rejected one and renewal yields that
     * same token, we give up instead of looping.
     */
    private fun sessionAuthenticator(): Authenticator {
        val refresher = tokenRefresher
        return Authenticator { _, response ->
            val path = response.request.url.encodedPath
            when {
                refresher == null -> null
                path.startsWith("/auth/") || path == "/ping" -> null
                else -> {
                    val prior = response.request.header("Authorization")
                        ?.removePrefix("Bearer")?.trim()?.takeIf { it.isNotEmpty() }
                    val current = currentAccessToken()
                    if (!current.isNullOrBlank() && prior != current) {
                        // The request carried an older token (or the legacy
                        // secret); another thread already renewed. Retry
                        // with the stored token without refreshing again.
                        response.request.newBuilder()
                            .header("Authorization", "Bearer $current")
                            .build()
                    } else {
                        val refreshed = try {
                            runBlocking {
                                withTimeoutOrNull(AUTH_REFRESH_TIMEOUT_MS) { refresher() }
                            }
                        } catch (e: Exception) {
                            null
                        }
                        if (!refreshed.isNullOrBlank() && refreshed != prior) {
                            response.request.newBuilder()
                                .header("Authorization", "Bearer $refreshed")
                                .build()
                        } else {
                            null
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val AUTH_REFRESH_TIMEOUT_MS = 30_000L
        const val SHORT_READ_TIMEOUT_S = 40
        const val MAX_ATTEMPTS = 3
        const val RETRY_BASE_DELAY_MS = 2_000L
        val PLATFORM_ERROR_CODES = setOf(502, 503, 504)
    }

    /**
     * Forces a rebuild after the base URL changes in Settings. The OkHttp
     * client itself is URL-agnostic and is reused (keeps its connection pool).
     */
    fun invalidate() {
        synchronized(this) {
            cached = null
            cachedBaseUrl = null
        }
    }
}
