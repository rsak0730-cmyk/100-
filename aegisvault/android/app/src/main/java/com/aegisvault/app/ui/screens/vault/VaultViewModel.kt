package com.aegisvault.app.ui.screens.vault

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.upload.UploadStage
import com.aegisvault.app.data.repository.VaultRepository
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.domain.usecase.DeleteOriginalUseCase
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private var uploadJob: Job? = null

    // ------------------------------------------------------------------
    // Filtering
    // ------------------------------------------------------------------

    fun setQuery(query: String) {
        _filters.value = _filters.value.copy(query = query)
    }

    fun setCategory(category: VaultCategory?) {
        _filters.value = _filters.value.copy(category = category)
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

        // A second pick used to cancel the upload already in flight and silently
        // drop it. Queue behind it instead: the previous batch finishes first.
        val previous = uploadJob
        // Runs in the app scope, not viewModelScope: re-creating the Vault destination
        // (which picking files used to do) cleared this ViewModel and cancelled the
        // upload before it sent a byte.
        uploadJob = container.appScope.launch {
            var currentEntryId: Long? = null
            try {
            previous?.join()
            _upload.value = UploadState(active = true, total = uris.size)
            var failures = 0
            var lastError = ""
            // Only the files that actually made it into the vault may have their
            // original deleted; deleting the source of a failed upload would
            // destroy the only copy.
            val uploaded = mutableListOf<Uri>()
            val duplicates = mutableListOf<String>()
            uris.forEachIndexed { index, uri ->
                // The use case reports the resolved display name through progress;
                // keeping the latest one lets a 409 name the file it skipped
                // without a second content-resolver query.
                var lastName = ""
                val entryId = entryIds[index]
                currentEntryId = entryId
                val request = UploadFileUseCase.Request(
                    uri = uri,
                    metasKey = keys.metaKey,
                    aesKey = keys.aesKey,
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
                )
                val onProgress: (UploadFileUseCase.Progress) -> Unit = { progress ->
                    lastName = progress.displayName
                    container.uploadTracker.progress(
                        id = entryId,
                        name = progress.displayName,
                        stage = when (progress.stage) {
                            UploadFileUseCase.Progress.Stage.PREPARING -> UploadStage.PREPARING
                            UploadFileUseCase.Progress.Stage.FINALISING -> UploadStage.FINALISING
                            else -> UploadStage.UPLOADING
                        },
                        fraction = progress.fraction,
                        detail = progress.partLabel,
                    )
                    _upload.value = _upload.value.copy(
                        active = true,
                        fileName = progress.displayName,
                        fraction = progress.fraction,
                        completed = index,
                        total = uris.size,
                    )
                }
                var result = try {
                    container.uploadUseCase.execute(request, onProgress)
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Log.e("VaultViewModel", "upload threw unexpectedly for $lastName", t)
                    ApiResult.Failure(
                        UploadFileUseCase.describeUploadFailure(t),
                        cause = t,
                    )
                }
                // A sleeping free-tier server refuses the first connection. When the
                // request provably never reached the bridge, wake it and try once
                // more instead of failing the file.
                if (result is ApiResult.Failure && neverReachedServer(result)) {
                    _upload.value = _upload.value.copy(fileName = "Waking the server…")
                    container.uploadTracker.note(entryId, "Server was asleep; waking it and retrying")
                    try {
                        repository.ping()
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        Log.w("VaultViewModel", "wake-up ping failed before retry", t)
                    }
                    kotlinx.coroutines.delay(4_000)
                    result = try {
                        container.uploadUseCase.execute(request, onProgress)
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        Log.e("VaultViewModel", "upload retry threw unexpectedly for $lastName", t)
                        ApiResult.Failure(
                            UploadFileUseCase.describeUploadFailure(t),
                            cause = t,
                        )
                    }
                }
                when (result) {
                    is ApiResult.Success -> {
                        uploaded += uri
                        container.uploadTracker.succeed(entryId)
                        _upload.value = _upload.value.copy(completed = index + 1)
                        try {
                            repository.sync()
                        } catch (t: Throwable) {
                            if (t is kotlinx.coroutines.CancellationException) throw t
                            Log.w("VaultViewModel", "post-upload sync failed; library will refresh later", t)
                        }
                    }

                    is ApiResult.Failure -> {
                        // 409 is the use case's "already in your vault" signal, not
                        // a transport failure. Counting it as a failure would tell
                        // the user something went wrong when nothing did.
                        if (result.status == 409) {
                            container.uploadTracker.duplicate(entryId)
                            duplicates += lastName.ifBlank { "a file" }
                        } else {
                            failures += 1
                            container.uploadTracker.fail(entryId, result.message)
                            lastError = result.message
                            _upload.value = _upload.value.copy(error = result.message)
                        }
                    }
                }
            }
            _upload.value = _upload.value.copy(
                active = false,
                fraction = 1f,
                duplicates = duplicates.toList(),
            )
            // A skipped duplicate is reported as information, not as an error, and
            // it does not stop the remaining files from uploading.
            val skipped = if (duplicates.isEmpty()) {
                ""
            } else if (duplicates.size == 1) {
                " · \"${duplicates.first()}\" was already in your vault"
            } else {
                " · ${duplicates.size} files were already in your vault"
            }
            val stored = uris.size - duplicates.size - failures
            when {
                failures > 0 -> _events.trySend(
                    "$failures of ${uris.size} uploads failed: $lastError$skipped",
                )
                stored > 0 -> _events.trySend("$stored file(s) encrypted and stored$skipped")
                else -> _events.trySend("Nothing new to store$skipped")
            }

            // The setting was previously read by nothing at all. It now runs
            // only for files that are verifiably in the vault.
            if (uploaded.isNotEmpty() && container.settings.deleteOriginalsAfterUpload) {
                requestOriginalDeletion(uploaded)
            }
            } catch (t: Throwable) {
                // Last-resort guard for the batch coroutine: per-file failures are
                // handled inside the loop; anything escaping it must fail the
                // in-flight entry and reset the UI state, never kill the process.
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.e("VaultViewModel", "upload batch failed unexpectedly", t)
                val message = UploadFileUseCase.describeUploadFailure(t)
                val entryId = currentEntryId
                if (entryId != null &&
                    container.uploadTracker.entries.value.firstOrNull { it.id == entryId }?.isActive == true
                ) {
                    container.uploadTracker.fail(entryId, message)
                }
                _events.trySend("Upload failed: $message")
            } finally {
                _upload.value = _upload.value.copy(active = false)
            }
        }
    }

    /** The file's own name, read cheaply from the provider; null if it will not say. */
    private fun displayNameOf(uri: Uri): String? = runCatching {
        container.appContext.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * True only when the failure happened before any byte could have been
     * accepted: no route to the host, or the platform proxy answered 502/503/504
     * while the instance was still starting. Retrying anything else could store
     * the same file twice.
     */
    private fun neverReachedServer(failure: ApiResult.Failure): Boolean {
        val cause = failure.cause
        return cause is java.net.ConnectException ||
            cause is java.net.UnknownHostException ||
            failure.status == 502 || failure.status == 503 || failure.status == 504
    }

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
