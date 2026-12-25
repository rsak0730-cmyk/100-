package com.aegisvault.app.di

import android.content.Context
import com.aegisvault.app.core.player.RemoteImageLoader
import com.aegisvault.app.core.security.VaultKeyStore
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.data.local.AegisDatabase
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.prefs.ThemePreferences
import com.aegisvault.app.playback.ArtworkCache
import com.aegisvault.app.playback.PlaybackController
import com.aegisvault.app.data.remote.NetworkModule
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.data.repository.VaultRepository
import com.aegisvault.app.domain.usecase.DeleteOriginalRequest
import com.aegisvault.app.domain.usecase.DeleteOriginalUseCase
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import com.aegisvault.app.domain.backup.MasterKeyBackupService
import com.aegisvault.app.core.network.describeNetworkError
import com.aegisvault.app.core.network.httpFailureMessage
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.aegisvault.app.core.upload.UploadService
import com.aegisvault.app.core.upload.UploadTracker
import com.aegisvault.app.core.upload.UploadEngine
import com.aegisvault.app.core.upload.EngineProgress
import com.aegisvault.app.core.storage.CacheSweeper
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Hand-rolled dependency container.
 *
 * A DI framework (Hilt) would add a KSP processor and ~2 s of build time for a
 * single-module app; explicit construction keeps the graph obvious and the
 * 45 MB APK small.
 */
class AppContainer(context: Context) {

    /**
     * Application context, exposed for components that must build a
     * Context-bound object (the duress vault, the intruder camera) without a
     * second injection path.
     */
    val appContext: Context = context.applicationContext

