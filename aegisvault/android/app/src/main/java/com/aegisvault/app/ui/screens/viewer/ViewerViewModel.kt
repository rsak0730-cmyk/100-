package com.aegisvault.app.ui.screens.viewer

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads a decrypted picture into memory for the pinch-to-zoom viewer.
 * Videos are handled directly by ExoPlayer + EncryptedStreamDataSource, so this
 * ViewModel only deals with images.
 */
class ViewerViewModel(private val container: AppContainer) : ViewModel() {

    sealed interface State {
        data object Idle : State
        data object Loading : State
        data class Ready(val bitmap: Bitmap, val bytes: Int) : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val session: VaultSession = container.session

    fun load(item: VaultItem) {
        if (item.category != com.aegisvault.app.domain.model.VaultCategory.PHOTOS) {
            _state.value = State.Error("This file type has no image preview")
            return
        }
        val keys = session.keysOrNull()
        if (keys == null) {
            _state.value = State.Error("Vault is locked")
            return
        }
        _state.value = State.Loading
        viewModelScope.launch { loadInternal(item, keys.aesKey) }
    }

    private suspend fun loadInternal(item: VaultItem, aesKey: ByteArray) {
        val result = withContext(Dispatchers.IO) {
            container.imageLoader.load(
                messageId = item.tgMessageId,
                ivHex = item.ivHex,
                sizeBytes = item.sizeBytes,
                aesKey = aesKey,
            )
        }
        _state.value = result.fold(
            onSuccess = { State.Ready(it.bitmap, it.bytes) },
            onFailure = { State.Error(it.message ?: "Could not decrypt this image") },
        )
    }

    fun clear() {
        val current = _state.value
        if (current is State.Ready && !current.bitmap.isRecycled) current.bitmap.recycle()
        _state.value = State.Idle
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }
}
