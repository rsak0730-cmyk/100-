package com.aegisvault.app.ui.screens.vault

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.upload.UploadStage
import com.aegisvault.app.core.upload.OutcomeKind
import com.aegisvault.app.core.upload.UploadEngine
import com.aegisvault.app.data.repository.VaultRepository
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.domain.usecase.DeleteOriginalUseCase
import com.aegisvault.app.domain.usecase.ResumeSession
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Vault list state: filtering, searching, sorting, folders, sync and uploads.
 *
 * All heavy work (Room reads, decryption, uploads) runs on IO/Default
 * dispatchers; the UI only sees immutable snapshots.
 */
class VaultViewModel(private val container: AppContainer) : ViewModel() {

    data class Filters(
        val query: String = "",
        val category: VaultCategory? = null,
        val folderId: String? = null,
        val tag: String? = null,
        val sort: Sort = Sort.NEWEST,
        /** Docs/Apps/Other together: the library's "Files" section. */
        val filesOnly: Boolean = false,
    ) {
        enum class Sort { NEWEST, OLDEST, NAME, SIZE }
    }

    data class UploadState(
        val active: Boolean = false,
        val fileName: String = "",
        val fraction: Float = 0f,
        val completed: Int = 0,
        val total: Int = 0,
        val error: String? = null,
        /**
         * Files skipped because they were already in the vault.
         *
         * Kept separate from [error] on purpose: a duplicate is not a failure, and
         * showing it in red alongside real failures would teach the user to ignore
         * both.
         */
        val duplicates: List<String> = emptyList(),
    )

    data class BackupState(val syncing: Boolean = false, val error: String? = null, val lastCount: Int = 0)

    private val repository = container.repository

    private val _filters = MutableStateFlow(Filters())
    val filters: StateFlow<Filters> = _filters.asStateFlow()

