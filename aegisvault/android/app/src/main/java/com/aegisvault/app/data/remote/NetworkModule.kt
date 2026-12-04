package com.aegisvault.app.data.remote

import com.aegisvault.app.data.prefs.SecureSettings
import okhttp3.OkHttpClient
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
class NetworkModule(private val settings: SecureSettings) {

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
            .addInterceptor(logging)
            .build()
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
