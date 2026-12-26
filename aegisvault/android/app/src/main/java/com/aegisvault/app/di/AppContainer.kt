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
import com.aegisvault.app.domain.usecase.ResumeSession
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
import com.aegisvault.app.core.download.DownloadAttempt
import com.aegisvault.app.core.download.DownloadEngine
import com.aegisvault.app.core.download.DownloadEntry
import com.aegisvault.app.core.download.DownloadJob
import com.aegisvault.app.core.download.DownloadStage
import com.aegisvault.app.core.download.DownloadStep
import com.aegisvault.app.core.download.DownloadTracker
import com.aegisvault.app.core.download.EngineDownloadProgress
import com.aegisvault.app.core.network.RateLimiter
import com.aegisvault.app.core.network.TransferConstraints
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.core.upload.UploadEntry
import com.aegisvault.app.core.upload.UploadStage
import com.aegisvault.app.core.upload.UploadStep
import com.aegisvault.app.data.local.TransferDirection
import com.aegisvault.app.data.local.TransferHistoryEntity
import com.aegisvault.app.data.local.TransferIntentEntity
import com.aegisvault.app.core.storage.CacheSweeper
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.NonCancellable
import java.util.concurrent.TimeUnit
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

    /**
     * Account identity (who is signed in) — strictly separate from [session]
     * above (what the vault key is unlocked to do). Firebase when the owner
     * has configured it, the local mock provider otherwise.
     */
    val authProvider: com.aegisvault.app.auth.AuthProvider by lazy {
        val firebase = com.aegisvault.app.auth.FirebaseAuthProvider(appContext)
        if (firebase.isConfigured) {
            firebase
        } else {
            com.aegisvault.app.auth.MockAuthProvider(
                com.aegisvault.app.auth.SecureKeyValueStore(settings),
            )
        }
    }

    val authSessions: com.aegisvault.app.auth.AuthSessionStore by lazy {
        com.aegisvault.app.auth.AuthSessionStore(
            com.aegisvault.app.auth.SecureKeyValueStore(settings),
        )
    }

    /**
     * Firebase → bridge session exchange client (Batch 3). Talks to the
     * same user-configured base URL as every other bridge call, so changing
     * the server in Settings retargets account auth too.
     */
    val authBackend: com.aegisvault.app.auth.BackendSessionClient by lazy {
        com.aegisvault.app.auth.RetrofitBackendSessionClient(
            // AuthApi rides the same Retrofit instance/client as VaultApi.
            api = network.retrofit().create(com.aegisvault.app.data.remote.AuthApi::class.java),
            defaultDeviceLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
        )
    }

    val authViewModel: com.aegisvault.app.auth.AuthViewModel by lazy {
        com.aegisvault.app.auth.AuthViewModel(
            provider = authProvider,
            sessions = authSessions,
            backend = authBackend,
            deviceLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
        )
    }

    /**
     * Authorization header for vault routes, read fresh on every call.
     *
     * Prefers the stored TELEVAULT backend session token whenever one
     * exists — even just past expiry, because the OkHttp authenticator
     * renews single-flight and retries once on a 401. Falls back to the
     * legacy shared secret only when no backend session is stored
     * (mock/demo sign-ins, pre-migration installs). Never returns a mock
     * token: the bridge would (rightly) reject it.
     *
     * Deploy order matters: the bridge must be redeployed with
     * transitional dual-accept BEFORE an APK preferring session tokens is
     * installed, or vault calls 401 until the deploy lands (no data is
     * affected by a 401 — files and keys are untouched).
     */
    fun vaultBearer(): String {
        if (authProvider.kind == com.aegisvault.app.auth.ProviderKind.FIREBASE) {
            // Present the stored backend session token even when it has
            // just expired: the OkHttp authenticator then renews
            // single-flight and retries the call once on a 401. The old
            // behaviour (valid-token-or-legacy-secret) silently swapped an
            // expired session for the legacy secret — invisible while
            // AUTH_REQUIRED=false, a hard 401 on every vault call after
            // the migration flip, with no renewal path anywhere.
            authSessions.storedBackendAccessToken()?.let { return "Bearer $it" }
            authSessions.validAccessToken()?.let { return "Bearer $it" }
        }
        return "Bearer ${settings.apiSecret}"
    }

    /**
     * True when the liquid sign-in gate stands in front of vault unlock:
     * mandatory after owner migration, or while the demo preview is on.
     * Default false — existing PIN unlock flow is untouched until then.
     */
    val authGateActive: Boolean
        get() = settings.state.value.authGateMandatory || settings.state.value.liquidAuthPreview
    val database: AegisDatabase by lazy { AegisDatabase.build(appContext) }
    val network: NetworkModule by lazy {
        NetworkModule(
            settings,
            tokenRefresher = { authViewModel.refreshAccessToken() },
            currentAccessToken = { authSessions.storedBackendAccessToken() },
        )
    }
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

    /**
     * Live record of every upload; drives the Uploads tab. Terminal entries
     * are persisted (history) by the sink — see tracker docs.
     */
    val uploadTracker: UploadTracker = UploadTracker(
        historySink = { entry ->
            persistTransferHistory(
                TransferHistoryEntity(
                    direction = TransferDirection.UPLOAD,
                    stage = entry.stage.name,
                    displayName = entry.name,
                    vaultItemId = entry.vaultItemId,
                    sizeBytes = entry.totalBytes,
                    bytesWritten = entry.bytesWritten,
                    startedAt = entry.startedAtMillis,
                    finishedAt = entry.finishedAtMillis ?: entry.startedAtMillis,
                    error = entry.error,
                ),
            )
        },
    )

    /** Live record of every download; drives the vault/download banners. */
    val downloadTracker: DownloadTracker = DownloadTracker(
        historySink = { entry ->
            persistTransferHistory(
                TransferHistoryEntity(
                    direction = TransferDirection.DOWNLOAD,
                    stage = entry.stage.name,
                    displayName = entry.name,
                    vaultItemId = entry.itemId,
                    sizeBytes = entry.totalBytes,
                    bytesWritten = entry.bytesWritten,
                    startedAt = entry.startedAtMillis,
                    finishedAt = entry.finishedAtMillis ?: entry.startedAtMillis,
                    error = entry.error,
                ),
            )
        },
    )

    init {
        // Uploads must keep going with the screen off or the app closed from
        // recents. Their coroutines live in [appScope], which only survives while
        // the process does, so whenever something starts uploading a foreground
        // service is started to hold the process. It stops itself when idle.
        appScope.launch {
            combine(uploadTracker.entries, downloadTracker.entries) { uploads, downloads ->
                uploads.any { it.isActive } || downloads.any { it.isActive }
            }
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

        // Restart-safe transfers: on every transition into UNLOCKED, rehydrate
        // persisted history (fresh process only — the trackers no-op when
        // they already hold this process's entries) and re-queue persisted
        // intents. Keys exist again at exactly this moment, which is the
        // only moment a restart can legitimately resume from byte zero.
        appScope.launch {
            var wasUnlocked = false
            session.state.collect { state ->
                val unlocked = state == VaultSession.State.UNLOCKED
                if (unlocked && !wasUnlocked) restoreTransfersAfterUnlock()
                // Keep the home widget's lock state honest (cheap no-op when
                // no widget is placed).
                com.aegisvault.app.core.widget.VaultWidgetProvider.requestUpdate(appContext)
                wasUnlocked = unlocked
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
            bearerProvider = { vaultBearer() },
        )
    }

    val uploadUseCase: UploadFileUseCase by lazy {
        UploadFileUseCase(appContext, api) { vaultBearer() }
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
                            bytesWritten = progress.bytesSent,
                            totalBytes = progress.totalBytes,
                        ),
                    )
                }
            },
            keyOf = { it.uri.toString() },
            maxConcurrentProvider = { settings.transferConcurrency },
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
            gateFactory = { transferGate() },
            onTerminal = { payload, _, _ ->
                deleteTransferIntent(TransferDirection.uploadKey(payload.uri.toString()))
            },
            onError = { message, error -> Log.w("UploadEngine", message, error) },
        )
    }

    /**
     * Gate factory shared by both engines: the Settings Wi-Fi/charging holds
     * and the per-transfer speed cap, both read live so a preference flip
     * applies to transfers already running.
     */
    private fun transferGate(): TransferGate = TransferGate(
        allowed = {
            TransferConstraints.constraintsMet(
                appContext,
                settings.wifiOnlyTransfers,
                settings.chargingOnlyTransfers,
            )
        },
        rateLimiter = RateLimiter(rateProvider = { settings.transferRateLimitBytesPerSecond }),
    )

    /**
     * App-scope download scheduler — the mirror of [uploadEngine]: bounded
     * concurrency (3 permits, 10 hard cap), pause/resume/cancel/retry through
     * the shared gate, in-flight de-duplication by item id, and the
     * wake-a-sleeping-server retry. Split items reassemble via
     * [VaultRepository.splitGroupOf] exactly as the old ViewModel loop did;
     * an incomplete group fails the entry instead of truncating the file.
     */
    val downloadEngine: DownloadEngine<DownloadJob, VaultDownloader.Result> by lazy {
        DownloadEngine(
            scope = appScope,
            tracker = downloadTracker,
            executor = { job, gate, emit ->
                try {
                    val parts = repository.splitGroupOf(job.item)
                    val result = downloader.downloadParts(
                        parts = parts.map { part ->
                            VaultDownloader.PartRef(
                                messageId = part.tgMessageId,
                                ivHex = part.ivHex,
                                sizeBytes = part.sizeBytes,
                                plainSizeBytes = part.effectivePlainSizeBytes,
                                format = part.payloadFormat,
                                channelId = part.channelId,
                                itemId = part.id,
                            )
                        },
                        aesKey = job.aesKey,
                        fileName = job.item.displayName,
                        mimeType = job.mimeType,
                        bearerProvider = { vaultBearer() },
                        baseUrlProvider = { settings.normalizedBaseUrl() },
                        onProgress = { progress ->
                            emit(
                                EngineDownloadProgress(
                                    displayName = progress.fileName,
                                    bytesWritten = progress.bytesWritten,
                                    totalBytes = progress.totalBytes,
                                    fraction = progress.fraction,
                                    bytesPerSecond = progress.bytesPerSecond,
                                    etaSeconds = progress.etaSeconds,
                                ),
                            )
                        },
                        gate = gate,
                    )
                    DownloadAttempt.Success(result)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    DownloadAttempt.Failure(t.message ?: "Download failed", cause = t)
                }
            },
            keyOf = { it.item.id },
            maxConcurrentProvider = { settings.transferConcurrency },
            wakeServer = { repository.ping() },
            gateFactory = { transferGate() },
            resultUriOf = { it.uri.toString() },
            onTerminal = { job, _, _ ->
                deleteTransferIntent(TransferDirection.downloadKey(job.item.id))
            },
            onError = { message, error -> Log.w("DownloadEngine", message, error) },
        )
    }

    // ------------------------------------------------------------------
    // Transfer history + restart-safe intents
    // ------------------------------------------------------------------

    private fun persistTransferHistory(row: TransferHistoryEntity) {
        appScope.launch {
            runCatching {
                val dao = database.vaultDao()
                dao.insertTransferHistory(row)
                dao.pruneTransferHistory(HISTORY_KEEP)
            }.onFailure { Log.w("AppContainer", "could not persist transfer history", it) }
        }
    }

    /** Records restart-safe intent for one upload source. Deleted on any terminal outcome. */
    fun persistUploadIntent(uri: android.net.Uri, folderId: String?, displayName: String) {
        appScope.launch {
            runCatching {
                database.vaultDao().upsertTransferIntent(
                    TransferIntentEntity(
                        intentKey = TransferDirection.uploadKey(uri.toString()),
                        direction = TransferDirection.UPLOAD,
                        uriString = uri.toString(),
                        folderId = folderId,
                        displayName = displayName,
                        enqueuedAt = System.currentTimeMillis(),
                    ),
                )
            }.onFailure { Log.w("AppContainer", "could not persist upload intent", it) }
        }
    }

    /** Records restart-safe intent for one download. Deleted on any terminal outcome. */
    fun persistDownloadIntent(itemId: String, displayName: String) {
        appScope.launch {
            runCatching {
                database.vaultDao().upsertTransferIntent(
                    TransferIntentEntity(
                        intentKey = TransferDirection.downloadKey(itemId),
                        direction = TransferDirection.DOWNLOAD,
                        vaultItemId = itemId,
                        displayName = displayName,
                        enqueuedAt = System.currentTimeMillis(),
                    ),
                )
            }.onFailure { Log.w("AppContainer", "could not persist download intent", it) }
        }
    }

    private fun deleteTransferIntent(intentKey: String) {
        appScope.launch {
            runCatching { database.vaultDao().deleteTransferIntent(intentKey) }
                .onFailure { Log.w("AppContainer", "could not retire transfer intent", it) }
        }
    }

    /**
     * Builds an upload request with fresh key copies (lock() zeroes the
     * session arrays in place; copies let a restored upload finish even if
     * the user locks again mid-flight — same rule as the picker path).
     */
    private fun buildUploadRequest(
        uri: android.net.Uri,
        folderId: String?,
        metasKey: ByteArray,
        aesKey: ByteArray,
        resumeSessions: Map<String, ResumeSession> = emptyMap(),
    ): UploadFileUseCase.Request = UploadFileUseCase.Request(
        uri = uri,
        metasKey = metasKey.copyOf(),
        aesKey = aesKey.copyOf(),
        folderId = folderId,
        stripExif = settings.stripExif,
        isDuplicate = repository::isDuplicate,
        resumeSessions = resumeSessions,
        onResumeSession = { partKey, session ->
            updateUploadIntentResume(uri.toString(), partKey, session)
        },
    )

    /**
     * Merges a freshly started resumable session into the upload intent's
     * resume_data ("partKey|sessionId|ivHex" lines). On the next unlock the
     * transfer resumes from the server's spooled byte count instead of
     * byte zero. Session ids and IVs are not secret; no key material here.
     */
    fun updateUploadIntentResume(uriString: String, partKey: String, session: ResumeSession) {
        appScope.launch {
            runCatching {
                val dao = database.vaultDao()
                val key = TransferDirection.uploadKey(uriString)
                val current = dao.transferIntents(TransferDirection.UPLOAD)
                    .firstOrNull { it.intentKey == key }?.resumeData
                val lines = mutableMapOf<String, String>()
                current?.split(";")?.filter { it.isNotBlank() }?.forEach { line ->
                    lines[line.substringBefore("|")] = line
                }
                lines[partKey] = "$partKey|${session.sessionId}|${session.ivHex}"
                dao.setTransferIntentResumeData(key, lines.values.joinToString(";"))
            }.onFailure { Log.w("AppContainer", "could not persist resume session", it) }
        }
    }

    /**
     * Runs on each transition into UNLOCKED: rehydrate history into empty
     * trackers (process restart), then re-queue every persisted intent.
     * Uploads whose source grant died fail visibly in the timeline (the
     * executor's SecurityException path) instead of vanishing; downloads
     * whose item left the vault retire their intent quietly.
     */
    private suspend fun restoreTransfersAfterUnlock() {
        val keys = session.keysOrNull() ?: return
        val dao = database.vaultDao()
        runCatching {
            if (uploadTracker.entries.value.isEmpty()) {
                val restored = dao.transferHistory(HISTORY_KEEP)
                    .filter { it.direction == TransferDirection.UPLOAD }
                    .map { it.toUploadEntry() }
                uploadTracker.restoreHistory(restored)
            }
            if (downloadTracker.entries.value.isEmpty()) {
                val restored = dao.transferHistory(HISTORY_KEEP)
                    .filter { it.direction == TransferDirection.DOWNLOAD }
                    .map { it.toDownloadEntry() }
                downloadTracker.restoreHistory(restored)
            }
            for (intent in dao.transferIntents(TransferDirection.UPLOAD)) {
                val uriString = intent.uriString ?: continue
                if (uploadEngine.isInFlight(uriString)) continue
                val uri = android.net.Uri.parse(uriString)
                val entryId = uploadTracker.begin(intent.displayName.ifBlank { "Upload" })
                val sessions = java.util.concurrent.ConcurrentHashMap<String, ResumeSession>()
                intent.resumeData?.split(";")?.forEach { line ->
                    val parts = line.split("|")
                    if (parts.size == 3) sessions[parts[0]] = ResumeSession(parts[1], parts[2])
                }
                val request = buildUploadRequest(uri, intent.folderId, keys.metaKey, keys.aesKey, sessions)
                uploadEngine.enqueueBatch(listOf(UploadEngine.Item(entryId, request)))
            }
            for (intent in dao.transferIntents(TransferDirection.DOWNLOAD)) {
                val itemId = intent.vaultItemId ?: continue
                if (downloadEngine.isInFlight(itemId)) continue
                val item = repository.itemById(itemId)
                if (item == null) {
                    dao.deleteTransferIntent(intent.intentKey)
                    continue
                }
                val entryId = downloadTracker.begin(itemId, item.displayName)
                val job = DownloadJob(
                    item = item,
                    aesKey = keys.aesKey.copyOf(),
                    mimeType = downloader.mimeFor(item.displayName, item.mimeType),
                )
                downloadEngine.enqueueBatch(listOf(DownloadEngine.Item(entryId, job)))
            }
        }.onFailure { Log.w("AppContainer", "transfer restore after unlock failed", it) }
    }

    private fun TransferHistoryEntity.toUploadEntry(): UploadEntry {
        val stage = runCatching { UploadStage.valueOf(stage) }.getOrDefault(UploadStage.FAILED)
        val fraction = when {
            stage == UploadStage.DONE || stage == UploadStage.DUPLICATE -> 1f
            sizeBytes > 0 -> (bytesWritten.toFloat() / sizeBytes).coerceIn(0f, 1f)
            else -> 0f
        }
        return UploadEntry(
            id = id,
            name = displayName.ifBlank { "Upload" },
            stage = stage,
            fraction = fraction,
            bytesWritten = bytesWritten,
            totalBytes = sizeBytes,
            vaultItemId = vaultItemId,
            startedAtMillis = startedAt,
            finishedAtMillis = finishedAt,
            error = error,
            steps = listOf(UploadStep(stage.label, finishedAt)),
        )
    }

    private fun TransferHistoryEntity.toDownloadEntry(): DownloadEntry {
        val stage = runCatching { DownloadStage.valueOf(stage) }.getOrDefault(DownloadStage.FAILED)
        val fraction = when {
            stage == DownloadStage.DONE || stage == DownloadStage.DUPLICATE -> 1f
            sizeBytes > 0 -> (bytesWritten.toFloat() / sizeBytes).coerceIn(0f, 1f)
            else -> 0f
        }
        return DownloadEntry(
            id = id,
            itemId = vaultItemId.orEmpty(),
            name = displayName.ifBlank { "Download" },
            stage = stage,
            fraction = fraction,
            bytesWritten = bytesWritten,
            totalBytes = sizeBytes,
            startedAtMillis = startedAt,
            finishedAtMillis = finishedAt,
            error = error,
            steps = listOf(DownloadStep(stage.label, finishedAt)),
        )
    }

    /**
     * The encrypted master-key backup carrier (see MasterKeyBackupService).
     * Used by first-run setup, reinstall restore, PIN-change re-wrapping and
     * Settings. The bearer lambda reads [vaultBearer] fresh on every call:
     * a backend session token when signed in, otherwise the CURRENT secret,
     * so a secret typed into the restore form (signed-out reinstall) applies
     * immediately.
     */
    val masterKeyBackup: MasterKeyBackupService by lazy {
        MasterKeyBackupService(api) { vaultBearer() }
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
    suspend fun probeConnection(): ConnectionStatus = withContext(NonCancellable + Dispatchers.IO) {
        // NonCancellable: callers assign the result into connectionStatus
        // after awaiting. If a caller is cancelled mid-probe (tab switch,
        // navigation, leaving Settings), a cancellable withContext would
        // throw CancellationException and the assignment would never run —
        // leaving the status stuck at Checking, which in turn suppresses
        // every later auto-probe (the Vault screen skips while Checking).
        // The per-call timeout below bounds the wait itself.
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
            val call = httpClient.newCall(request)
            // Whole-call deadline (covers the interceptor's retries too), so
            // a sleeping free-tier bridge can't hold the probe for minutes:
            // connect (60s client default) + 3 attempts x 40s read timeout.
            call.timeout().timeout(45, TimeUnit.SECONDS)
            call.execute().use { response ->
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
        }.getOrElse { error ->
            ConnectionStatus.Broken(
                if (error is java.net.SocketTimeoutException) {
                    "The server didn't answer in time — it may be waking up " +
                        "(free servers sleep). Wait a moment and tap Retry."
                } else {
                    describeNetworkError(error)
                },
            )
        }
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
        RemoteImageLoader(appContext, httpClient, { vaultBearer() }) {
            settings.normalizedBaseUrl()
        }
    }

    /** Chunked, decrypt-as-you-download writer into Downloads/AegisVault. */
    val downloader: VaultDownloader by lazy {
        VaultDownloader(appContext, httpClient) {
            settings.downloadTreeUri.takeIf { it.isNotBlank() }
        }
    }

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
            positionProvider = { id -> settings.playbackPosition(id)?.positionMs ?: 0L },
            positionSaver = { id, pos, dur -> settings.savePlaybackPosition(id, pos, dur) },
            splitGroupOf = { item -> repository.splitGroupOf(item) },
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

    private companion object {
        /** Transfer-history rows kept (tracker cap mirrors this). */
        const val HISTORY_KEEP = 100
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
