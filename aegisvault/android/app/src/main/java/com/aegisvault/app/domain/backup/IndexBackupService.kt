package com.aegisvault.app.domain.backup

import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.toApiResult
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.data.local.FolderEntity
import com.aegisvault.app.data.local.PlaylistEntity
import com.aegisvault.app.data.local.VaultDao
import com.aegisvault.app.data.local.VaultItemEntity
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.data.remote.dto.IndexBackupInfo
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest

/**
 * Encrypted index backup and restore.
 *
 * ## Why this exists
 *
 * Telegram holds every blob, but the *index* — which message id is which file,
 * which folder it belongs to, which playlist orders it — lives in Room and on the
 * server's Postgres. If that database is lost, the blobs are still in the channel
 * but nothing can address them. This service snapshots the index, encrypts it
 * locally, and parks it in `TG_CHANNEL_ID` alongside the payloads.
 *
 * ## What the server can see
 *
 * Nothing useful. The snapshot is AES-256-GCM ciphertext under a key derived from
 * the user's vault key, so the server stores an opaque blob and cannot read a
 * single filename. That is also why restore needs only the Master PIN: the PIN
 * derives the key, the key decrypts the snapshot, and the snapshot rebuilds the
 * index. The server is a dumb byte carrier in both directions, which is exactly
 * what makes the guarantee hold even if it is compromised.
 *
 * ## Format
 *
 * ```
 * plaintext = UTF-8 JSON { version, createdAt, items[], folders[], playlists[] }
 * blob      = iv(12) || AES-256-GCM(plaintext, aad = "aegisvault:index:v1")
 * ```
 *
 * The AAD binds the snapshot to its purpose, so a ciphertext lifted from a file
 * payload cannot be replayed as an index (or vice versa) even though both use
 * the same key.
 */
