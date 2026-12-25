package com.aegisvault.app.core.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.data.local.AegisDatabase
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.core.network.RateLimiter
import com.aegisvault.app.core.network.TransferConstraints
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.data.remote.VaultApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.CONFLATED
import kotlinx.coroutines.launch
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

        val downloader = container.downloader

        // Conflated: the newest percentage supersedes any pending one, which is
        // what a progress bar wants and what keeps a 64 KB cadence from
        // flooding WorkManager's own bookkeeping.
        val progressChannel = Channel<Float>(CONFLATED)
        val scopeForProgress = this

        // Drain the channel for the duration of the download. Progress only
        // needs to be reported while the transfer runs, so this coroutine is
        // scoped to the download rather than to the whole worker.
        val progressPump = scopeForProgress.launch {
            for (fraction in progressChannel) {
                setProgress(workDataOf(KEY_PROGRESS to fraction))
            }
        }

        try {
            // Split uploads reassemble part by part; an incomplete group
            // throws IllegalStateException and fails the work (below) rather
            // than writing a truncated file that looks complete.
            val partRefs = if (entity.groupId == null && entity.partIndex == null) {
                listOf(
                    VaultDownloader.PartRef(
                        messageId = entity.tgMessageId,
                        ivHex = entity.ivHex,
                        sizeBytes = entity.sizeBytes,
                        plainSizeBytes = entity.plainSizeBytes ?: entity.sizeBytes,
                        format = com.aegisvault.app.domain.model.PayloadFormat
                            .fromWire(entity.payloadFormat),
                        channelId = entity.channelId,
                        itemId = entity.id,
                    ),
                )
            } else {
                container.repository.splitGroupForId(entity.id).map { part ->
                    VaultDownloader.PartRef(
                        messageId = part.tgMessageId,
                        ivHex = part.ivHex,
                        sizeBytes = part.sizeBytes,
                        plainSizeBytes = part.effectivePlainSizeBytes,
                        format = part.payloadFormat,
                        channelId = part.channelId,
                        itemId = part.id,
                    )
                }
            }
            val result = downloader.downloadParts(
                parts = partRefs,
                aesKey = keys.aesKey,
                fileName = entity.displayName.ifBlank { "vault-${entity.id.take(8)}" },
                mimeType = entity.mimeType,
                bearerProvider = { VaultApi.bearer(settings.apiSecret) },
                baseUrlProvider = { settings.normalizedBaseUrl() },
                // Both setProgress and setForeground are suspending, and
                // onProgress is a plain lambda invoked from the downloader's own
                // coroutine. Queue the update onto this worker's scope rather
                // than blocking the IO thread that is busy decrypting.
                //
                // The channel is conflated: only the newest percentage matters,
                // and an unbounded producer would otherwise outpace the UI.
                onProgress = { progress ->
                    progressChannel.trySend(progress.fraction)
                },
                // Same Settings policy as the in-app engine: Wi-Fi/charging
                // holds and the per-transfer speed cap, read live.
                gate = TransferGate(
                    allowed = {
                        TransferConstraints.constraintsMet(
                            applicationContext,
                            settings.wifiOnlyTransfers,
                            settings.chargingOnlyTransfers,
                        )
                    },
                    rateLimiter = RateLimiter(rateProvider = { settings.transferRateLimitBytesPerSecond }),
                ),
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
        } finally {
            // Closing the channel ends the pump loop; cancelling covers the case
            // where the worker itself was stopped mid-download.
            progressChannel.close()
            progressPump.cancel()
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
