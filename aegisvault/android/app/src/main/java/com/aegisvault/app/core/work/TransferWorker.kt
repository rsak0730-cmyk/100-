package com.aegisvault.app.core.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.data.local.AegisDatabase
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.remote.VaultApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Runs a vault download in a foreground worker so it survives the screen.
 *
 * ## Why a worker and not just a coroutine
 *
 * A download started from a ViewModel dies with the Activity. A user queueing
 * eight episodes and locking the phone expects all eight, not the two that
 * happened to finish before the screen went off. WorkManager adds the two things
 * a coroutine cannot: a persistent process priority and system-managed retry.
 *
 * ## Foreground, not expedited
 *
 * `setForeground` with `FOREGROUND_SERVICE_TYPE_DATA_SYNC` keeps the process
 * alive on Android 14+, where a background service started without a declared
 * type is killed outright. The typed permission is in the manifest; without it
 * `startForeground` throws at runtime on API 34.
 *
 * ## What this worker refuses to do
 *
 * The AES key lives only in memory while the vault is unlocked. A worker that
 * runs after the app was killed therefore has no key, and must fail rather than
 * write undecryptable bytes to Downloads. The check below is explicit for that
 * reason: an encrypted blob in the user's Downloads folder is worse than a failed
 * transfer.
 */
class TransferWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val itemId = inputData.getString(KEY_ITEM_ID)
        if (itemId.isNullOrBlank()) return@withContext Result.failure()

        val settings = SecureSettings(applicationContext)
        if (!settings.state.value.isConfigured) return@withContext Result.failure()

        // The key cannot be recovered in a fresh process, and a retry would only
        // fail again, so this failure is permanent. The session lives in the
        // application container: a worker that starts a new process gets a new
        // container whose session is locked, which is exactly what we refuse.
        val container = (applicationContext as AegisVaultApplication).container
        val keys = container.session.keysOrNull() ?: return@withContext Result.failure(
            workDataOf(KEY_ERROR to "The vault was locked before the download finished."),
        )

        val dao = AegisDatabase.build(applicationContext).vaultDao()
        val entity = dao.getById(itemId) ?: return@withContext Result.failure(
            workDataOf(KEY_ERROR to "That item is no longer in the vault."),
        )

        setForeground(createForegroundInfo(progress = 0f))

        val downloader = VaultDownloader(applicationContext)

        try {
            val result = downloader.download(
                messageId = entity.tgMessageId,
                ivHex = entity.ivHex,
                aesKey = keys.aesKey,
                totalBytes = entity.sizeBytes,
                fileName = entity.displayName.ifBlank { "vault-${entity.id.take(8)}" },
                mimeType = entity.mimeType,
                bearerProvider = { VaultApi.bearer(settings.apiSecret) },
                baseUrlProvider = { settings.normalizedBaseUrl() },
                // `onProgress` is a plain lambda, not a coroutine body, so
                // setForeground (suspend) cannot be called here. setProgress is
                // the supported update; the foreground notification shows a
                // spinner rather than a frozen percentage.
                onProgress = { progress ->
                    setProgress(workDataOf(KEY_PROGRESS to progress.fraction))
                },
            )
            Result.success(workDataOf(KEY_URI to result.uri.toString()))
        } catch (error: IOException) {
            // A dropped socket is temporary by definition; let backoff handle it.
            if (runAttemptCount >= MAX_ATTEMPTS) {
                Result.failure(workDataOf(KEY_ERROR to (error.message ?: "download failed")))
            } else {
                Result.retry()
            }
        } catch (error: Exception) {
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "download failed")))
        }
    }

    /**
     * Builds the ongoing notification.
     *
     * The typed overload only exists on API 29+, so the plain one is used below
     * that; on API 29+ the type is what satisfies Android 14's requirement.
     */
    private fun createForegroundInfo(progress: Float): ForegroundInfo {
        val notification = TransferNotifications.progress(
            context = applicationContext,
            progress = progress,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                TransferNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(TransferNotifications.NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_ITEM_ID = "item_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_URI = "uri"
        const val KEY_ERROR = "error"

        /** Attempts before a network failure becomes permanent. */
        const val MAX_ATTEMPTS = 5

        /** Backoff base; WorkManager doubles it on each attempt. */
        const val BACKOFF_SECONDS = 30L
    }
}