    val settings: SecureSettings by lazy { SecureSettings(appContext) }
    val themePreferences: ThemePreferences by lazy { ThemePreferences(appContext) }
    val keyStore: VaultKeyStore by lazy { VaultKeyStore(appContext) }
    val session: VaultSession by lazy { VaultSession() }
    val database: AegisDatabase by lazy { AegisDatabase.build(appContext) }
    val network: NetworkModule by lazy { NetworkModule(settings) }
    /**
     * Work that must outlive any one screen.
     *
     * Uploads were started in a ViewModel scope, so leaving or re-creating the
     * Vault destination cancelled them mid-flight and nothing was recorded.
     */
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.Main.immediate +
            // Safety net only — upload batches handle their own failures per
            // file. Without a handler, an uncaught exception in any app-scope
            // launch reaches the process default handler and kills the app,
            // which is how one unreadable content URI used to crash the whole
            // vault on upload.
            CoroutineExceptionHandler { _, error ->
                Log.e("AppContainer", "unhandled error in app coroutine", error)
            },
    )

    /** Live record of every upload; drives the Uploads tab. */
    val uploadTracker: UploadTracker = UploadTracker()

    init {
        // Uploads must keep going with the screen off or the app closed from
        // recents. Their coroutines live in [appScope], which only survives while
        // the process does, so whenever something starts uploading a foreground
        // service is started to hold the process. It stops itself when idle.
        appScope.launch {
            uploadTracker.entries
                .map { entries -> entries.any { it.isActive } }
                .distinctUntilChanged()
                .collect { active ->
                    if (!active) return@collect
                    runCatching {
                        ContextCompat.startForegroundService(
                            appContext,
                            Intent(appContext, UploadService::class.java),
                        )
                    }.onFailure { error ->
                        // Android 12+ refuses a foreground start from the background.
                        // Uploads begin from a user action, so this is not expected;
                        // log it rather than crash.
                        Log.w("AppContainer", "could not start the upload service", error)
                    }
                }
        }
    }

    /**
     * A VaultApi that always talks to the *current* base URL.
     *
     * `network.api()` was captured once, so the repository and the uploader kept
     * calling the server address that was saved when the app first started —
     * including the `your-service.onrender.com` placeholder — no matter what the
     * user typed later. This proxy resolves the real Retrofit service on every
     * call; [NetworkModule.retrofit] is cheap because it only rebuilds when the
     * URL actually changed.
     */
    val api: VaultApi by lazy {
        java.lang.reflect.Proxy.newProxyInstance(
            VaultApi::class.java.classLoader,
            arrayOf(VaultApi::class.java),
        ) { _, method, args ->
            try {
                if (args == null) method.invoke(network.api()) else method.invoke(network.api(), *args)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException ?: e
            }
        } as VaultApi
    }
    val httpClient: OkHttpClient by lazy { network.client() }

    val repository: VaultRepository by lazy {
        VaultRepository(
            dao = database.vaultDao(),
            api = api,
            settings = settings,
            bearerProvider = { "Bearer ${settings.apiSecret}" },
        )
    }

    val uploadUseCase: UploadFileUseCase by lazy {
        UploadFileUseCase(appContext, api) { "Bearer ${settings.apiSecret}" }
    }

    /**
     * App-scope upload scheduler: bounded adaptive concurrency (small files
     * parallel, large/unknown serialize), pause/resume/cancel/retry, and the
     * wake-a-sleeping-server retry — around the same [uploadUseCase] the
     * screens always called. Progress is mapped to [EngineProgress] here at
     * the seam so the engine stays free of Android types.
     */
    val uploadEngine: UploadEngine<UploadFileUseCase.Request> by lazy {
        UploadEngine(
            scope = appScope,
            tracker = uploadTracker,
            executor = { request, gate, emit ->
                uploadUseCase.execute(request.copy(gate = gate)) { progress ->
                    emit(
                        EngineProgress(
                            displayName = progress.displayName,
                            fraction = progress.fraction,
                            stage = progress.stage,
                            detail = progress.partLabel,
                        ),
                    )
                }
            },
            keyOf = { it.uri.toString() },
            sizeOf = { request ->
                runCatching {
                    appContext.contentResolver.query(
                        request.uri,
                        arrayOf(android.provider.OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                    }
                }.getOrNull()
            },
            wakeServer = { repository.ping() },
            // A stored file refreshes the library immediately (serialized
            // inside the engine so a finishing batch cannot fan out syncs).
            afterStored = { _, _ -> repository.sync() },
            onError = { message, error -> Log.w("UploadEngine", message, error) },
        )
    }

    /**
     * The encrypted master-key backup carrier (see MasterKeyBackupService).
     * Used by first-run setup, reinstall restore, PIN-change re-wrapping and
     * Settings. The bearer lambda reads the CURRENT secret so a secret typed
     * into the restore form applies immediately.
     */
    val masterKeyBackup: MasterKeyBackupService by lazy {
        MasterKeyBackupService(api) { VaultApi.bearer(settings.apiSecret) }
    }

    val deleteOriginalUseCase: DeleteOriginalUseCase by lazy { DeleteOriginalUseCase(appContext) }

    /**
     * Result of the last connection test, held at app scope.
     *
     * The Settings screen's own ViewModel is scoped to its back-stack entry, so a
     * status kept in `UiState` was destroyed on navigation and the pill redrew as
     * "Not checked" — which reads like the server had disconnected. The check
     * itself is a property of the app's connection, not of one screen, so it
     * lives here.
     */
    val connectionStatus: MutableStateFlow<ConnectionStatus> =
        MutableStateFlow(ConnectionStatus.Unknown)

    /**
     * Asks the bridge for `/health?deep=1` with the saved address and secret.
     *
     * One implementation for the Settings "Test" button and the Vault screen's
     * automatic check, so both always agree about what "online" means: the secret
     * was accepted *and* the database and Telegram channel passed. The shared
     * client retries a sleeping instance's platform error pages, so a cold start
     * reads as slow, not as broken.
     */
    suspend fun probeConnection(): ConnectionStatus = withContext(Dispatchers.IO) {
        val secret = settings.apiSecret
        if (secret.isBlank()) {
            return@withContext ConnectionStatus.Broken("No secret saved yet. Add it in Settings.")
        }
        if (secret.any { it.code < 0x20 || it.code > 0x7E }) {
            return@withContext ConnectionStatus.Broken(
                "The secret contains characters that can't be sent. Use plain ASCII only.",
            )
        }
        val started = System.currentTimeMillis()
        val url = settings.normalizedBaseUrl().trimEnd('/') + "/health?deep=1"
        runCatching {
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $secret")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> ConnectionStatus.Online(System.currentTimeMillis() - started)
                    response.code == 401 || response.code == 403 -> ConnectionStatus.Unauthorized
                    else -> {
                        // The bridge puts the failing check in `error.message`; older
                        // builds only filled `checks.*Error`.
                        val body = response.body?.string().orEmpty()
                        val message = runCatching {
                            val json = org.json.JSONObject(body)
                            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                                ?: json.optJSONObject("checks")?.let { checks ->
                                    checks.optString("telegramError").ifBlank { checks.optString("storeError") }
                                }?.takeIf { it.isNotBlank() }
                        }.getOrNull()
                        ConnectionStatus.Broken(
                            message ?: httpFailureMessage(
                                response.code,
                                "The server answered with HTTP ${response.code}",
                            ),
                        )
                    }
                }
            }
        }.getOrElse { error -> ConnectionStatus.Broken(describeNetworkError(error)) }
    }

    /**
     * A pending "remove the originals" decision, waiting for the Activity.
     *
     * Deliberately *not* on the vault ViewModel: `viewModel()` inside a
     * `composable` is scoped to the nav back-stack entry, so an upload that
     * finishes while the user is on Settings would raise the request on one
     * instance while the Activity watched another, and the consent dialog would
     * never appear. App scope also means the request survives the vault
     * destination being recreated.
     */
    val pendingOriginalDeletion: MutableStateFlow<DeleteOriginalRequest?> =
        MutableStateFlow(null)

    val imageLoader: RemoteImageLoader by lazy {
        RemoteImageLoader(appContext, httpClient, { "Bearer ${settings.apiSecret}" }) {
            settings.normalizedBaseUrl()
        }
    }

    /** Chunked, decrypt-as-you-download writer into Downloads/AegisVault. */
    val downloader: VaultDownloader by lazy { VaultDownloader(appContext, httpClient) }

    /**
     * Decrypted cover art cache used by the media notification. Cleared on lock.
     */
    val artworkCache: ArtworkCache by lazy { ArtworkCache(appContext, imageLoader) }

    /**
     * Startup sweeper + cache-bound enforcer for `cacheDir` (cloud-first
     * Phase 2). Pure `java.io` policy, so it is safe to run before unlock:
     * it touches only transient spools/caches, never Room or prefs.
     */
    val cacheSweeper: CacheSweeper by lazy { CacheSweeper(appContext.cacheDir) }

    /**
     * Single process-wide bridge to the music service.
     *
     * The thumb key is resolved through the session on demand so artwork stops
     * resolving the moment the vault locks, without rebuilding the controller.
     */
    val playback: PlaybackController by lazy {
        PlaybackController(
            context = appContext,
            artworkCache = artworkCache,
            thumbKeyProvider = { session.keysOrNull()?.aesKey },
        )
    }

    /**
     * Encrypted LRU cache for played tracks.
     *
     * The limit is a provider, not a value: the Settings slider changes it at
     * runtime and a captured Long would keep enforcing the old ceiling until the
     * process restarted.
     */
    val mediaCache: com.aegisvault.app.core.media.LruMediaCache by lazy {
        com.aegisvault.app.core.media.LruMediaCache(
            context = appContext,
            dao = database.vaultDao(),
            limitBytes = { settings.cacheLimitBytes },
        )
    }

    /**
     * Scratch directory for transient plaintext (the PDF renderer's unlinked
     * file). Passed as a `File` rather than letting callers reach `cacheDir`
     * themselves so there is exactly one place that knows where plaintext may
     * briefly exist, and one place to audit.
     */
    fun cacheDirForScratch(): java.io.File = appContext.cacheDir

    /** Rebuilds Retrofit after the base URL changes; returns the fresh API. */
    fun refreshNetwork(): VaultApi {
        network.invalidate()
        return network.api()
    }
}

/**
 * Health of the bridge, as established by the last `/health?deep=1` probe.
 *
 * [Authenticated] is distinct from [Reachable] on purpose: `/ping` needs no
 * credential, so an earlier version reported "Online" for a server that was awake
 * while the API secret was wrong. Nothing is considered good until the authenticated
 * call succeeds.
 */
sealed interface ConnectionStatus {
    /** No probe has run since the app started, or the app is on a new server. */
    data object Unknown : ConnectionStatus

    /** A probe is in flight. */
    data object Checking : ConnectionStatus

    /** `/health` answered 200: the secret is accepted, store and Telegram are ok. */
    data class Online(val latencyMs: Long) : ConnectionStatus

    /** The secret was rejected (HTTP 401) — the URL is fine, the secret is not. */
    data object Unauthorized : ConnectionStatus

    /** The host answered but reported a failing check (HTTP 503), or was unreachable. */
    data class Broken(val reason: String) : ConnectionStatus
}
