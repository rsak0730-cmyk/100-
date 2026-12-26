package com.aegisvault.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Local cache of remote metadata. The server only ever sees ciphertext, so this
 * table stores the ciphertext *plus* the locally decrypted name/tags to keep
 * search instant and offline.
 *
 * `encrypted_name`/`tags` are kept so a future re-sync can detect changes made
 * from another device; `display_name`, `artist` and `album` are the decrypted
 * projection and are wiped by [VaultDao.purgeDecryptedTitles] on lock.
 */
@Entity(
    tableName = "vault_items",
    indices = [
        Index("category"),
        Index("folder_id"),
        Index("created_at"),
        Index("playlist_id"),
        // Not unique: Telegram message ids repeat across channels, and rows
        // from two channels may legitimately share one (v7).
        Index("tg_message_id"),
        Index("content_sha256"),
        Index("is_trashed"),
        Index("group_id"),
    ],
)
data class VaultItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "encrypted_name") val encryptedName: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "iv_hex") val ivHex: String,
    @ColumnInfo(name = "thumb_iv_hex") val thumbIvHex: String?,
    @ColumnInfo(name = "tg_message_id") val tgMessageId: Long,
    @ColumnInfo(name = "thumb_message_id") val thumbMessageId: Long?,
    @ColumnInfo(name = "folder_id") val folderId: String?,
    @ColumnInfo(name = "tags") val tags: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "sync_state") val syncState: String = SyncState.SYNCED,
    @ColumnInfo(name = "local_thumb_path") val localThumbPath: String? = null,
    @ColumnInfo(name = "artist") val artist: String? = null,
    @ColumnInfo(name = "album") val album: String? = null,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0L,
    @ColumnInfo(name = "playlist_id") val playlistId: String? = null,
    /**
     * SHA-256 of the *plaintext* before encryption, hex.
     *
     * Computed on-device and sent to the server alongside the metadata so a
     * duplicate can be detected before a second copy is uploaded. It leaks a
     * fingerprint of the file to anyone who can read the metadata row — which is
     * the accepted trade for not paying for the same 2 GB twice. Nullable because
     * rows created before this column existed have no digest.
     */
    @ColumnInfo(name = "content_sha256") val contentSha256: String? = null,
    /** Soft-delete flag backing the 30-day trash. */
    @ColumnInfo(name = "is_trashed") val isTrashed: Boolean = false,
    /**
     * Split-upload linkage (Room v5). Both null (and [groupId] null) means the
     * file was uploaded whole. [groupId] duplicates the value inside the
     * encrypted metadata blob so parts can be fetched by group without
     * decrypting every row.
     */
    @ColumnInfo(name = "part_index") val partIndex: Int? = null,
    @ColumnInfo(name = "total_parts") val totalParts: Int? = null,
    @ColumnInfo(name = "group_id") val groupId: String? = null,
    /**
     * Authenticated-payload linkage (Room v7). [payloadFormat] is null on
     * legacy rows (read as CTR); [plainSizeBytes] is this segment's
     * plaintext length (null on legacy rows, where it equals [sizeBytes]).
     * [channelId] is the Telegram channel holding the blobs — message ids
     * are only unique per channel, so streams address rows by all three.
     */
    @ColumnInfo(name = "payload_format") val payloadFormat: String? = null,
    @ColumnInfo(name = "plain_size_bytes") val plainSizeBytes: Long? = null,
    @ColumnInfo(name = "channel_id") val channelId: String? = null,
    /**
     * Whole-logical-file plaintext size from the encrypted metadata. For a
     * split part this differs from [plainSizeBytes] (the segment slice) and
     * is what the content-hash duplicate probe matches against: the digest
     * is over the whole file, so every part row must be findable by it.
     */
    @ColumnInfo(name = "total_plain_size_bytes") val totalPlainSizeBytes: Long? = null,
)

/**
 * One finished transfer (upload or download), persisted so the transfer
 * timeline survives process death.
 *
 * `display_name`/`error` are the decrypted projection, exactly like
 * `vault_items.display_name`: plaintext on disk only while unlocked, wiped
 * by the same lock purge (see VaultDao.purgeTransferHistoryNames). The row
 * itself (stage, sizes, times) is not secret and stays.
 */