class IndexBackupService(
    private val dao: VaultDao,
    private val api: VaultApi,
    private val session: VaultSession,
    private val bearer: () -> String,
) {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** Builds the plaintext snapshot from whatever Room currently holds. */
    private suspend fun buildSnapshot(): IndexSnapshot {
        val items = dao.getAll().map { it.toBackup() }
        val folders = dao.getAllFolders().map { FolderBackup(it.id, it.name, it.accent, it.createdAt) }
        val playlists = dao.getAllPlaylists().map { PlaylistBackup(it.id, it.name, it.createdAt) }
        return IndexSnapshot(
            version = FORMAT_VERSION,
            createdAt = System.currentTimeMillis(),
            items = items,
            folders = folders,
            playlists = playlists,
        )
    }

    /**
     * Encrypts the current index and uploads it.
     *
     * @return the server's description of the stored snapshot
     */
    suspend fun backup(): ApiResult<IndexBackupInfo> = withContext(Dispatchers.IO) {
        val keys = session.keysOrNull()
            ?: return@withContext ApiResult.Failure("Unlock the vault before backing up.")

        val snapshot = buildSnapshot()
        val plaintext = gson.toJson(snapshot).toByteArray(Charsets.UTF_8)

        // `aesGcmEncrypt` draws a fresh random IV per call and prepends it, so
        // the blob is self-contained: iv || ciphertext || tag. A fresh IV every
        // time is mandatory — reusing one under GCM would leak the XOR of two
        // indexes and void the authentication guarantee entirely.
        val blob = VaultCryptoEngine.aesGcmEncrypt(keys.metaKey, plaintext, INDEX_AAD)
        try {
            val part = MultipartBody.Part.createFormData(
                "blob",
                "vault_index.enc",
                blob.toRequestBody("application/octet-stream".toMediaType()),
            )
            val response = api.backupIndex(bearer(), part)
            if (!response.isSuccessful) {
                // Reuse the shared converter so the bridge's error envelope
                // (message/code/retryAfter) surfaces to the user unchanged.
                return@withContext response.toApiResult { it.backup ?: IndexBackupInfo() }
            }
            val info = response.body()?.backup
            if (info == null) {
                return@withContext ApiResult.Failure(
                    "The server accepted the backup but returned no details.",
                    response.code(),
                )
            }
            ApiResult.Success(info, response.code())
        } finally {
            // The plaintext buffer holds every filename and folder in the
            // clear. Zero it before it leaves scope.
            plaintext.fill(0)
        }
    }

    /** Fetches the newest snapshot and rebuilds the local index from it. */
    suspend fun restore(): ApiResult<RestoreOutcome> = withContext(Dispatchers.IO) {
        val keys = session.keysOrNull()
            ?: return@withContext ApiResult.Failure("Unlock the vault before restoring.")

        val response = api.latestIndexBlob(bearer())
        if (!response.isSuccessful) {
            // No body to transform on the error path, so read the envelope via
            // a success-typed converter and discard the value.
            return@withContext response.toApiResult { Unit }.let { result ->
                if (result is ApiResult.Failure) result
                else ApiResult.Failure("No index snapshot could be downloaded.", response.code())
            }
        }
        val blob = response.body()?.use { it.bytes() }
            ?: return@withContext ApiResult.Failure("The server returned an empty snapshot.")

        // Verify the digest the server advertised (when it sent one). A
        // truncated download would otherwise surface as a confusing GCM tag
        // mismatch instead of a clear "the snapshot was damaged" message.
        val advertised = response.headers()["X-Vault-Backup-Sha256"]
        if (advertised != null) {
            val actual = MessageDigest.getInstance("SHA-256").digest(blob)
                .joinToString("") { "%02x".format(it) }
            if (!actual.equals(advertised, ignoreCase = true)) {
                blob.fill(0)
                return@withContext ApiResult.Failure(
                    "The index snapshot was corrupted in transit (checksum mismatch).",
                )
            }
        }

        val plaintext = try {
            VaultCryptoEngine.aesGcmDecrypt(keys.metaKey, blob, INDEX_AAD)
        } catch (error: Exception) {
            blob.fill(0)
            // A GCM failure here means either the snapshot was tampered with or
            // it was encrypted under a different Master PIN. Both are worth
            // saying plainly rather than surfacing a raw AEADBadTagException.
            return@withContext ApiResult.Failure(
                message = "Could not decrypt the snapshot. It was encrypted with a " +
                    "different Master PIN, or it has been tampered with.",
                cause = error,
            )
        }

        val snapshot = try {
            gson.fromJson(String(plaintext, Charsets.UTF_8), IndexSnapshot::class.java)
        } catch (error: Exception) {
            plaintext.fill(0)
            return@withContext ApiResult.Failure(
                message = "The snapshot is not a valid index.",
                cause = error,
            )
        } finally {
            plaintext.fill(0)
            blob.fill(0)
        }

        if (snapshot == null) {
            return@withContext ApiResult.Failure("The snapshot is empty.")
        }
        if (snapshot.version > FORMAT_VERSION) {
            return@withContext ApiResult.Failure(
                "This snapshot was written by a newer version of AegisVault " +
                    "(format ${snapshot.version}); update the app to restore it.",
            )
        }

        // Merge rather than replace: a restore after a partial database loss
        // should not delete files the user uploaded since the last backup.
        val existing = dao.getAll().associateBy { it.id }
        val restoredItems = snapshot.items.map { it.toEntity() }
        val newItems = restoredItems.count { it.id !in existing }
        dao.upsertAll(restoredItems)
        snapshot.folders.forEach { dao.insertFolder(it.toEntity()) }
        snapshot.playlists.forEach { dao.insertPlaylist(it.toEntity()) }

        ApiResult.Success(
            RestoreOutcome(
                items = restoredItems.size,
                newItems = newItems,
                folders = snapshot.folders.size,
                playlists = snapshot.playlists.size,
                createdAt = snapshot.createdAt,
            ),
        )
    }

    /** Metadata only; used by Settings to show "last backed up ..." without downloading. */
    suspend fun latest(): ApiResult<IndexBackupInfo> = withContext(Dispatchers.IO) {
        val response = api.latestIndex(bearer())
        if (!response.isSuccessful) {
            return@withContext response.toApiResult { it.backup ?: IndexBackupInfo() }
        }
        ApiResult.Success(response.body()?.backup ?: IndexBackupInfo(), response.code())
    }

    data class RestoreOutcome(
        val items: Int,
        val newItems: Int,
        val folders: Int,
        val playlists: Int,
        val createdAt: Long,
    )

    // ------------------------------------------------------------------
    // Wire format
    // ------------------------------------------------------------------

    data class IndexSnapshot(
        val version: Int = FORMAT_VERSION,
        val createdAt: Long = 0,
        val items: List<ItemBackup> = emptyList(),
        val folders: List<FolderBackup> = emptyList(),
        val playlists: List<PlaylistBackup> = emptyList(),
    )

    /**
     * One vault item as stored in a snapshot.
     *
     * Deliberately excludes `displayName`, `artist` and `album`: those are the
     * decrypted projection and are wiped on lock, so putting them in a backup
     * would leak plaintext filenames into a blob that outlives the session.
     */
    data class ItemBackup(
        val id: String,
        val encryptedName: String,
        val category: String,
        val mimeType: String,
        val sizeBytes: Long,
        val ivHex: String,
        val thumbIvHex: String?,
        val tgMessageId: Long,
        val thumbMessageId: Long?,
        val folderId: String?,
        val tags: String,
        val createdAt: Long,
        val updatedAt: Long,
        val durationMs: Long = 0,
        val playlistId: String? = null,
        val channelId: String? = null,
        val partIndex: Int? = null,
        val totalParts: Int? = null,
    )

    data class FolderBackup(
        val id: String,
        val name: String,
        val accent: Long?,
        val createdAt: Long,
    )

    data class PlaylistBackup(
        val id: String,
        val name: String,
        val createdAt: Long,
    )

    private fun VaultItemEntity.toBackup() = ItemBackup(
        id = id,
        encryptedName = encryptedName,
        category = category,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        ivHex = ivHex,
        thumbIvHex = thumbIvHex,
        tgMessageId = tgMessageId,
        thumbMessageId = thumbMessageId,
        folderId = folderId,
        tags = tags,
        createdAt = createdAt,
        updatedAt = updatedAt,
        durationMs = durationMs,
        playlistId = playlistId,
        partIndex = null,
        totalParts = null,
    )

    private fun ItemBackup.toEntity() = VaultItemEntity(
        id = id,
        encryptedName = encryptedName,
        // The decrypted title is not in the snapshot; the next sync or a
        // metadata fetch repopulates it. Falling back to the ciphertext keeps
        // the row visible instead of blank until then.
        displayName = "",
        category = category,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        ivHex = ivHex,
        thumbIvHex = thumbIvHex,
        tgMessageId = tgMessageId,
        thumbMessageId = thumbMessageId,
        folderId = folderId,
        tags = tags,
        createdAt = createdAt,
        updatedAt = updatedAt,
        durationMs = durationMs,
        playlistId = playlistId,
    )

    private fun FolderBackup.toEntity() = FolderEntity(id, name, accent, createdAt)

    private fun PlaylistBackup.toEntity() = PlaylistEntity(id, name, createdAt)

    companion object {
        /** Bumped only when the JSON shape changes incompatibly. */
        const val FORMAT_VERSION = 1

        /**
         * Additional authenticated data. Binds the ciphertext to the index use
         * case so it cannot be swapped with a file payload encrypted under the
         * same key.
         */
        private val INDEX_AAD = "aegisvault:index:v1".toByteArray(Charsets.UTF_8)
    }
}
