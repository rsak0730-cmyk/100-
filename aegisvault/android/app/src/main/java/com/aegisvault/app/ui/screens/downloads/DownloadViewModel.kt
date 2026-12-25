package com.aegisvault.app.ui.screens.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the download jobs.
 *
 * Downloads are independent of any one screen: a batch can be started from the
 * vault grid, the viewer or the now-playing screen, and it should survive a
 * navigation. So this lives in a ViewModel scoped to the activity, keyed per item
 * id, and every screen observes the same map.
 */
class DownloadViewModel(private val container: AppContainer) : ViewModel() {

    /** Per-item download state, keyed by vault item id. */
    sealed interface Status {
        data object Idle : Status
        data class Running(val progress: VaultDownloader.Progress) : Status
        data class Done(val fileName: String, val uri: String) : Status
        data class Failed(val message: String) : Status
    }

    private val _statuses = MutableStateFlow<Map<String, Status>>(emptyMap())
    val statuses: StateFlow<Map<String, Status>> = _statuses.asStateFlow()

    /** Batch-level rollup shown by the vault banner. */
    data class BatchState(
        val active: Boolean = false,
        val completed: Int = 0,
        val total: Int = 0,
        val currentName: String = "",
        val fraction: Float = 0f,
        val megabytesPerSecond: Double = 0.0,
    )

    private val _batch = MutableStateFlow(BatchState())
    val batch: StateFlow<BatchState> = _batch.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    /**
     * The running batch loop.
     *
     * `jobs` is keyed per item and cannot express the loop itself, so a batch
     * needs its own handle: without one, "Download Selected" twice would run two
     * loops writing the same batch banner, and Cancel would leave the loop
     * marching through the remaining items.
     */
    private var batchJob: Job? = null

    /** Starts one download. Re-downloading a finished item re-runs it. */
    fun download(item: VaultItem) {
        val keys = container.session.keysOrNull()
        if (keys == null) {
            _messages.trySend("Unlock the vault first")
            return
        }
        if (jobs[item.id]?.isActive == true) return

        val mime = container.downloader.mimeFor(item.displayName, item.mimeType)
        update(item.id, Status.Running(initialProgress(item)))

        jobs[item.id] = viewModelScope.launch {
            try {
                // Split uploads reassemble here: every part is fetched and
                // decrypted in order into the one plaintext file. An
                // incomplete group throws and lands in Failed below instead
                // of producing a truncated download.
                val parts = container.repository.splitGroupOf(item)
                update(
                    item.id,
                    Status.Running(initialProgress(item, parts.sumOf { it.sizeBytes })),
                )
                val result = container.downloader.downloadParts(
                    parts = parts.map { part ->
                        VaultDownloader.PartRef(part.tgMessageId, part.ivHex, part.sizeBytes)
                    },
                    aesKey = keys.aesKey,
                    fileName = item.displayName,
                    mimeType = mime,
                    bearerProvider = { "Bearer ${container.settings.apiSecret}" },
                    baseUrlProvider = { container.settings.normalizedBaseUrl() },
                    onProgress = { progress ->
                        update(item.id, Status.Running(progress))
                    },
                )
                update(item.id, Status.Done(result.fileName, result.uri.toString()))
                _messages.trySend("Saved ${result.fileName} to Downloads/AegisVault")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                update(item.id, Status.Idle)
                _messages.trySend("Download cancelled")
                throw cancelled
            } catch (t: Throwable) {
                update(item.id, Status.Failed(t.message ?: "Download failed"))
                _messages.trySend("${item.displayName}: ${t.message ?: "download failed"}")
            } finally {
                jobs.remove(item.id)
            }
        }
    }

