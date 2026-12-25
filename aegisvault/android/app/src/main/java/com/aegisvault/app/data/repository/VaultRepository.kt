package com.aegisvault.app.data.repository

import com.aegisvault.app.core.crypto.MetadataCodec
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.safeApiCall
import com.aegisvault.app.core.network.toApiResult
import com.aegisvault.app.data.local.FolderEntity
import com.aegisvault.app.data.local.PlaylistEntity
import com.aegisvault.app.data.local.SyncState
import com.aegisvault.app.data.local.VaultDao
import com.aegisvault.app.data.local.VaultItemEntity
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.data.remote.dto.PatchItemRequest
import com.aegisvault.app.data.remote.dto.VaultItemDto
import com.aegisvault.app.domain.model.SplitGroups
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.domain.model.VaultPlaylist
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.jvm.Volatile

/**
 * Single source of truth for vault metadata.
 *
 * Room is the read path (instant, offline, searchable); the bridge is the sync
 * path. Names and tags are decrypted in memory when mapping DTOs/rows, and the
 * decrypted projection is never written back to disk unencrypted... except for
 * the `display_name` column, which exists purely so search feels instant while
 * the app is unlocked. [purgePlaintext] overwrites it on lock, and [restoreNames]
 * rebuilds it from the ciphertext on the next unlock.
 */
