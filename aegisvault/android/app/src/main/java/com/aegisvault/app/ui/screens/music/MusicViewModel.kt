package com.aegisvault.app.ui.screens.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.domain.model.VaultPlaylist
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Music library state plus playlist management.
 *
 * Playback itself is *not* here: it is owned by
 * [com.aegisvault.app.playback.PlaybackController] so it survives this screen.
 * This ViewModel only decides *what* to play and hands the list over.
 */
class MusicViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.repository
    private val playback = container.playback

    val tracks: StateFlow<List<VaultItem>> = repository.tracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlists: StateFlow<List<VaultPlaylist>> = repository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _playlistTracks = MutableStateFlow<List<VaultItem>>(emptyList())
    val playlistTracks: StateFlow<List<VaultItem>> = _playlistTracks.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    /** Loads the tracks of one playlist and starts it from the top. */
    fun playPlaylist(playlistId: String, shuffle: Boolean = false) {
        viewModelScope.launch {
            val items = repository.playlistTracks(playlistId)
            if (items.isEmpty()) {
                _messages.trySend("This playlist is empty")
                return@launch
            }
            val ordered = if (shuffle) items.shuffled() else items
            playback.play(ordered, startIndex = 0)
        }
    }

    /** Starts the whole library at [index]. */
    fun playTrack(index: Int) {
        val items = tracks.value
        if (items.isEmpty()) return
        viewModelScope.launch { playback.play(items, startIndex = index.coerceIn(0, items.lastIndex)) }
    }

    /** Shuffle-all: same list, shuffled, starting at the first shuffled entry. */
    fun shuffleAll() {
        val items = tracks.value
        if (items.isEmpty()) return
        viewModelScope.launch { playback.play(items.shuffled(), startIndex = 0) }
    }

    /**
     * Creates a playlist.
     *
     * @param onCreated receives the new id. The "New playlist" prompt that opens
     *        from the add-to-playlist sheet needs it immediately: the user was
     *        filing a track, so creating the list and then leaving the track
     *        unfiled would be a dead end. The callback fires on the main thread.
     */
    fun createPlaylist(name: String, onCreated: ((String) -> Unit)? = null) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val playlist = repository.createPlaylist(name)
            _messages.trySend("Playlist \"${name.trim()}\" created")
            onCreated?.invoke(playlist.id)
        }
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { repository.renamePlaylist(id, name) }
    }

    fun deletePlaylist(id: String) {
        viewModelScope.launch {
            repository.deletePlaylist(id)
            _messages.trySend("Playlist deleted; its tracks are still in the vault")
        }
    }

    fun addToPlaylist(item: VaultItem, playlistId: String) {
        viewModelScope.launch {
            repository.assignPlaylist(item.id, playlistId)
            _messages.trySend("Added to playlist")
        }
    }

    fun removeFromPlaylist(item: VaultItem) {
        viewModelScope.launch {
            repository.assignPlaylist(item.id, null)
            _playlistTracks.value = _playlistTracks.value.filterNot { it.id == item.id }
        }
    }

    /** Refreshes the cached playlist track list when the screen opens. */
    fun loadPlaylist(playlistId: String) {
        viewModelScope.launch {
            _playlistTracks.value = repository.playlistTracks(playlistId)
        }
    }

}