    /** Downloads several items sequentially; the bridge is single-tenant. */
    fun downloadAll(items: List<VaultItem>) {
        if (items.isEmpty()) return
        if (batchJob?.isActive == true) {
            _messages.trySend("A batch download is already running")
            return
        }
        if (items.size == 1) {
            // A one-item "batch" would render a "1 of 1" banner and suppress the
            // single-file progress readout, so delegate to the normal path.
            download(items.first())
            return
        }
        batchJob = viewModelScope.launch {
            _batch.value = BatchState(active = true, total = items.size)
            var completed = 0
            items.forEachIndexed { index, item ->
                val keys = container.session.keysOrNull()
                if (keys == null) {
                    _messages.trySend("Vault locked — download stopped")
                    _batch.value = BatchState(active = false, completed = completed, total = items.size)
                    return@launch
                }
                update(item.id, Status.Running(initialProgress(item)))
                _batch.value = _batch.value.copy(
                    active = true,
                    completed = completed,
                    total = items.size,
                    currentName = item.displayName,
                    fraction = completed.toFloat() / items.size,
                )
                try {
                    val parts = container.repository.splitGroupOf(item)
                    val result = container.downloader.downloadParts(
                        parts = parts.map { part ->
                            VaultDownloader.PartRef(part.tgMessageId, part.ivHex, part.sizeBytes)
                        },
                        aesKey = keys.aesKey,
                        fileName = item.displayName,
                        mimeType = container.downloader.mimeFor(item.displayName, item.mimeType),
                        bearerProvider = { "Bearer ${container.settings.apiSecret}" },
                        baseUrlProvider = { container.settings.normalizedBaseUrl() },
                        onProgress = { progress ->
                            update(item.id, Status.Running(progress))
                            val inItem = if (progress.totalBytes > 0) {
                                progress.bytesWritten.toFloat() / progress.totalBytes
                            } else {
                                0f
                            }
                            _batch.value = _batch.value.copy(
                                active = true,
                                completed = completed,
                                total = items.size,
                                currentName = item.displayName,
                                fraction = ((completed + inItem) / items.size).coerceIn(0f, 1f),
                                megabytesPerSecond = progress.megabytesPerSecond,
                            )
                        },
                    )
                    // Keep the real MediaStore URI: "Open file" after a batch
                    // download needs it, and an empty string there produced a
                    // button that did nothing.
                    update(item.id, Status.Done(result.fileName, result.uri.toString()))
                    completed++
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    update(item.id, Status.Idle)
                    _batch.value = BatchState(active = false, completed = completed, total = items.size)
                    throw cancelled
                } catch (t: Throwable) {
                    update(item.id, Status.Failed(t.message ?: "Download failed"))
                }
                _batch.value = _batch.value.copy(completed = completed)
            }
            _batch.value = BatchState(active = false, completed = completed, total = items.size)
            _messages.trySend("Downloaded $completed of ${items.size} files")
        }
    }

    fun cancel(itemId: String) {
        jobs[itemId]?.cancel()
        jobs.remove(itemId)
        update(itemId, Status.Idle)
    }

    fun cancelAll() {
        batchJob?.cancel()
        batchJob = null
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _statuses.value = emptyMap()
        _batch.value = BatchState()
    }

    fun clearFinished() {
        _statuses.value = _statuses.value.filterValues { it !is Status.Failed }
            .mapValues { (_, status) -> if (status is Status.Done) status else Status.Idle }
    }

    fun statusOf(itemId: String): Status = _statuses.value[itemId] ?: Status.Idle

    private fun update(itemId: String, status: Status) {
        _statuses.value = _statuses.value.toMutableMap().apply { put(itemId, status) }
    }

    private fun initialProgress(item: VaultItem, totalBytes: Long = item.sizeBytes) =
        VaultDownloader.Progress(
        bytesWritten = 0,
        totalBytes = totalBytes,
        fraction = 0f,
        bytesPerSecond = 0,
        fileName = item.displayName,
    )

    override fun onCleared() {
        batchJob?.cancel()
        batchJob = null
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        super.onCleared()
    }

}
