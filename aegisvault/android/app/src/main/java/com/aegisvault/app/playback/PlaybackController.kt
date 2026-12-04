package com.aegisvault.app.playback

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aegisvault.app.core.player.EncryptedStreamDataSource
import com.aegisvault.app.domain.model.VaultItem
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The single place the UI talks to the music service.
 *
 * Connecting to a `MediaSessionService` is asynchronous and the controller can
 * be revoked (e.g. the task is swiped away), so this class:
 *
 *  - connects lazily on first use and reconnects if the controller dies,
 *  - mirrors the transport state into a [StateFlow] so Compose can observe it
 *    without a listener dance in every composable,
 *  - builds the encrypted media queue from [VaultItem]s.
 *
 * It is owned by [com.aegisvault.app.di.AppContainer], i.e. one instance per
 * process, which is required for the mini player and the full player to agree.
 */
class PlaybackController(
    private val context: Context,
    private val artworkCache: ArtworkCache,
    private val thumbKeyProvider: () -> ByteArray?,
) {

    /** Everything the mini player and now-playing screen need to render. */
    data class State(
        val connected: Boolean = false,
        val isPlaying: Boolean = false,
        val isBuffering: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val artworkUri: String? = null,
        val hasNext: Boolean = false,
        val hasPrevious: Boolean = false,
        val shuffle: Boolean = false,
        val repeatMode: Int = Player.REPEAT_MODE_OFF,
        val queueSize: Int = 0,
        val currentIndex: Int = 0,
        /** `VaultItem.id` of the track on the deck, so lists can highlight it. */
        val currentMediaId: String? = null,
    ) {
        val hasTrack: Boolean get() = title.isNotEmpty() || queueSize > 0

        val progress: Float
            get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var controller: MediaController? = null

    private var connecting: ListenableFuture<MediaController>? = null
    private var pendingQueue: List<MediaItem> = emptyList()
    private var pendingStartIndex: Int = 0
    private var pendingStartPosition: Long = 0L

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publishState(player)
        }
    }

    /** Connects once; safe to call from every screen's `onStart`. */
    fun connect() {
        if (controller != null || connecting != null) return
        val token = SessionToken(context, ComponentName(context, VaultMusicService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        connecting = future
        future.addListener(
            {
                runCatching { future.get() }
                    .onSuccess { built ->
                        controller = built
                        built.addListener(listener)
                        // A queue requested before the session was ready (e.g. the
                        // user tapped a track during a cold start) is applied now.
                        if (pendingQueue.isNotEmpty()) {
                            built.setMediaItems(pendingQueue, pendingStartIndex, pendingStartPosition)
                            built.prepare()
                            built.playWhenReady = true
                            pendingQueue = emptyList()
                        }
                        publishState(built)
                    }
                    .onFailure { Log.e(TAG, "could not connect to the music service", it) }
                connecting = null
            },
            MoreExecutors.directExecutor(),
        )
    }

    fun release() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
        _state.value = State()
    }

    /**
     * Replaces the queue with [tracks] and starts at [startIndex].
     *
     * Media items are built from the ciphertext URI plus *display* metadata; the
     * AES key stays in the service, never in the `MediaItem`.
     */
    suspend fun play(
        tracks: List<VaultItem>,
        startIndex: Int,
        startPositionMs: Long = 0L,
    ) {
        if (tracks.isEmpty()) return
        // Artwork must exist on disk before the media item references it, so the
        // notification can render on the first frame instead of flashing empty.
        val items = tracks.map { toMediaItem(it) }
        val safeIndex = startIndex.coerceIn(0, items.lastIndex)

        val active = controller
        if (active == null) {
            pendingQueue = items
            pendingStartIndex = safeIndex
            pendingStartPosition = startPositionMs
            connect()
            return
        }
        active.setMediaItems(items, safeIndex, startPositionMs)
        active.prepare()
        active.playWhenReady = true
    }

    /** Queues a single track after the current one (long-press → Play next). */
    suspend fun playNext(item: VaultItem) {
        val active = controller ?: return
        active.addMediaItem(active.currentMediaItemIndex.coerceAtLeast(0) + 1, toMediaItem(item))
        active.prepare()
    }

    fun togglePlayPause() {
        val active = controller ?: return
        if (active.isPlaying) active.pause() else active.play()
    }

    fun play() {
        controller?.play()
    }

    fun pause() {
        controller?.pause()
    }

    fun next() {
        controller?.seekToNextMediaItem()
    }

    /** Restarts the track when more than 3 s in, matching platform behaviour. */
    fun previous() {
        val active = controller ?: return
        if (active.currentPosition > 3_000L) {
            active.seekTo(0)
        } else {
            active.seekToPreviousMediaItem()
        }
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun seekToFraction(fraction: Float) {
        val active = controller ?: return
        val duration = active.duration
        if (duration > 0L) active.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
    }

    fun toggleShuffle() {
        val active = controller ?: return
        active.shuffleModeEnabled = !active.shuffleModeEnabled
        publishState(active)
    }

    fun cycleRepeat() {
        val active = controller ?: return
        active.repeatMode = when (active.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        publishState(active)
    }

    /** Used by the auto-lock path: stop audio when the vault locks. */
    fun stop() {
        controller?.stop()
        controller?.clearMediaItems()
        _state.value = State(connected = controller != null)
    }

    private fun publishState(player: Player) {
        val metadata = player.currentMediaItem?.mediaMetadata
        _state.value = State(
            connected = true,
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L),
            title = metadata?.title?.toString().orEmpty(),
            artist = metadata?.artist?.toString().orEmpty(),
            album = metadata?.albumTitle?.toString().orEmpty(),
            artworkUri = metadata?.artworkUri?.toString(),
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem() || player.currentPosition > 3_000L,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            queueSize = player.mediaItemCount,
            currentIndex = player.currentMediaItemIndex.coerceAtLeast(0),
            currentMediaId = player.currentMediaItem?.mediaId,
        )
    }

    private suspend fun toMediaItem(item: VaultItem): MediaItem {
        val artworkUri = artworkCache.artworkUri(
            thumbMessageId = item.thumbMessageId,
            thumbIvHex = item.thumbIvHex,
            thumbKey = thumbKeyProvider(),
        )
        return MediaItem.Builder()
            .setUri(
                EncryptedStreamDataSource.Factory.uriFor(
                    messageId = item.tgMessageId,
                    ivHex = item.ivHex,
                    sizeBytes = item.sizeBytes,
                ),
            )
            .setMediaId(item.id)
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(item.displayName)
                    .setArtist(item.artist ?: "Unknown artist")
                    .setAlbumTitle(item.album.orEmpty())
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .apply { artworkUri?.let { setArtworkUri(it) } }
                    .build(),
            )
            .build()
    }

    private companion object {
        const val TAG = "PlaybackController"
    }
}