class VaultRepository(
    private val dao: VaultDao,
    private val api: VaultApi,
    private val settings: SecureSettings,
    private val bearerProvider: () -> String,
) {

    private val gson = Gson()

    /** Replaced whenever the vault is unlocked with a different key. */
    @Volatile
    private var codec: MetadataCodec? = null

    /** True while the decoy vault is open; see [bindDecoy]. */
    @Volatile
    private var decoy: Boolean = false

    /**
     * Whether the decoy vault is currently open.
     *
     * Settings needs this to warn that changes made now edit the decoy's
     * configuration, not the real vault's. Read from here rather than the
     * Activity: the ViewModel has the container, not the Activity.
     */
    val decoyActive: Boolean get() = decoy

    fun bindCodec(metadataKey: ByteArray) {
        codec = MetadataCodec(metadataKey)
    }

    fun unbind() {
        codec = null
        decoy = false
    }

    /**
     * Switches the read path into decoy mode.
     *
     * The decoy vault is not a second database: the wrapped decoy key derives a
     * *different* metadata key, so every `encrypted_name` row fails to decrypt.
     * Without this flag those rows fall back to their raw base64 ciphertext,
     * which makes the decoy look like a wall of gibberish — an immediate tell.
     * In decoy mode the local index is simply not read at all, so the decoy
     * opens to an empty gallery and stays empty even if the real vault syncs.
     */
    fun bindDecoy(metadataKey: ByteArray) {
        codec = MetadataCodec(metadataKey)
        decoy = true
    }

    /**
     * Destroys the plaintext projection of every title. Call on lock.
     *
     * The ciphertext columns are untouched, so [restoreNames] can rebuild this
     * from the same rows without a network round-trip.
     */
    suspend fun purgePlaintext() {
        dao.purgeDecryptedTitles()
        // Transfer history/intent names are decrypted projections too: the
        // rows stay (history shape + restart intents), the names go.
        dao.purgeTransferHistoryNames()
        dao.purgeTransferIntentNames()
    }

    /** One vault item by id, or null when it no longer exists locally. */
    suspend fun itemById(itemId: String): VaultItem? = withContext(Dispatchers.IO) {
        dao.getById(itemId)?.let(::toDomain)
    }

    /**
     * Re-decrypts [VaultItemEntity.encryptedName] into `display_name`.
     *
     * Best-effort per row: a row that fails to decrypt keeps the empty title
     * rather than leaking ciphertext into the UI.
     *
     * @return how many rows were rehydrated
     */
    suspend fun restoreNames(): Int = withContext(Dispatchers.Default) {
        val codecRef = codec ?: return@withContext 0
        if (decoy) return@withContext 0
        // One transaction for the whole rebuild: per-row updates re-emitted
        // the entire item list (re-mapping every row) once per row, which
        // left large galleries title-less for seconds after every unlock.
        val updates = planNameRestores(dao.getAll(), codecRef::tryDecryptName)
        if (updates.isNotEmpty()) dao.setDisplayNames(updates)
        updates.size
    }

    val items: Flow<List<VaultItem>> =
        dao.observeAll()
            .map { rows -> if (decoy) emptyList() else rows.mapNotNull(::toDomain) }
            .flowOn(Dispatchers.Default)

    val folders: Flow<List<VaultFolder>> =
        dao.observeFolders()
            .map { rows -> rows.map { VaultFolder(it.id, it.name, it.accent, it.createdAt) } }
            .flowOn(Dispatchers.Default)

    /** Music only, newest first — powers the Music tab and the queue. */
    val tracks: Flow<List<VaultItem>> =
        dao.observeTracks()
            .map { rows -> rows.mapNotNull(::toDomain) }
            .flowOn(Dispatchers.Default)

    /** Playlists with their aggregate track count and duration. */
    val playlists: Flow<List<VaultPlaylist>> =
        dao.observePlaylistSummaries()
            .map { rows ->
                rows.map {
                    VaultPlaylist(
                        id = it.id,
                        name = it.name,
                        createdAtEpochMs = it.createdAt,
                        trackCount = it.trackCount,
                        totalDurationMs = it.totalDurationMs,
                    )
                }
            }
            .flowOn(Dispatchers.Default)

    // ------------------------------------------------------------------
    // Sync
    // ------------------------------------------------------------------

    /**
     * Pulls the complete server snapshot into Room; safe to call when
     * offline. The snapshot is fetched in full (every page, live and
     * trashed) before anything is written: [VaultDao.replaceSynced]
     * deletes every local row that is not in the snapshot, so applying a
     * partial page — the old single 500-item fetch — deleted the rest of
     * the vault from the local index on every sync. A failure at any
     * point leaves the existing cache untouched.
     */
    suspend fun sync(): ApiResult<Int> = withContext(Dispatchers.IO) {
        // A decoy must not pull the real library into the local index: even with
        // reads filtered, the rows would sit on disk under the real vault's names.
        if (decoy) return@withContext ApiResult.Success(0)
        // Without the codec, dtoToEntity would rewrite every display name
        // to the "Locked item" placeholder and replaceSynced would commit
        // that loss. Refuse instead: the cached list stays intact.
        if (codec == null) {
            return@withContext ApiResult.Failure("Vault is locked", status = 423)
        }
        val fetched = runCatching {
            val bearer = bearerProvider()
            val live = collectPaged(SYNC_PAGE_SIZE) { offset ->
                pageItems(bearer, offset, trashed = false)
            }
            val trashed = collectPaged(SYNC_PAGE_SIZE) { offset ->
                pageItems(bearer, offset, trashed = true)
            }
            val byId = LinkedHashMap<String, VaultItemEntity>()
            for (dto in live) dtoToEntity(dto)?.let { byId[it.id] = it }
            for (dto in trashed) dtoToEntity(dto)?.let { byId[it.id] = it.copy(isTrashed = true) }
            byId.values.toList()
        }
        when {
            fetched.isFailure -> ApiResult.Failure(
                message = fetched.exceptionOrNull()?.message ?: "Sync failed",
                cause = fetched.exceptionOrNull(),
            )

            else -> {
                val rows = fetched.getOrThrow()
                dao.replaceSynced(rows)
                settings.markSynced(System.currentTimeMillis())
                // The list is already on screen; now let the bridge drop anything that was deleted
                // from the Telegram channel, so it disappears here instead of failing on every open.
                reconcileIfDue()
                ApiResult.Success(rows.size)
            }
        }
    }

    private suspend fun pageItems(
        bearer: String,
        offset: Int,
        trashed: Boolean,
    ): List<VaultItemDto> {
        val response = api.items(
            bearer,
            limit = SYNC_PAGE_SIZE,
            offset = offset,
            trashed = if (trashed) 1 else null,
        )
        if (!response.isSuccessful) {
            throw IOException("items sync failed: HTTP ${response.code()}")
        }
        return response.body()?.items
            ?: throw IOException("items sync returned no body")
    }

    suspend fun ping(): ApiResult<Long> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        safeApiCall { api.ping().toApiResult { _ -> System.currentTimeMillis() - started } }
    }

    // ------------------------------------------------------------------
    // Items deleted from the Telegram channel
    // ------------------------------------------------------------------

    @Volatile
    private var lastReconcileAt = 0L

    /**
     * Deleting a file in the Telegram app leaves the bridge's row (and ours) behind, so the
     * app kept listing an item whose bytes were gone and re-requested its thumbnail on
     * every refresh. This asks the bridge to check Telegram and forget the dead rows.
     *
     * Throttled: each check is a round trip through the bridge to Telegram. A failure
     * (offline, a bridge without the route, a 409 refusal) is ignored on purpose; it only
     * means nothing was removed this time.
     */
    private suspend fun reconcileIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastReconcileAt < RECONCILE_INTERVAL_MS) return
        lastReconcileAt = now
        val result = safeApiCall { api.reconcile(bearerProvider()).toApiResult { it.ids } }
        if (result is ApiResult.Success) forget(result.value)
    }

    /** Removes items from the local index and deletes their cached bytes. */
    private suspend fun forget(ids: List<String>) {
        for (id in ids) {
            runCatching {
                dao.getCachedBlob(id)?.let { runCatching { File(it.path).delete() } }
                dao.deleteCachedBlob(id)
                dao.deleteById(id)
            }
        }
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    /**
     * Describes what should happen to an item's folder. A nullable parameter
     * cannot distinguish "leave unchanged" from "move to Unsorted", hence the
     * explicit sealed type.
     */
    sealed interface FolderChange {
        data object Unchanged : FolderChange
        data object ToUnsorted : FolderChange
        data class To(val folderId: String) : FolderChange
    }

    suspend fun patchMetadata(
        id: String,
        displayName: String?,
        category: VaultCategory?,
        folderChange: FolderChange,
        tags: List<String>?,
    ): ApiResult<Unit> = withContext(Dispatchers.IO) {
        val current = dao.getById(id)
            ?: return@withContext ApiResult.Failure("Item not found locally", status = 404)
        val codecRef = codec ?: return@withContext ApiResult.Failure("Vault is locked")

        val name = displayName ?: current.displayName
        val encryptedName = if (displayName != null) codecRef.encryptName(name) else current.encryptedName
        val nextTags = tags ?: decryptTagsOf(current)
        val nextCategory = category ?: VaultCategory.fromWire(current.category)
        val nextFolderId = when (folderChange) {
            FolderChange.Unchanged -> current.folderId
            FolderChange.ToUnsorted -> null
            is FolderChange.To -> folderChange.folderId
        }

        val result = safeApiCall {
            api.patchItem(
                bearerProvider(),
                id,
                PatchItemRequest(
                    encryptedName = encryptedName,
                    category = nextCategory.name,
                    folderId = nextFolderId,
                    tags = nextTags.ifEmpty { null },
                ),
            ).toApiResult { response ->
                val entity = dtoToEntity(response.item) ?: error("Malformed item after patch")
                dao.upsert(entity)
            }
        }

        // Even if the network call fails we persist the optimistic change so the
        // UI stays usable offline; the next sync reconciles the server state.
        if (result is ApiResult.Failure) {
            dao.upsert(
                current.copy(
                    displayName = name,
                    encryptedName = encryptedName,
                    category = nextCategory.name,
                    folderId = nextFolderId,
                    tags = gson.toJson(nextTags),
                    updatedAt = System.currentTimeMillis(),
                    syncState = SyncState.SYNCED,
                ),
            )
        }
        result
    }

    // ------------------------------------------------------------------
    // Trash (soft delete)
    // ------------------------------------------------------------------

    val trash: Flow<List<VaultItem>> =
        dao.observeTrash()
            .map { rows -> rows.mapNotNull(::toDomain) }
            .flowOn(Dispatchers.Default)

    /**
     * Moves an item to the 30-day trash.
     *
     * The local flag is flipped first so the list updates instantly, and the
     * server call follows. A failed server call rolls the flag back rather than
     * leaving the UI showing a deletion that did not happen — the local row is a
     * cache, and a cache that disagrees with the source of truth is worse than a
     * slow delete.
     */
    suspend fun trash(id: String): ApiResult<Unit> = withContext(Dispatchers.IO) {
        dao.markTrashed(id)
        val result = safeApiCall { api.trashItem(bearerProvider(), id).toApiResult { } }
        if (result !is ApiResult.Success) dao.markRestored(id)
        result
    }

    suspend fun restore(id: String): ApiResult<Unit> = withContext(Dispatchers.IO) {
        dao.markRestored(id)
        val result = safeApiCall { api.restoreItem(bearerProvider(), id).toApiResult { } }
        if (result !is ApiResult.Success) dao.markTrashed(id)
        result
    }

    /**
     * Empties the trash for good.
     *
     * Each item goes through [delete], which removes the Telegram messages before
     * the row: a failure mid-way leaves that row trashed and retryable instead of
     * orphaning a multi-gigabyte blob that nothing references.
     */
    suspend fun emptyTrash(): ApiResult<Int> = withContext(Dispatchers.IO) {
        val trashed = dao.getTrashed()
        if (trashed.isEmpty()) return@withContext ApiResult.Success(0)
        // One server round-trip. The per-item `delete` loop this replaced issued a
        // request per row, and each one makes the bridge call Telegram's
        // deleteMessages, so a 200-item trash meant 200 sequential round-trips
        // behind a spinner that only said "Emptying…".
        val result = safeApiCall {
            api.purgeTrash(bearerProvider()).toApiResult { response -> response.purged }
        }
        // `ApiResult.Failure` carries no type parameter, so each branch is widened
        // explicitly rather than relying on the `when` result type.
        if (result is ApiResult.Success) {
            // The server purges every trashed row, so mirror that locally rather
            // than trusting the returned count.
            dao.deleteAllTrashed()
            result
        } else {
            // Keep the rows on failure: a row still holds the only pointer to a
            // blob on Telegram, and dropping it would orphan the file with no way
            // for the user to delete it again.
            result as ApiResult<Int>
        }
    }

    /** True when a live item already holds exactly these bytes. */
    suspend fun isDuplicate(sha256: String, sizeBytes: Long): Boolean =
        withContext(Dispatchers.IO) { dao.findByContentHash(sha256, sizeBytes) != null }

    suspend fun delete(id: String): ApiResult<Unit> = withContext(Dispatchers.IO) {
        val result = safeApiCall { api.deleteItem(bearerProvider(), id).toApiResult { } }
        if (result is ApiResult.Success) {
            dao.deleteById(id)
            dao.deleteCachedBlob(id)
        }
        result
    }

    // ------------------------------------------------------------------
    // Folders (device-local)
    // ------------------------------------------------------------------

    suspend fun createFolder(name: String, accent: Long? = null): VaultFolder =
        withContext(Dispatchers.IO) {
            val folder = FolderEntity(
                id = java.util.UUID.randomUUID().toString(),
                name = name.trim(),
                accent = accent,
                createdAt = System.currentTimeMillis(),
            )
            dao.insertFolder(folder)
            VaultFolder(folder.id, folder.name, folder.accent, folder.createdAt)
        }

    suspend fun renameFolder(id: String, name: String) =
        withContext(Dispatchers.IO) { dao.renameFolder(id, name.trim()) }

    suspend fun deleteFolder(id: String) = withContext(Dispatchers.IO) {
        dao.clearFolderAssignments(id)
        dao.deleteFolder(id)
    }

    // ------------------------------------------------------------------
    // Playlists (device-local)
    // ------------------------------------------------------------------

    suspend fun createPlaylist(name: String): VaultPlaylist = withContext(Dispatchers.IO) {
        val entity = PlaylistEntity(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            createdAt = System.currentTimeMillis(),
        )
        dao.insertPlaylist(entity)
        VaultPlaylist(entity.id, entity.name, entity.createdAt)
    }

    suspend fun renamePlaylist(id: String, name: String) = withContext(Dispatchers.IO) {
        dao.renamePlaylist(id, name.trim())
    }

    suspend fun deletePlaylist(id: String) = withContext(Dispatchers.IO) {
        dao.unassignPlaylistTracks(id)
        dao.deletePlaylist(id)
    }

    /** Adds or removes a track from a playlist. `playlistId = null` removes it. */
    suspend fun assignPlaylist(itemId: String, playlistId: String?) = withContext(Dispatchers.IO) {
        dao.assignPlaylist(itemId, playlistId)
    }

    /** Tracks of one playlist, in insertion order. */
    /**
     * The ordered parts of [item]'s split upload, or just [item] when it was
     * uploaded whole. Throws IllegalStateException when the group is
     * incomplete or inconsistent — downloaders must never silently truncate
     * a split file to whichever parts happen to be cached.
     */
    suspend fun splitGroupOf(item: VaultItem): List<VaultItem> = withContext(Dispatchers.IO) {
        val groupId = item.groupId
        val candidates = if (groupId == null) {
            emptyList()
        } else {
            dao.getByGroupId(groupId).mapNotNull(::toDomain)
        }
        SplitGroups.resolve(item, candidates)
    }

    /** [splitGroupOf] by id, for callers that hold only a Room row id. */
    suspend fun splitGroupForId(itemId: String): List<VaultItem> {
        val entity = dao.getById(itemId)
            ?: throw IllegalStateException("That item is no longer in the vault.")
        val anchor = toDomain(entity)
            ?: throw IllegalStateException("That item is no longer in the vault.")
        return splitGroupOf(anchor)
    }

    suspend fun playlistTracks(playlistId: String): List<VaultItem> = withContext(Dispatchers.IO) {
        dao.getPlaylistTracks(playlistId).mapNotNull(::toDomain)
    }

    /** Distinct artists, for the artist shelf in the Music tab. */
    suspend fun artists(): List<String> = withContext(Dispatchers.IO) { dao.getArtists() }

    /**
     * Destroys the decrypted projection (names, artists, albums) while keeping
     * the ciphertext rows, so unlock does not require a full re-sync.
     */
    suspend fun purgeDecryptedTitles() = withContext(Dispatchers.IO) {
        dao.purgeDecryptedTitles()
        dao.purgeTransferHistoryNames()
        dao.purgeTransferIntentNames()
    }

    // ------------------------------------------------------------------
    // Mapping
    // ------------------------------------------------------------------

    private fun decryptTagsOf(entity: VaultItemEntity): List<String> =
        runCatching { gson.fromJson(entity.tags, Array<String>::class.java)?.toList() ?: emptyList() }
            .getOrDefault(emptyList())

    private fun dtoToEntity(dto: VaultItemDto): VaultItemEntity? {
        val codecRef = codec
        // The metadata blob carries the display name plus, for audio, the tags
        // read on the uploading device. Decrypting it here is what keeps titles
        // and artists off the server entirely.
        val metadata = codecRef?.let { runCatching { it.decryptMetadata(dto.encryptedName) }.getOrNull() }
        val name = metadata?.name
            ?: codecRef?.tryDecryptName(dto.encryptedName)
            ?: "Locked item ${dto.tgMessageId}"
        return VaultItemEntity(
            id = dto.id,
            encryptedName = dto.encryptedName,
            displayName = name,
            category = VaultCategory.fromWire(dto.category).name,
            mimeType = dto.mimeType ?: "application/octet-stream",
            sizeBytes = dto.sizeBytes,
            ivHex = dto.ivHex,
            thumbIvHex = dto.thumbIvHex,
            tgMessageId = dto.tgMessageId,
            thumbMessageId = dto.thumbMessageId,
            folderId = dto.folderId,
            tags = gson.toJson(dto.tags.orEmpty()),
            createdAt = parseTimestamp(dto.createdAt),
            updatedAt = parseTimestamp(dto.updatedAt ?: dto.createdAt),
            syncState = SyncState.SYNCED,
            artist = metadata?.artist,
            album = metadata?.album,
            durationMs = metadata?.durationMs ?: 0L,
            playlistId = metadata?.playlistId,
            partIndex = dto.partIndex,
            totalParts = dto.totalParts,
            groupId = metadata?.groupId,
        )
    }

    private fun toDomain(entity: VaultItemEntity): VaultItem? {
        val category = VaultCategory.fromWire(entity.category)
        return VaultItem(
            id = entity.id,
            displayName = entity.displayName,
            category = category,
            mimeType = entity.mimeType,
            sizeBytes = entity.sizeBytes,
            ivHex = entity.ivHex,
            thumbIvHex = entity.thumbIvHex,
            tgMessageId = entity.tgMessageId,
            thumbMessageId = entity.thumbMessageId,
            folderId = entity.folderId,
            folderName = null,
            tags = decryptTagsOf(entity),
            createdAtEpochMs = entity.createdAt,
            updatedAtEpochMs = entity.updatedAt,
            artist = entity.artist,
            album = entity.album,
            durationMs = entity.durationMs,
            playlistId = entity.playlistId,
            partIndex = entity.partIndex,
            totalParts = entity.totalParts,
            groupId = entity.groupId,
        )
    }

    private fun parseTimestamp(value: String?): Long {
        if (value.isNullOrBlank()) return System.currentTimeMillis()
        return try {
            Instant.parse(value).toEpochMilli()
        } catch (_: DateTimeParseException) {
            System.currentTimeMillis()
        }
    }

    companion object {
        /** At most one Telegram check per this long; each is a round trip through the bridge. */
        private const val RECONCILE_INTERVAL_MS = 120_000L

        /** Server page size for full-snapshot sync (matches the bridge MAX_LIMIT). */
        private const val SYNC_PAGE_SIZE = 500

        /** Combines items with folder names for display. */
        fun itemsWithFolders(items: List<VaultItem>, folders: List<VaultFolder>): List<VaultItem> {
            if (folders.isEmpty()) return items
            val byId = folders.associateBy { it.id }
            return items.map { item ->
                item.folderId?.let { id -> byId[id]?.let { item.copy(folderName = it.name) } } ?: item
            }
        }
    }
}