    val folders: StateFlow<List<VaultFolder>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val items: StateFlow<List<VaultItem>> = combine(
        repository.items,
        repository.folders,
        _filters,
    ) { items, folders, filters ->
        val withFolders = items.map { item ->
            val folder = folders.firstOrNull { it.id == item.folderId }
            if (folder != null) item.copy(folderName = folder.name) else item
        }
        applyFilters(withFolders, filters)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _upload = MutableStateFlow(UploadState())
    val upload: StateFlow<UploadState> = _upload.asStateFlow()

    private val _backup = MutableStateFlow(BackupState())
    val backup: StateFlow<BackupState> = _backup.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()


    // ------------------------------------------------------------------
    // Filtering
    // ------------------------------------------------------------------

    fun setQuery(query: String) {
        _filters.value = _filters.value.copy(query = query)
    }

    fun setCategory(category: VaultCategory?) {
        _filters.value = _filters.value.copy(category = category, filesOnly = false)
    }

    fun setFilesOnly(filesOnly: Boolean) {
        _filters.value = _filters.value.copy(
            filesOnly = filesOnly,
            category = if (filesOnly) null else _filters.value.category,
        )
    }

    fun setFolder(folderId: String?) {
        _filters.value = _filters.value.copy(folderId = folderId)
    }

    fun setTag(tag: String?) {
        _filters.value = _filters.value.copy(tag = tag)
    }

    fun setSort(sort: Filters.Sort) {
        _filters.value = _filters.value.copy(sort = sort)
    }

    /** Categories that currently have at least one item (for the tab row). */
    fun availableCategories(all: List<VaultItem>): List<VaultCategory> {
        val present = all.map { it.category }.toSet()
        return VaultCategory.entries.filter { it in present }.ifEmpty { VaultCategory.entries }
    }

    private fun applyFilters(items: List<VaultItem>, filters: Filters): List<VaultItem> {
        val query = filters.query.trim().lowercase()
        val filtered = items.asSequence()
            .filter {
                !filters.filesOnly || it.category == VaultCategory.DOCS ||
                    it.category == VaultCategory.APKS || it.category == VaultCategory.OTHER
            }
            .filter { filters.category == null || it.category == filters.category }
            .filter { filters.folderId == null || it.folderId == filters.folderId }
            .filter { filters.tag == null || it.tags.any { tag -> tag.equals(filters.tag, true) } }
            .filter { item ->
                if (query.isEmpty()) {
                    true
                } else {
                    item.displayName.lowercase().contains(query) ||
                        item.extension.contains(query) ||
                        item.tags.any { it.lowercase().contains(query) } ||
                        item.folderName?.lowercase()?.contains(query) == true
                }
            }
            .toList()

        return when (filters.sort) {
            Filters.Sort.NEWEST -> filtered.sortedByDescending { it.createdAtEpochMs }
            Filters.Sort.OLDEST -> filtered.sortedBy { it.createdAtEpochMs }
            Filters.Sort.NAME -> filtered.sortedBy { it.displayName.lowercase() }
            Filters.Sort.SIZE -> filtered.sortedByDescending { it.sizeBytes }
        }
    }

    // ------------------------------------------------------------------
    // Sync / ping
    // ------------------------------------------------------------------

    fun sync(showToast: Boolean = false) {
        // Entry sync and resume sync can overlap; one full-snapshot pass at
        // a time is plenty (each pass is a complete paginated fetch).
        if (_backup.value.syncing) return
        viewModelScope.launch {
            _backup.value = _backup.value.copy(syncing = true, error = null)
            when (val result = repository.sync()) {
                is ApiResult.Success -> {
                    _backup.value = BackupState(syncing = false, lastCount = result.value)
                    if (showToast) _events.trySend("Synced ${result.value} items")
                }

                is ApiResult.Failure -> {
                    _backup.value = _backup.value.copy(syncing = false, error = result.message)
                    if (showToast) _events.trySend(result.message)
                }
            }
        }
    }

    /** Wakes a sleeping Render instance; called right after unlock. */
    fun wakeServer() {
        viewModelScope.launch { repository.ping() }
    }

    // ------------------------------------------------------------------
    // Uploads
    // ------------------------------------------------------------------

    fun uploadUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val keys = container.session.keysOrNull()
        if (keys == null) {
            _events.trySend("Vault is locked")
            return
        }
        // Register EVERY file now, before any work starts, so the Uploads page lists
        // the whole batch immediately with the real file names. They used to appear
        // one at a time as each file's turn came, so a batch of ten looked like one.
        // Retain read access for the whole batch where providers allow it:
        // picker grants are temporary and can lapse while an earlier batch is
        // still uploading ahead of this one in the queue below. Grants that are
        // not persistable (photo picker, most share intents) throw here and are
        // ignored — the upload still runs under the temporary grant while it
        // lasts, and a lapse now surfaces as a per-file failure, not a crash.
        uris.forEach { uri ->
            if (uri.scheme == "content") {
                runCatching {
                    container.appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        }
        val entryIds = uris.mapIndexed { index, uri ->
            container.uploadTracker.begin(displayNameOf(uri) ?: "File ${index + 1} of ${uris.size}")
        }

        // Restart-safe intent: if the process dies before these finish, the
        // next unlock re-queues them from their URIs (see AppContainer.
        // restoreTransfersAfterUnlock). Terminal outcomes retire the rows.
        uris.forEachIndexed { index, uri ->
            uploadUrisByEntry[entryIds[index]] = uri
            container.persistUploadIntent(
                uri,
                _filters.value.folderId,
                displayNameOf(uri).orEmpty(),
            )
        }

        // Keys are copied per request, deliberately: VaultSession.lock()
        // zeroes the session arrays IN PLACE, and a Request holding the live
        // arrays would keep encrypting with a zeroed key if the user locks
        // mid-upload — silently storing garbage. Copies let an in-flight
        // upload finish correctly (the foreground notification stays up);
        // they are released with the requests.
        val items = uris.mapIndexed { index, uri ->
            val resumeSessions = java.util.concurrent.ConcurrentHashMap<String, ResumeSession>()
            UploadEngine.Item(
                entryId = entryIds[index],
                payload = UploadFileUseCase.Request(
                    uri = uri,
                    metasKey = keys.metaKey.copyOf(),
                    aesKey = keys.aesKey.copyOf(),
                    folderId = _filters.value.folderId,
                    // Respect the Settings toggle: stripping is the default, but
                    // a user who wants their camera metadata kept can say so.
                    stripExif = container.settings.stripExif,
                    // Skip a file that is byte-identical to something already in
                    // the vault. The digest is computed over the *plaintext*
                    // before encryption, so this catches a re-pick of the same
                    // photo even though each upload gets a fresh IV. It is local
                    // only: the hash never leaves the device.
                    // Goes through the repository rather than the DAO: the dedupe
                    // rule is a product decision and belongs with the other data
                    // rules, not in a ViewModel.
                    isDuplicate = container.repository::isDuplicate,
                    // Resumable sessions are remembered per request (engine
                    // retry resumes mid-file) and persisted into the intent
                    // (process-death resume on the next unlock).
                    resumeSessions = resumeSessions,
                    onResumeSession = { partKey, session ->
                        resumeSessions[partKey] = session
                        container.updateUploadIntentResume(uri.toString(), partKey, session)
                    },
                ),
            )
        }

        // Execution lives in the app-scope UploadEngine now (bounded adaptive
        // concurrency, pause/cancel/retry, wake-retry). This ViewModel keeps
        // only the batch-level UX: banner state, result toast, and the
        // delete-originals step. Recreating this destination no longer
        // touches running uploads at all.
        _upload.value = UploadState(active = true, total = uris.size)
        var finishedCount = 0
        container.uploadEngine.enqueueBatch(
            items = items,
            onProgress = { _, progress ->
                _upload.value = _upload.value.copy(
                    active = true,
                    fileName = progress.displayName,
                    fraction = progress.fraction,
                    completed = finishedCount,
                    total = uris.size,
                )
            },
            onFileOutcome = { _, outcome, errorMessage ->
                if (outcome != OutcomeKind.FAILED) finishedCount++
                if (outcome == OutcomeKind.FAILED && errorMessage != null) {
                    _upload.value = _upload.value.copy(error = errorMessage)
                }
            },
            onComplete = { summary ->
                // Map tracker ids back to this batch's URIs/names.
                val storedUris = summary.storedEntryIds.mapNotNull { entryId ->
                    entryIds.indexOf(entryId).takeIf { it >= 0 }?.let { uris[it] }
                }
                val duplicateNames = summary.duplicateEntryIds.mapNotNull { entryId ->
                    container.uploadTracker.entries.value
                        .firstOrNull { it.id == entryId }?.name
                }
                _upload.value = _upload.value.copy(
                    active = false,
                    fraction = 1f,
                    completed = uris.size,
                    duplicates = duplicateNames,
                )
                // A skipped duplicate is reported as information, not as an error, and
                // it does not stop the remaining files from uploading.
                val skipped = when (duplicateNames.size) {
                    0 -> ""
                    1 -> " · \"${duplicateNames.first()}\" was already in your vault"
                    else -> " · ${duplicateNames.size} files were already in your vault"
                }
                val cancelledNote = if (summary.cancelledCount > 0) {
                    " · ${summary.cancelledCount} cancelled"
                } else {
                    ""
                }
                when {
                    summary.failedCount > 0 -> _events.trySend(
                        "${summary.failedCount} of ${uris.size} uploads failed: ${summary.lastError.orEmpty()}$skipped$cancelledNote",
                    )
                    storedUris.isNotEmpty() -> _events.trySend(
                        "${storedUris.size} file(s) encrypted and stored$skipped$cancelledNote",
                    )
                    summary.cancelledCount > 0 -> _events.trySend("Uploads cancelled$skipped")
                    else -> _events.trySend("Nothing new to store$skipped$cancelledNote")
                }
                // Only files verifiably in the vault may have their original
                // deleted (the setting previously ran on unverified success
                // paths; the engine only reports stored Uris here).
                if (storedUris.isNotEmpty() && container.settings.deleteOriginalsAfterUpload) {
                    requestOriginalDeletion(storedUris)
                }
            },
        )
    }

    /** Source URIs by tracker entry, so a retry can re-persist its intent. */
    private val uploadUrisByEntry = mutableMapOf<Long, Uri>()

    /** Pause/resume/cancel/retry for one timeline entry (see UploadEngine). */
    fun pauseUpload(entryId: Long) { container.uploadEngine.pause(entryId) }

    fun resumeUpload(entryId: Long) { container.uploadEngine.resume(entryId) }

    fun cancelUpload(entryId: Long) { container.uploadEngine.cancel(entryId) }

    fun retryUpload(entryId: Long) {
        if (container.uploadEngine.retry(entryId)) {
            // The terminal outcome retired the intent; a retry is a new one.
            val uri = uploadUrisByEntry[entryId]
            val name = container.uploadTracker.entries.value.firstOrNull { it.id == entryId }?.name.orEmpty()
            if (uri != null) container.persistUploadIntent(uri, _filters.value.folderId, name)
        }
    }

    /** The file's own name, read cheaply from the provider; null if it will not say. */
    private fun displayNameOf(uri: Uri): String? = runCatching {
        container.appContext.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * Prepares the delete-original step after a confirmed upload.
     *
     * `prepare` touches `MediaStore`, so it stays off the main thread. The
     * result is published on the container rather than on this ViewModel: the
     * Activity is the only thing that can launch an `IntentSender`, and it must
     * be able to receive the request even if this destination has been
     * recreated in the meantime.
     */
    private fun requestOriginalDeletion(uris: List<Uri>) {
        container.appScope.launch {
            try {
                val plan = withContext(Dispatchers.IO) {
                    container.deleteOriginalUseCase.prepare(uris)
                }
                val request = DeleteOriginalUseCase.toRequest(plan)
                if (request == null) {
                    _events.trySend("Uploaded, but the originals could not be removed automatically")
                    return@launch
                }
                container.pendingOriginalDeletion.value = request
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.w("VaultViewModel", "could not prepare original deletion", t)
                _events.trySend("Uploaded, but the originals could not be removed automatically")
            }
        }
    }

    // ------------------------------------------------------------------
    // Item actions
    // ------------------------------------------------------------------

    fun moveToFolder(item: VaultItem, folderId: String?) {
        viewModelScope.launch {
            val change = if (folderId == null) {
                VaultRepository.FolderChange.ToUnsorted
            } else {
                VaultRepository.FolderChange.To(folderId)
            }
            when (val result = repository.patchMetadata(item.id, null, null, change, null)) {
                is ApiResult.Failure -> _events.trySend(result.message)
                is ApiResult.Success -> Unit
            }
        }
    }

    fun updateTags(item: VaultItem, tags: List<String>) {
        viewModelScope.launch {
            when (
                val result = repository.patchMetadata(
                    item.id,
                    null,
                    null,
                    VaultRepository.FolderChange.Unchanged,
                    tags,
                )
            ) {
                is ApiResult.Failure -> _events.trySend(result.message)
                is ApiResult.Success -> Unit
            }
        }
    }

    fun renameItem(item: VaultItem, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            when (
                val result = repository.patchMetadata(
                    item.id,
                    trimmed,
                    null,
                    VaultRepository.FolderChange.Unchanged,
                    null,
                )
            ) {
                is ApiResult.Failure -> _events.trySend(result.message)
                is ApiResult.Success -> Unit
            }
        }
    }

    fun deleteItem(item: VaultItem) {
        viewModelScope.launch {
            when (val result = repository.delete(item.id)) {
                is ApiResult.Success -> _events.trySend("Deleted ${item.displayName}")
                is ApiResult.Failure -> _events.trySend(result.message)
            }
        }
    }

    fun createFolder(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createFolder(name)
            _events.trySend("Folder created")
        }
    }

    fun deleteFolder(folder: VaultFolder) {
        viewModelScope.launch {
            repository.deleteFolder(folder.id)
            if (_filters.value.folderId == folder.id) {
                _filters.value = _filters.value.copy(folderId = null)
            }
            _events.trySend("Folder deleted; its items are now unsorted")
        }
    }

    override fun onCleared() {
        // The upload job is deliberately left running: it belongs to the app scope
        // and is tracked in container.uploadTracker, so it can finish after this
        // screen is gone.
        super.onCleared()
    }

}
