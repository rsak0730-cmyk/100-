package com.aegisvault.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface VaultDao {

    // ---- items ---------------------------------------------------------

    @Query("SELECT * FROM vault_items WHERE is_trashed = 0 ORDER BY created_at DESC")
    fun observeAll(): Flow<List<VaultItemEntity>>

    @Query("SELECT * FROM vault_items WHERE category = :category ORDER BY created_at DESC")
    fun observeByCategory(category: String): Flow<List<VaultItemEntity>>

    /** Every row, trashed included: used by sync and the index backup. */
    @Query("SELECT * FROM vault_items ORDER BY created_at DESC")
    suspend fun getAll(): List<VaultItemEntity>

    @Query("SELECT * FROM vault_items WHERE id = :id")
    suspend fun getById(id: String): VaultItemEntity?

    @Query("SELECT * FROM vault_items WHERE tg_message_id = :tgMessageId LIMIT 1")
    suspend fun getByMessageId(tgMessageId: Long): VaultItemEntity?

    /** Every cached row belonging to one split upload, in ciphertext order. */
    @Query("SELECT * FROM vault_items WHERE group_id = :groupId ORDER BY part_index ASC")
    suspend fun getByGroupId(groupId: String): List<VaultItemEntity>

    @Upsert
    suspend fun upsert(item: VaultItemEntity)

    @Upsert
    suspend fun upsertAll(items: List<VaultItemEntity>)

    @Query("UPDATE vault_items SET encrypted_name = :encryptedName, display_name = :displayName, " +
        "category = :category, folder_id = :folderId, tags = :tags, updated_at = :updatedAt " +
        "WHERE id = :id")
    suspend fun updateClassification(
        id: String,
        encryptedName: String,
        displayName: String,
        category: String,
        folderId: String?,
        tags: String,
        updatedAt: Long,
    )

    /**
     * Duplicate probe: same plaintext digest, same length, not in the trash.
     *
     * The length is part of the predicate as a cheap guard — a SHA-256 collision
     * is not the threat here, but a digest stored by an older build for a file
     * that has since changed is, and matching on both makes a false positive
     * require two independent coincidences.
     */
    @Query(
        "SELECT * FROM vault_items WHERE content_sha256 = :sha256 " +
            "AND (total_plain_size_bytes = :sizeBytes " +
            "OR (total_plain_size_bytes IS NULL AND plain_size_bytes = :sizeBytes) " +
            "OR (total_plain_size_bytes IS NULL AND plain_size_bytes IS NULL " +
            "AND size_bytes = :sizeBytes)) " +
            "AND is_trashed = 0 LIMIT 1",
    )
    suspend fun findByContentHash(sha256: String, sizeBytes: Long): VaultItemEntity?

    @Query("SELECT COUNT(*) FROM vault_items")
    suspend fun countItems(): Int

    /** Rows whose metadata patch the server has not accepted yet (offline edits). */
    @Query("SELECT * FROM vault_items WHERE sync_state = :state")
    suspend fun pendingBySyncState(state: String): List<VaultItemEntity>

    @Query("DELETE FROM vault_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE vault_items SET is_trashed = 1 WHERE id = :id")
    suspend fun markTrashed(id: String)

    @Query("UPDATE vault_items SET is_trashed = 0 WHERE id = :id")
    suspend fun markRestored(id: String)

    @Query("SELECT * FROM vault_items WHERE is_trashed = 1 ORDER BY updated_at DESC")
    fun observeTrash(): Flow<List<VaultItemEntity>>

    @Query("SELECT * FROM vault_items WHERE is_trashed = 1 ORDER BY updated_at DESC")
    suspend fun getTrashed(): List<VaultItemEntity>

    @Query("DELETE FROM vault_items WHERE is_trashed = 1")
    suspend fun deleteAllTrashed()

    @Query("DELETE FROM vault_items")
    suspend fun deleteAll()

    /**
     * Replaces the cache with the server snapshot, but keeps rows that are
     * still waiting to be uploaded/deleted so an in-flight action is not lost.
     */
    @Transaction
    suspend fun replaceSynced(snapshot: List<VaultItemEntity>) {
        val pending = getAll().filter { it.syncState != SyncState.SYNCED }
        deleteAll()
        upsertAll(snapshot + pending)
    }

    /**
     * Applies one page of the incremental change feed atomically. Rows with
     * an unaccepted local metadata patch keep their optimistic values (the
     * server copy in the page is necessarily older than the edit the user
     * already sees); tombstoned ids are deleted outright, pending edit or
     * not — the server has forgotten the item entirely.
     */
    @Transaction
    suspend fun applySyncPage(upserts: List<VaultItemEntity>, deleteIds: List<String>) {
        for (entity in upserts) {
            val existing = getById(entity.id)
            if (existing != null && existing.syncState == SyncState.PENDING_METADATA) continue
            upsert(entity)
        }
        for (id in deleteIds) {
            deleteCachedBlob(id)
            deleteById(id)
        }
    }

    // ---- folders -------------------------------------------------------

    @Query("SELECT * FROM vault_folders ORDER BY created_at ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM vault_folders WHERE id = :id")
    suspend fun getFolder(id: String): FolderEntity?

    /**
     * Snapshot of every folder, for the encrypted index backup.
     *
     * The flow above drives UI; a backup needs a one-shot list so it can
     * serialise a consistent snapshot rather than collecting forever.
     */
    @Query("SELECT * FROM vault_folders ORDER BY created_at ASC")
    suspend fun getAllFolders(): List<FolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: FolderEntity)

    @Query("UPDATE vault_folders SET name = :name WHERE id = :id")
    suspend fun renameFolder(id: String, name: String)

    @Query("DELETE FROM vault_folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Query("UPDATE vault_items SET folder_id = NULL WHERE folder_id = :folderId")
    suspend fun clearFolderAssignments(folderId: String)

    // ---- blob cache ----------------------------------------------------

    @Upsert
    suspend fun upsertCachedBlob(blob: CachedBlobEntity)

    @Query("SELECT * FROM cached_blobs WHERE item_id = :itemId")
    suspend fun getCachedBlob(itemId: String): CachedBlobEntity?

    @Query("SELECT * FROM cached_blobs ORDER BY last_used_at ASC")
    suspend fun getCacheCandidates(): List<CachedBlobEntity>

    @Query("DELETE FROM cached_blobs WHERE item_id = :itemId")
    suspend fun deleteCachedBlob(itemId: String)

    @Query("DELETE FROM cached_blobs")
    suspend fun clearBlobCache()

    @Query("SELECT COALESCE(SUM(bytes), 0) FROM cached_blobs")
    suspend fun cachedBytes(): Long

    // ------------------------------------------------------------------
    // Music
    // ------------------------------------------------------------------

    /** All playable tracks, newest first, for the Music tab. */
    @Query(
        "SELECT * FROM vault_items WHERE category IN ('MUSIC', 'AUDIO') " +
            "AND is_trashed = 0 ORDER BY created_at DESC",
    )
    fun observeTracks(): Flow<List<VaultItemEntity>>

    @Query("SELECT * FROM vault_items WHERE category IN ('MUSIC', 'AUDIO') ORDER BY created_at DESC")
    suspend fun getTracks(): List<VaultItemEntity>

    /** Tracks in one playlist, ordered by when they were added. */
    @Query("SELECT * FROM vault_items WHERE playlist_id = :playlistId ORDER BY created_at ASC")
    suspend fun getPlaylistTracks(playlistId: String): List<VaultItemEntity>

    @Query("UPDATE vault_items SET playlist_id = :playlistId WHERE id = :itemId")
    suspend fun assignPlaylist(itemId: String, playlistId: String?)

    @Query("UPDATE vault_items SET artist = :artist, album = :album, duration_ms = :durationMs WHERE id = :id")
    suspend fun updateAudioTags(id: String, artist: String?, album: String?, durationMs: Long)

    /** Distinct artists for the "Artists" shelf; blank values are skipped. */
    @Query(
        "SELECT DISTINCT artist FROM vault_items " +
            "WHERE category IN ('MUSIC', 'AUDIO') AND artist IS NOT NULL AND artist != '' " +
            "ORDER BY artist COLLATE NOCASE ASC",
    )
    suspend fun getArtists(): List<String>

    // Playlists

    @Query(
        "SELECT p.id AS id, p.name AS name, p.created_at AS created_at, " +
            "COUNT(i.id) AS track_count, " +
            "COALESCE(SUM(i.duration_ms), 0) AS total_duration_ms " +
            "FROM vault_playlists p LEFT JOIN vault_items i ON i.playlist_id = p.id " +
            "GROUP BY p.id ORDER BY p.created_at ASC",
    )
    fun observePlaylistSummaries(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM vault_playlists ORDER BY created_at ASC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    /** Snapshot of every playlist, for the encrypted index backup. */
    @Query("SELECT * FROM vault_playlists ORDER BY created_at ASC")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM vault_playlists WHERE id = :id")
    suspend fun getPlaylist(id: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Query("UPDATE vault_playlists SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: String, name: String)

    @Query("DELETE FROM vault_playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Query("UPDATE vault_items SET playlist_id = NULL WHERE playlist_id = :playlistId")
    suspend fun unassignPlaylistTracks(playlistId: String)

    // ------------------------------------------------------------------
    // Profile analytics (aggregated on-device; indexed columns only)
    // ------------------------------------------------------------------

    /**
     * Lightweight projection for storage analytics. One row per vault item
     * (split parts included); logical-file grouping happens in the
     * aggregator. Never selects ciphertext names or key material.
     */
    @Query(
        "SELECT id, display_name, category, mime_type, size_bytes, plain_size_bytes, " +
            "total_plain_size_bytes, folder_id, created_at, updated_at, is_trashed, " +
            "group_id, part_index FROM vault_items",
    )
    suspend fun analyticsItems(): List<ItemAnalyticsRow>

    /** Measured transfer history within a window, oldest first. */
    @Query(
        "SELECT * FROM transfer_history WHERE started_at >= :sinceMs " +
            "ORDER BY started_at ASC LIMIT :limit",
    )
    suspend fun transferHistorySince(sinceMs: Long, limit: Int = 5000): List<TransferHistoryEntity>

    /** Currently queued transfers (restart-safe intents). */
    @Query("SELECT * FROM transfer_intents ORDER BY enqueued_at ASC")
    suspend fun transferIntentsAll(): List<TransferIntentEntity>

    /** Privacy control: wipes measured transfer history (rows only). */
    @Query("DELETE FROM transfer_history")
    suspend fun clearTransferHistory()

    // ------------------------------------------------------------------
    // Privacy
    // ------------------------------------------------------------------

    /**
     * Overwrites the decrypted projection in place.
     *
     * Called on lock. The ciphertext columns stay intact so the item can be
     * rehydrated on the next unlock without a round-trip; only the plaintext
     * (`display_name`, `artist`, `album`) is destroyed.
     */
    @Query("UPDATE vault_items SET display_name = '', artist = NULL, album = NULL")
    suspend fun purgeDecryptedTitles()

    /** Writes one re-decrypted title back after [purgeDecryptedTitles]. */
    @Query("UPDATE vault_items SET display_name = :name WHERE id = :id")
    suspend fun setDisplayName(id: String, name: String)

    /**
     * Batch version of [setDisplayName]: one transaction, one list
     * re-emission. Per-row updates made restoreNames churn the whole item
     * flow (and its mapping) once per row on large vaults.
     */
    @Transaction
    suspend fun setDisplayNames(updates: List<Pair<String, String>>) {
        for ((id, name) in updates) setDisplayName(id, name)
    }

    // ------------------------------------------------------------------
    // Transfer history & restart-safe intents (v6)
    // ------------------------------------------------------------------

    @Insert
    suspend fun insertTransferHistory(row: TransferHistoryEntity): Long

    /** Newest first. */
    @Query("SELECT * FROM transfer_history ORDER BY id DESC LIMIT :limit")
    suspend fun transferHistory(limit: Int): List<TransferHistoryEntity>

    /** Keeps only the newest [keep] history rows. */
    @Query("DELETE FROM transfer_history WHERE id NOT IN (SELECT id FROM transfer_history ORDER BY id DESC LIMIT :keep)")
    suspend fun pruneTransferHistory(keep: Int)

    /** Lock purge for the decrypted history projection (names + errors). */
    @Query("UPDATE transfer_history SET display_name = '', error = NULL")
    suspend fun purgeTransferHistoryNames()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransferIntent(row: TransferIntentEntity)

    @Query("SELECT * FROM transfer_intents WHERE direction = :direction ORDER BY enqueued_at")
    suspend fun transferIntents(direction: String): List<TransferIntentEntity>

    @Query("DELETE FROM transfer_intents WHERE intent_key = :intentKey")
    suspend fun deleteTransferIntent(intentKey: String)

    /** Lock purge for intent display names (rows themselves must survive lock). */
    @Query("UPDATE transfer_intents SET display_name = ''")
    suspend fun purgeTransferIntentNames()

    @Query("UPDATE transfer_intents SET resume_data = :resumeData WHERE intent_key = :intentKey")
    suspend fun setTransferIntentResumeData(intentKey: String, resumeData: String?)
}