/**
 * Drains an offset-paginated endpoint: fetches pages until a short page
 * signals the end. Any failure propagates to the caller — partial results
 * must never be applied, because the repository replaces its whole cache
 * with the snapshot (see [VaultRepository.sync]).
 */
internal suspend fun <T> collectPaged(
    pageSize: Int,
    fetchPage: suspend (offset: Int) -> List<T>,
): List<T> {
    val out = ArrayList<T>()
    var offset = 0
    while (true) {
        val page = fetchPage(offset)
        out.addAll(page)
        if (page.size < pageSize) return out
        offset += page.size
    }
}

/**
 * Plans the display-name rebuild after a lock purge: one (id, name) update
 * per row whose ciphertext decrypts to a different, non-empty title.
 * Pure so the policy is JVM-testable without Room.
 */
internal fun planNameRestores(
    rows: List<VaultItemEntity>,
    tryDecryptName: (String) -> String,
): List<Pair<String, String>> =
    rows.mapNotNull { row ->
        val name = tryDecryptName(row.encryptedName)
        if (name.isEmpty() || name == row.encryptedName || name == row.displayName) {
            null
        } else {
            row.id to name
        }
    }

/** Convenience for flows that need both collections. */
fun VaultRepository.combined(): Flow<Pair<List<VaultItem>, List<VaultFolder>>> =
    combine(items, folders) { i, f -> i to f }