@Entity(tableName = "transfer_history")
data class TransferHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    /** [TransferDirection.UPLOAD] or [TransferDirection.DOWNLOAD]. */
    @ColumnInfo(name = "direction") val direction: String,
    /** Tracker stage name at termination (DONE / FAILED / DUPLICATE / CANCELLED). */
    @ColumnInfo(name = "stage") val stage: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    /** Vault item id: uploads after storing, downloads always. Resolves names post-restart. */
    @ColumnInfo(name = "vault_item_id") val vaultItemId: String? = null,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long = 0,
    @ColumnInfo(name = "bytes_written") val bytesWritten: Long = 0,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long,
    @ColumnInfo(name = "error") val error: String? = null,
)

/**
 * Restart-safe transfer intent (Room v6).
 *
 * One row per queued-but-unfinished transfer. Written when the transfer is
 * enqueued, deleted when it reaches any terminal outcome, and read back on
 * unlock: uploads re-queue from their source URI, downloads from their
 * vault item id. No keys are ever stored — a killed process simply
 * restarts the transfer cleanly after the next unlock, or fails visibly
 * (e.g. an expired URI grant) instead of vanishing silently.
 *
 * `display_name` is purged on lock like other decrypted projections; the
 * upload path re-resolves it from the provider when it runs.
 * `resume_data` carries resumable-upload session pointers (ciphertext-side
 * ids and IVs only — never key material).
 */
@Entity(tableName = "transfer_intents")
data class TransferIntentEntity(
    /** "UP:<uri>" or "DL:<vault item id>" — unique per source. */
    @PrimaryKey @ColumnInfo(name = "intent_key") val intentKey: String,
    @ColumnInfo(name = "direction") val direction: String,
    @ColumnInfo(name = "vault_item_id") val vaultItemId: String? = null,
    @ColumnInfo(name = "uri_string") val uriString: String? = null,
    @ColumnInfo(name = "folder_id") val folderId: String? = null,
    @ColumnInfo(name = "display_name") val displayName: String = "",
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long = 0,
    @ColumnInfo(name = "resume_data") val resumeData: String? = null,
    @ColumnInfo(name = "enqueued_at") val enqueuedAt: Long,
)

/** Discriminator for history/intent rows. */
object TransferDirection {
    const val UPLOAD = "UPLOAD"
    const val DOWNLOAD = "DOWNLOAD"

    /** Intent primary key for an upload source URI. */
    fun uploadKey(uriString: String): String = "UP:$uriString"

    /** Intent primary key for a download vault item id. */
    fun downloadKey(itemId: String): String = "DL:$itemId"
}

object SyncState {
    const val SYNCED = "SYNCED"
    const val PENDING_UPLOAD = "PENDING_UPLOAD"
    const val PENDING_DELETE = "PENDING_DELETE"

    /**
     * A metadata patch (rename/tags/folder) the server has not accepted yet.
     * The optimistic local row is authoritative until the retry succeeds, so
     * incremental sync must never overwrite it with the server's older copy.
     */
    const val PENDING_METADATA = "PENDING_METADATA"
}

/** Virtual folders live only on the device. */
@Entity(tableName = "vault_folders")
data class FolderEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "accent") val accent: Long?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * Music playlists. Device-local like folders: a playlist is a private ordering
 * of songs, and syncing its name would leak taste to the server for no gain.
 */
@Entity(tableName = "vault_playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * Tracks which vault items have already been pulled into the local video cache
 * so ExoPlayer can reuse a decrypted-offset ciphertext file across sessions.
 */
@Entity(
    tableName = "cached_blobs",
    foreignKeys = [
        ForeignKey(
            entity = VaultItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("item_id"), Index("last_used_at")],
)
data class CachedBlobEntity(
    @PrimaryKey @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "path") val path: String,
    @ColumnInfo(name = "bytes") val bytes: Long,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long,
)

/**
 * Lightweight projection of `vault_items` for profile storage analytics:
 * every column the dashboard aggregates and nothing else (no ciphertext
 * names, no IVs, no tags) so the query stays cheap on large vaults.
 */
data class ItemAnalyticsRow(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "plain_size_bytes") val plainSizeBytes: Long?,
    @ColumnInfo(name = "total_plain_size_bytes") val totalPlainSizeBytes: Long?,
    @ColumnInfo(name = "folder_id") val folderId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "is_trashed") val isTrashed: Boolean,
    @ColumnInfo(name = "group_id") val groupId: String?,
    @ColumnInfo(name = "part_index") val partIndex: Int?,
)

/** Row exposing a playlist with its aggregate track count and duration. */
data class PlaylistSummary(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "track_count") val trackCount: Int,
    @ColumnInfo(name = "total_duration_ms") val totalDurationMs: Long,
)
