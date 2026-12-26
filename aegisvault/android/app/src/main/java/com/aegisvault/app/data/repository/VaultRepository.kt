package com.aegisvault.app.data.repository

import android.util.Log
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
import com.aegisvault.app.domain.model.PayloadFormat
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
        val bearer = bearerProvider()
        try {
            val cursor = settings.syncCursor()
            val applied = if (cursor == null || dao.countItems() == 0) {
                syncFullSnapshot(bearer)
            } else {
                syncIncremental(bearer, cursor.first, cursor.second)
            }
            settings.markSynced(System.currentTimeMillis())
            // Flush offline metadata edits now that the server copy is
            // current. They were kept out of the sync writes above
            // (PENDING_METADATA); a failure here leaves them queued.
            runCatching { flushPendingMetadata() }
            // The list is already on screen; now let the bridge drop anything that was deleted
            // from the Telegram channel, so it disappears here instead of failing on every open.
            reconcileIfDue()
            ApiResult.Success(applied)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (failure: Throwable) {
            ApiResult.Failure(
                message = failure.message ?: "Sync failed",
                cause = failure,
            )
        }
    }

    /**
     * Full-snapshot sync: drains every live+trashed page before writing
     * anything ([VaultDao.replaceSynced] deletes rows absent from the
     * snapshot, so a partial page must never be applied), then seeds the
     * incremental cursor with a small overlap window before the snapshot
     * started — changes that landed mid-snapshot are re-fetched next time
     * and applied idempotently.
     */
    private suspend fun syncFullSnapshot(bearer: String): Int {
        val startedAt = System.currentTimeMillis()
        val live = collectPaged(SYNC_PAGE_SIZE) { offset ->
            pageItems(bearer, offset, trashed = false)
        }
        val trashed = collectPaged(SYNC_PAGE_SIZE) { offset ->
            pageItems(bearer, offset, trashed = true)
        }
        val byId = LinkedHashMap<String, VaultItemEntity>()
        for (dto in live) dtoToEntity(dto)?.let { byId[it.id] = it }
        for (dto in trashed) dtoToEntity(dto)?.let { byId[it.id] = it.copy(isTrashed = true) }
        val rows = byId.values.toList()
        dao.replaceSynced(rows)
        settings.setSyncCursor(startedAt - SYNC_OVERLAP_MS, "")
        return rows.size
    }

    /**
     * Incremental sync over `GET /items/changes`: applies each page
     * atomically (upserts + tombstone deletes, never clobbering pending
     * metadata), and only persists the cursor after the feed is fully
     * drained. A failure mid-drain therefore replays the same entries next
     * sync — `applySyncPage` upserts are idempotent. The stored cursor is
     * rewound by [SYNC_OVERLAP_MS] with an empty id (the server's overlap
     * window) so same-millisecond inserts and small clock skews cannot
     * fall between pages. Bridges predating the feed (404/501) fall back
     * to a full snapshot.
     */
    private suspend fun syncIncremental(bearer: String, afterMs: Long, afterId: String): Int {
        var cursorMs = afterMs
        var cursorId = afterId
        var lastEntryMs: Long? = null
        var applied = 0
        var pages = 0
        while (true) {
            if (++pages > MAX_SYNC_PAGES) {
                throw IOException("Change feed did not terminate after $MAX_SYNC_PAGES pages")
            }
            val response = api.changes(
                bearer = bearer,
                after = Instant.ofEpochMilli(cursorMs).toString(),
                afterId = cursorId,
                limit = SYNC_PAGE_SIZE,
            )
            if (!response.isSuccessful) {
                // 404/501: no change feed. 400: bridges predating the feed
                // route GET /items/changes into GET /items/:id, which rejects
                // "changes" as a non-UUID with 400 — same meaning: this bridge
                // has no feed. The cursor is only an optimisation, so fall
                // back to a full snapshot (complete-or-nothing) instead of
                // failing every sync forever against such a bridge.
                if (response.code() == 404 || response.code() == 501 || response.code() == 400) {
                    settings.clearSyncCursor()
                    return syncFullSnapshot(bearer)
                }
                throw IOException("changes sync failed: HTTP ${response.code()}")
            }
            val body = response.body()
                ?: throw IOException("changes sync returned no body")
            val upserts = body.changes
                .filter { !it.deleted }
                .mapNotNull { dtoToEntity(it.toItemDto()) }
            val deletes = body.changes.filter { it.deleted }.map { it.id }
            if (upserts.isNotEmpty() || deletes.isNotEmpty()) {
                dao.applySyncPage(upserts, deletes)
            }
            applied += body.changes.size
            body.changes.lastOrNull()?.let { last ->
                strictEpochMs(last.changedAt ?: last.updatedAt)?.let { lastEntryMs = it }
            }
            val nextMs = strictEpochMs(body.nextCursor?.updatedAt)
            if (!body.hasMore) {
                if (nextMs != null) {
                    cursorMs = nextMs
                    cursorId = body.nextCursor?.id.orEmpty()
                }
                break
            }
            if (nextMs == null) {
                throw IOException("Change feed reported more results without a cursor")
            }
            cursorMs = nextMs
            cursorId = body.nextCursor?.id.orEmpty()
        }
        // Rewind only from an entry actually applied this sync; an empty
        // drain leaves the stored cursor exactly where it was.
        lastEntryMs?.let { settings.setSyncCursor(it - SYNC_OVERLAP_MS, "") }
        return applied
    }

    /** Strict ISO-8601 parse for cursors: garbage must never become "now". */
    private fun strictEpochMs(value: String?): Long? =
        value?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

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
        val nextTags = tags ?: decryptTagsOf(current)
        val nextCategory = category ?: VaultCategory.fromWire(current.category)
        val nextFolderId = when (folderChange) {
            FolderChange.Unchanged -> current.folderId
            FolderChange.ToUnsorted -> null
            is FolderChange.To -> folderChange.folderId
        }

        // Persist the optimistic edit FIRST, marked PENDING_METADATA: the UI
        // reflects it immediately, incremental sync will not overwrite it
        // with the server's older copy, and if the process dies mid-push the
        // row stays queued for the next sync's flush. (Marking it SYNCED on
        // failure, as the old code did, silently lost offline edits.)
        val optimistic = current.copy(
            displayName = name,
            category = nextCategory.name,
            folderId = nextFolderId,
            tags = gson.toJson(nextTags),
            updatedAt = System.currentTimeMillis(),
            syncState = SyncState.PENDING_METADATA,
        )
        dao.upsert(optimistic)

        when (pushMetadata(optimistic, codecRef)) {
            PushOutcome.SENT -> ApiResult.Success(Unit)
            PushOutcome.REJECTED -> {
                // Server validation said no (400) — retrying can never help.
                // Keep the local edit (it is already applied above) but stop
                // queueing it, and tell the user once, plainly.
                dao.upsert(optimistic.copy(syncState = SyncState.SYNCED))
                ApiResult.Failure(
                    "The server rejected this change (it may be too large to " +
                        "sync). It's kept on this device only and won't appear " +
                        "on other devices.",
                )
            }
            PushOutcome.RETRYABLE -> ApiResult.Failure(
                "Couldn't reach the server — the change is saved on this " +
                    "device and will sync when the connection returns.",
            )
        }
    }

    /**
     * Pushes every locally pending metadata edit to the server, oldest
     * first by list order. Stops at the first retryable failure (offline,
     * locked, 5xx) so a dead connection is not hammered per row; the rest
     * stay pending for the next sync. A validation-rejected edit (400) is
     * accepted locally instead: it will never succeed, and leaving it
     * queued would block every later edit behind it forever (this loop
     * breaks on failure). Called at the end of a successful sync.
     *
     * @return how many edits are no longer pending after this pass
     */
    private suspend fun flushPendingMetadata(): Int {
        if (decoy) return 0
        val codecRef = codec ?: return 0
        val pending = dao.pendingBySyncState(SyncState.PENDING_METADATA)
        var flushed = 0
        for (entity in pending) {
            when (pushMetadata(entity, codecRef)) {
                PushOutcome.SENT -> flushed++
                PushOutcome.REJECTED -> {
                    Log.w(
                        TAG,
                        "metadata edit for ${entity.id} rejected by server (400); " +
                            "keeping local state, dropping from pending queue",
                    )
                    dao.upsert(entity.copy(syncState = SyncState.SYNCED))
                    flushed++
                }
                PushOutcome.RETRYABLE -> break
            }
        }
        return flushed
    }

    private enum class PushOutcome { SENT, REJECTED, RETRYABLE }

    /**
     * Sends one row's current local metadata to the server. On success the
     * server-echoed row replaces the local one (SYNCED again); on failure
     * the local row is left untouched (still PENDING_METADATA), unless the
     * server rejected the edit outright (400 → [PushOutcome.REJECTED]).
     */
    private suspend fun pushMetadata(entity: VaultItemEntity, codecRef: MetadataCodec): PushOutcome {
        val tags = decryptTagsOf(entity)
        val result = safeApiCall {
            api.patchItem(
                bearerProvider(),
                entity.id,
                PatchItemRequest(
                    encryptedName = buildMetadataBlob(codecRef, entity),
                    category = entity.category,
                    folderId = entity.folderId,
                    // Tags travel as the single encrypted `tags:v1:` element,
                    // never plaintext (the old code leaked them in clear).
                    tags = if (tags.isEmpty()) null else listOf(codecRef.encryptTags(tags)),
                ),
            ).toApiResult { response ->
                val fresh = dtoToEntity(response.item) ?: error("Malformed item after patch")
                dao.upsert(fresh)
            }
        }
        return when (result) {
            is ApiResult.Success -> PushOutcome.SENT
            is ApiResult.Failure ->
                if (result.status == 400) PushOutcome.REJECTED else PushOutcome.RETRYABLE
        }
    }

    /**
     * Rebuilds the full metadata blob for [entity]'s current local values.
     *
     * The previous blob is decrypted first so fields this edit does not
     * touch — artist/album/duration/playlist/groupId and the v2 payload
     * linkage — survive the rewrite byte-for-byte in meaning. (The old
     * patch path encrypted a name-only blob, silently discarding all of
     * them.) Any field the old blob cannot supply falls back to the Room
     * columns, which carry the same projections.
     */
    private fun buildMetadataBlob(codecRef: MetadataCodec, entity: VaultItemEntity): String {
        val base = codecRef.decryptMetadata(entity.encryptedName)
        val tags = decryptTagsOf(entity)
        val metadata = MetadataCodec.FileMetadata(
            name = entity.displayName,
            tags = tags,
            folderId = entity.folderId,
            plainSizeBytes = base?.plainSizeBytes?.takeIf { it > 0 }
                ?: entity.totalPlainSizeBytes
                ?: entity.plainSizeBytes
                ?: entity.sizeBytes,
            integrityTagHex = base?.integrityTagHex,
            createdAtEpochMs = base?.createdAtEpochMs?.takeIf { it > 0 } ?: entity.createdAt,
            artist = base?.artist ?: entity.artist,
            album = base?.album ?: entity.album,
            durationMs = base?.durationMs?.takeIf { it > 0 } ?: entity.durationMs,
            playlistId = base?.playlistId ?: entity.playlistId,
            groupId = base?.groupId ?: entity.groupId,
            payloadFormat = base?.payloadFormat ?: entity.payloadFormat,
            segmentPlainSizeBytes = base?.segmentPlainSizeBytes ?: entity.plainSizeBytes,
            segmentPlainOffsetBytes = base?.segmentPlainOffsetBytes,
            totalPlainSizeBytes = base?.totalPlainSizeBytes
                ?: entity.totalPlainSizeBytes
                ?: entity.plainSizeBytes,
        )
        return codecRef.encryptMetadata(metadata)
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
        // Two-step purge (see VaultApi.purgeTrash): a dry run returns the
        // server's authoritative trashed count, then the real call echoes it
        // back as confirmation. The bridge refuses any purge without the
        // matching count, so nothing — local bug or stray script — can empty
        // the trash in one bare call. If the count changed between the two
        // calls (something trashed meanwhile) the bridge refuses and the
        // local rows stay put for a retry.
        val bearer = bearerProvider()
        val preview = safeApiCall {
            api.purgeTrash(bearer, dryRun = 1).toApiResult { response -> response.count }
        }
        if (preview !is ApiResult.Success) return@withContext preview as ApiResult<Int>
        if (preview.value == 0) {
            dao.deleteAllTrashed()
            return@withContext ApiResult.Success(0)
        }
        val result = safeApiCall {
            api.purgeTrash(bearer, confirmCount = preview.value)
                .toApiResult { response -> response.purged }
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

    /**
     * Decrypts the wire tag list into the plaintext list stored locally.
     * A single `tags:v1:` element is the encrypted whole list; anything
     * else is legacy plaintext. Decryption failure yields the metadata
     * tags (the blob carries the same list) rather than the ciphertext.
     */
    private fun plainTagsFromWire(
        wire: List<String>?,
        metadataTags: List<String>?,
        codecRef: MetadataCodec?,
    ): List<String> {
        val list = wire.orEmpty()
        if (list.isEmpty()) return metadataTags.orEmpty()
        val single = list.singleOrNull()
        if (single != null && single.startsWith("tags:")) {
            val decrypted = codecRef?.let {
                runCatching { it.decryptTags(single) }.getOrNull()
            }
            return decrypted ?: metadataTags.orEmpty()
        }
        return list
    }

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
            // Wire tags are either plaintext (very old rows / the legacy
            // patch bug) or one opaque `tags:v1:` element; the local column
            // always stores the decrypted list so toDomain/tags queries see
            // real names ("favorite" included). Metadata tags are the
            // fallback for rows whose wire list is empty.
            tags = gson.toJson(
                plainTagsFromWire(dto.tags, metadata?.tags, codecRef),
            ),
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
            // Authenticated-payload linkage: format + this segment's plain
            // size from the encrypted metadata (null on legacy rows), the
            // channel from the wire row, the content hash for dup probes.
            payloadFormat = metadata?.payloadFormat,
            plainSizeBytes = metadata?.segmentPlainSizeBytes,
            channelId = dto.channelId,
            totalPlainSizeBytes = metadata?.totalPlainSizeBytes
                ?: metadata?.segmentPlainSizeBytes,
            contentSha256 = dto.contentSha256,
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
            payloadFormat = PayloadFormat.fromWire(entity.payloadFormat),
            plainSizeBytes = entity.plainSizeBytes,
            channelId = entity.channelId,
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
        private const val TAG = "VaultRepository"

        /** At most one Telegram check per this long; each is a round trip through the bridge. */
        private const val RECONCILE_INTERVAL_MS = 120_000L

        /** Server page size for full-snapshot sync (matches the bridge MAX_LIMIT). */
        private const val SYNC_PAGE_SIZE = 500

        /** Cursor rewind applied after a drained incremental sync (overlap window). */
        private const val SYNC_OVERLAP_MS = 120_000L

        /** Hard stop for a single incremental drain (10k pages x 500 = 5M entries). */
        private const val MAX_SYNC_PAGES = 10_000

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
