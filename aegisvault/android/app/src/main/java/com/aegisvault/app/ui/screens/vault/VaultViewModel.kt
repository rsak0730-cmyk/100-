package com.aegisvault.app.ui.screens.vault

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.network.ApiResult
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
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            _upload.value = UploadState(active = true, total = uris.size)
            var failures = 0
            // Only the files that actually made it into the vault may have their
            // original deleted; deleting the source of a failed upload would
            // destroy the only copy.
            val uploaded = mutableListOf<Uri>()
            uris.forEachIndexed { index, uri ->
                val request = UploadFileUseCase.Request(
                    uri = uri,
                    metasKey = keys.metaKey,
                    aesKey = keys.aesKey,
                    folderId = _filters.value.folderId,
                    // Respect the Settings toggle: stripping is the default, but
                    // a user who wants their camera metadata kept can say so.
                    stripExif = container.settings.stripExif,
                )
                val result = container.uploadUseCase.execute(request) { progress ->
                    _upload.value = _upload.value.copy(
                        active = true,
                        fileName = progress.displayName,
                        fraction = progress.fraction,
                        completed = index,
                        total = uris.size,
                    )
                }
                when (result) {
                    is ApiResult.Success -> {
                        uploaded += uri
                        _upload.value = _upload.value.copy(completed = index + 1)
                        repository.sync()
                    }

                    is ApiResult.Failure -> {
                        failures += 1
                        _upload.value = _upload.value.copy(error = result.message)
                    }
                }
            }
            _upload.value = _upload.value.copy(active = false, fraction = 1f)
            if (failures > 0) _events.trySend("$failures of ${uris.size} uploads failed")
            else _events.trySend("${uris.size} file(s) encrypted and stored")

            // The setting was previously read by nothing at all. It now runs
            // only for files that are verifiably in the vault.
            if (uploaded.isNotEmpty() && container.settings.deleteOriginalsAfterUpload) {
                requestOriginalDeletion(uploaded)
            }
        }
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
        viewModelScope.launch {
            val plan = withContext(Dispatchers.IO) {
                container.deleteOriginalUseCase.prepare(uris)
            }
            val request = DeleteOriginalUseCase.toRequest(plan)
            if (request == null) {
                _events.trySend("Uploaded, but the originals could not be removed automatically")
                return@launch
            }
            container.pendingOriginalDeletion.value = request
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
        uploadJob?.cancel()
        super.onCleared()
    }

}
