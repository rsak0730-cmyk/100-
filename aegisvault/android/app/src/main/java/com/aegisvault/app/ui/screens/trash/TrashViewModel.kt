package com.aegisvault.app.ui.screens.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the trash screen.
 *
 * Every mutation goes through [com.aegisvault.app.data.repository.VaultRepository],
 * which updates the Room row first and rolls it back when the server refuses. That
 * matters more here than elsewhere: the trash list is a Room query, so a failed
 * server call without a rollback would show the item as deleted until the next
 * sync, and the user would think a destructive action had succeeded.
 */
class TrashViewModel(private val container: AppContainer) : ViewModel() {

    val items: StateFlow<List<VaultItem>> = container.repository.trash
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun restore(item: VaultItem) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val result = container.repository.restore(item.id)
            _message.value = when (result) {
                is ApiResult.Success -> "Restored \"${item.displayName}\"."
                is ApiResult.Failure -> result.message
            }
            _busy.value = false
        }
    }

    fun deleteForever(item: VaultItem) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val result = container.repository.delete(item.id)
            _message.value = when (result) {
                is ApiResult.Success -> "Deleted permanently."
                is ApiResult.Failure -> result.message
            }
            _busy.value = false
        }
    }

    fun emptyTrash() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val result = container.repository.emptyTrash()
            _message.value = when (result) {
                is ApiResult.Success -> when (val count = result.value) {
                    0 -> "Nothing to delete."
                    1 -> "1 item deleted permanently."
                    else -> "$count items deleted permanently."
                }

                is ApiResult.Failure -> result.message
            }
            _busy.value = false
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
