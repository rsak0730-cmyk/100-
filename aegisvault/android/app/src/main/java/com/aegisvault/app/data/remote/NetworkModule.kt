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
            // Uploads can be large and Render cold starts slow: be patient.
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", "AegisVault-Android/1.0")
                    .header("Accept", "application/json")
                    .build()
                chain.proceed(request)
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
