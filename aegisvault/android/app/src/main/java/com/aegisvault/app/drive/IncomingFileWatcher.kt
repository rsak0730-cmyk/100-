package com.aegisvault.app.drive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.FileProvider
import com.aegisvault.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Uploads files other apps created through the virtual drive.
 *
 * ## Why a watcher and not an upload inside `createDocument`
 *
 * `DocumentsProvider.openDocument(mode = "w")` hands out a `ParcelFileDescriptor`
 * that another process writes to. The provider has no idea when that write
 * finishes — the descriptor is closed by the *other* app, and there is no callback.
 * Uploading from `openDocument` would therefore start before the bytes exist.
 *
 * The provider's workaround is to open a plain file in `cacheDir/incoming_drive`
 * and record the mapping in shared prefs. This class drains those records: it runs
 * when the vault is next opened and after the drive returns to the foreground,
 * uploads each file through the normal encrypted path, and deletes the scratch
 * copy.
 *
 * ## The plaintext window, stated honestly
 *
 * Files created through the system picker sit **unencrypted** in the app's private
 * cache until this watcher runs. That is unavoidable for this mechanism — the
 * writing app needs a real file — but it is bounded: the directory is app-private
 * (no other app or the user can read it without root), the window is short, and
 * [sweepOrphans] deletes anything older than [MAX_AGE_MS] even when the upload
 * never happened.
 *
 * ## What is deliberately not done
 *
 * No background service. Android would kill it, and a foreground service for a
 * five-second upload is not worth the permanent notification. The vault is open
 * when the user returns to it, which is exactly when the drain needs to happen.
 */
class IncomingFileWatcher(
    private val context: Context,
    private val container: AppContainer,
) {

    /**
     * Uploads everything pending.
     *
     * @return how many files were taken into the vault
     */
    suspend fun drain(): Int = withContext(Dispatchers.IO) {
        val prefs = prefs()
        val pending = prefs.all.keys.filter { it.startsWith(PREFIX) }
        if (pending.isEmpty()) return@withContext 0

        var uploaded = 0
        for (key in pending) {
            val record = prefs.getString(key, null) ?: continue
            // Format: mime \u0000 displayName \u0000 absolutePath
            val parts = record.split('\u0000')
            if (parts.size != 3) {
                prefs.edit().remove(key).apply()
                continue
            }
            val (mime, name, path) = parts
            val file = File(path)

            if (!file.isFile) {
                // The writing app deleted or never wrote the file.
                prefs.edit().remove(key).apply()
                continue
            }

            val keys = container.session.keysOrNull()
            if (keys == null) {
                // Vault locked: nothing can be encrypted. Leave the records alone
                // and try again when it opens; the age sweep is the backstop.
                Log.d(TAG, "vault locked; deferring ${pending.size} incoming files")
                return@withContext uploaded
            }

            val ok = runCatching {
                container.uploadUseCase.execute(
                    request = com.aegisvault.app.domain.usecase.UploadFileUseCase.Request(
                        uri = uriFor(file),
                        metasKey = keys.metaKey,
                        aesKey = keys.aesKey,
                        folderId = null,
                        stripExif = container.settings.stripExif,
                        // A file written through the system picker is a fresh copy
                        // by definition, but it may be the same document uploaded
                        // twice; the shared dedupe keeps that from doubling storage.
                        isDuplicate = { sha, size ->
                            container.database.vaultDao()
                                .findByContentHash(sha, size) != null
                        },
                    ),
                    onProgress = { },
                ).isSuccess
            }.onFailure {
                Log.w(TAG, "could not upload $name; leaving it for the next attempt", it)
            }.getOrDefault(false)

            if (ok) {
                uploaded++
                prefs.edit().remove(key).apply()
                runCatching { file.delete() }
            }
        }
        uploaded
    }

    /**
     * Deletes scratch files with no pending record, or older than [MAX_AGE_MS].
     *
     * The first case is a write that started and never finished; the second is a
     * pending record whose upload kept failing. Both are plaintext, so neither may
     * be left indefinitely.
     */
    suspend fun sweepOrphans() = withContext(Dispatchers.IO) {
        val dir = dir()
        if (!dir.isDirectory) return@withContext
        val known = prefs().all.values
            .mapNotNull { it as? String }
            .mapNotNull { it.split('\u0000').getOrNull(2) }
            .toSet()
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS

        dir.listFiles()?.forEach { file ->
            val unreferenced = file.absolutePath !in known
            if (unreferenced || file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
        // Drop records whose file is gone, so the list does not grow forever.
        val prefs = prefs()
        prefs.all.keys.filter { it.startsWith(PREFIX) }.forEach { key ->
            val path = prefs.getString(key, null)?.split('\u0000')?.getOrNull(2)
            if (path == null || !File(path).isFile) prefs.edit().remove(key).apply()
        }
    }

    /** Runs both passes. Cheap enough to call on every vault open. */
    suspend fun runNow() {
        runCatching {
            sweepOrphans()
            drain()
        }.onFailure { Log.w(TAG, "incoming sweep failed", it) }
    }

    private fun uriFor(file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    private fun dir(): File = File(context.cacheDir, DIR)

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "IncomingFileWatcher"
        const val DIR = "incoming_drive"
        /**
         * Same file the provider writes. Changing it here without changing
         * [AegisDocumentsProvider] would silently stop the drain from ever
         * seeing a pending record.
         */
        const val PREFS = "aegisvault_drive"
        const val PREFIX = "incoming:"

        /** Scratch files older than this are deleted even if unreferenced. */
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
