package com.aegisvault.app.playback

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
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
    /** Saved resume position for an item id, or 0 when there is none. */
    private val positionProvider: (String) -> Long = { 0L },
    /** Persists the current position so playback can resume where it stopped. */
    private val positionSaver: (String, Long, Long) -> Unit = { _, _, _ -> },
    /**
     * Resolves a track to its ordered split parts (whole file = itself).
     * Wired to the repository by AppContainer; the stream URI carries every
     * part so playback reassembles split files instead of stopping at the
     * end of part 1.
     */
    private val splitGroupOf: suspend (VaultItem) -> List<VaultItem> = { listOf(it) },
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
        val playbackSpeed: Float = 1f,
        /** Sleep-timer preset in minutes (0 = off); playback pauses when it fires. */
        val sleepTimerMinutes: Int = 0,
        /** A-B repeat in-point (ms), or -1 when unset. */
        val loopStartMs: Long = -1L,
        /** A-B repeat out-point (ms), or -1 when unset (idle or A only). */
        val loopEndMs: Long = -1L,
        /**
         * The live queue as the controller sees it.
         *
         * Media3 exposes the timeline only through the `Player` interface, so a
         * queue screen has nothing to observe unless the snapshot carries it.
         * Publishing it here keeps the queue UI a pure function of this state.
         */
        val mediaItems: List<MediaItem> = emptyList(),
    ) {
        val hasTrack: Boolean get() = title.isNotEmpty() || queueSize > 0

        val progress: Float
            get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * The live queue, in playback order.
     *
     * A `MediaItem`'s metadata is not enough to draw a queue row: the id is
     * there, but the duration subtitle and the download sheet key off the domain
     * item. [play] therefore remembers what it was given, and the queue screen
     * joins the controller's media items against this map. Items added one at a
     * time ([playNext]) have no entry, which is why the screen falls back to the
     * media metadata rather than assuming a hit.
     */
    /**
     * Sleep timer: a main-thread handler posting one delayed pause. The
     * controller is process-wide (owned by AppContainer), so a bare Handler
     * outlives screens correctly without leaking an Activity.
     */
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var sleepTimerMinutes: Int = 0

    // A-B repeat points (-1 = unset). The ticker re-seeks to loopStartMs
    // whenever playback crosses loopEndMs; cleared on track change/stop.
    @Volatile
    private var loopStartMs: Long = -1L

    @Volatile
    private var loopEndMs: Long = -1L

    private val loopRunnable = object : Runnable {
        override fun run() {
            val start = loopStartMs
            val end = loopEndMs
            val active = controller
            if (start < 0L || end < 0L || active == null) return
            if (active.currentPosition >= end) {
                active.seekTo(start)
            }
            mainHandler.postDelayed(this, LOOP_POLL_MS)
        }
    }

    private val sleepRunnable = Runnable {
        sleepTimerMinutes = 0
        pause()
        controller?.let { publishState(it) }
    }

    private val _queueItems = MutableStateFlow<Map<String, VaultItem>>(emptyMap())
    val queueItems: StateFlow<Map<String, VaultItem>> = _queueItems.asStateFlow()

    @Volatile
    private var controller: MediaController? = null

    private var connecting: ListenableFuture<MediaController>? = null
    private var pendingQueue: List<MediaItem> = emptyList()
    private var pendingStartIndex: Int = 0
    private var pendingStartPosition: Long = 0L

    private var lastPositionSaveMs = 0L

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publishState(player)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Loop points are positions in the old track; never carry them over.
            if (loopStartMs >= 0L || loopEndMs >= 0L) {
                loopStartMs = -1L
                loopEndMs = -1L
                mainHandler.removeCallbacks(loopRunnable)
            }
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
                        // The service owns the AudioEffects instance; pick up its
                        // reference so the FX sheet drives the same hardware slots
                        // rather than constructing a second chain that would fail
                        // to acquire them.
                        // Pick up the service's effects instance so the FX sheet
                        // drives the same hardware slots. Attachment itself is the
                        // service's job: a MediaController has no audio session id,
                        // and VaultMusicService.onAudioSessionIdChanged is the only
                        // place the real id is known.
                        VaultPlayerHolder.audioEffects?.let { live -> effects = live }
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
        _queueItems.value = emptyMap()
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
        // Resume where this track stopped when the caller did not ask for an
        // explicit start (Continue Listening, Music tab replays).
        val startPos = if (startPositionMs > 0L) {
            startPositionMs
        } else {
            positionProvider(tracks[safeIndex].id)
        }
        _queueItems.value = tracks.associateBy { it.id }

        val active = controller
        if (active == null) {
            pendingQueue = items
            pendingStartIndex = safeIndex
            pendingStartPosition = startPos
            connect()
            return
        }
        active.setMediaItems(items, safeIndex, startPos)
        active.prepare()
        active.playWhenReady = true
    }

    /** Queues a single track after the current one (long-press → Play next). */
    suspend fun playNext(item: VaultItem) {
        val active = controller ?: return
        active.addMediaItem(active.currentMediaItemIndex.coerceAtLeast(0) + 1, toMediaItem(item))
        _queueItems.value = _queueItems.value + (item.id to item)
        active.prepare()
    }

    /** Jumps to a queue position from the queue screen. */
    fun seekToQueueIndex(index: Int) {
        val active = controller ?: return
        if (index !in 0 until active.mediaItemCount) return
        active.seekTo(index, 0L)
        active.play()
    }

    /**
     * Drops one queue entry.
     *
     * Removing the item that is currently playing is refused rather than
     * silently skipped: the transport is bound to the current media item, and
     * removing it would either stop the player or jump to an unrelated track,
     * neither of which is what "remove from queue" means.
     */
    fun removeFromQueue(index: Int): Boolean {
        val active = controller ?: return false
        if (index !in 0 until active.mediaItemCount) return false
        if (index == active.currentMediaItemIndex) return false
        active.removeMediaItem(index)
        publishState(active)
        return true
    }

    /**
     * Moves a queue entry from [from] to [to] (drag-to-reorder).
     *
     * `Player.moveMediaItem` is supported by ExoPlayer and preserves the current
     * item and its playback position, so reordering around the playing track does
     * not interrupt it. Reordering is refused while a track is not the current
     * one only if the indices are out of range — unlike removal, *moving* the
     * current item is harmless: the player tracks it by identity, not index.
     */
    fun moveInQueue(from: Int, to: Int): Boolean {
        val active = controller ?: return false
        val last = active.mediaItemCount - 1
        if (from !in 0..last || to !in 0..last || from == to) return false
        return runCatching {
            active.moveMediaItem(from, to)
            publishState(active)
            true
        }.getOrElse {
            Log.w(TAG, "could not reorder the queue", it)
            false
        }
    }

    /**
     * The effects chain attached to the live session, if any.
     *
     * Held here rather than in the UI so the sheet and the service agree on which
     * `AudioEffect` instances own the hardware slots; a second instance would
     * either fail to acquire or silently take over.
     */
    @Volatile
    var effects: com.aegisvault.app.playback.AudioEffects? = null
        private set

    /**
     * Publishes the effects instance the FX sheet should drive.
     *
     * Deliberately does not call `attach`: the session id lives on the ExoPlayer
     * inside the service, not on the MediaController, and attaching a second time
     * from here would race the service's own listener.
     */
    fun attachEffects(effects: com.aegisvault.app.playback.AudioEffects) {
        this.effects = effects
    }

    /**
     * Applies a speed preset.
     *
     * ExoPlayer preserves pitch when only the speed changes, so Nightcore needs
     * pitch scaled with speed. `setPlaybackParameters` takes both; passing the
     * same value for each is what makes 1.25× sound faster *and* higher, which is
     * the actual Nightcore effect.
     */
    fun setPlaybackSpeed(speed: Float) {
        val active = controller ?: return
        runCatching {
            active.playbackParameters = androidx.media3.common.PlaybackParameters(speed, speed)
        }.onFailure { Log.w(TAG, "could not change playback speed", it) }
    }

    /** Cycles the speed preset chip on the player (0.5x–2x). */
    fun cycleSpeed() {
        val active = controller ?: return
        val speeds = listOf(0.5f, 0.85f, 1f, 1.25f, 1.5f, 2f)
        val current = active.playbackParameters.speed
        val count = speeds.firstOrNull { it > current + 0.01f } ?: speeds.first()
        setPlaybackSpeed(count)
        publishState(active)
    }

    /** Current playback position, for lyric synchronization. */
    val positionMs: Long get() = controller?.currentPosition ?: 0L

    fun togglePlayPause() {
        val active = controller ?: return
        if (active.isPlaying) pause() else active.play()
    }

    fun play() {
        controller?.play()
    }

    fun pause() {
        controller?.let { active ->
            val id = active.currentMediaItem?.mediaId
            val duration = active.duration
            if (id != null && duration > 0L && active.currentPosition > 0L) {
                positionSaver(id, active.currentPosition, duration)
            }
        }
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

    /** Arms (or replaces) the sleep timer; 0 disarms it. Publishes state. */
    fun setSleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepRunnable)
        sleepTimerMinutes = minutes.coerceIn(0, 24 * 60)
        if (sleepTimerMinutes > 0) {
            mainHandler.postDelayed(sleepRunnable, sleepTimerMinutes * 60_000L)
        }
        controller?.let { publishState(it) }
    }

    /** Cycles Off -> 15 -> 30 -> 45 -> 60 -> Off (the Now Playing chip). */
    fun cycleSleepTimer() {
        val presets = listOf(0, 15, 30, 45, 60)
        val next = presets[(presets.indexOf(sleepTimerMinutes) + 1).mod(presets.size)]
        setSleepTimer(next)
    }

    /**
     * Rebuilds the queue around the current track using the metadata the
     * vault already carries: same artist+album first, then same artist,
     * then same album, then everything else — each tier shuffled. The
     * current track keeps playing from its exact position; only the
     * upcoming order changes.
     */
    suspend fun smartQueue() {
        val active = controller ?: return
        val currentId = active.currentMediaItem?.mediaId ?: return
        val current = _queueItems.value[currentId] ?: return
        val pool = _queueItems.value.values.filter { it.id != currentId }
        if (pool.isEmpty()) return
        fun sameArtist(item: VaultItem) =
            !current.artist.isNullOrBlank() &&
                item.artist.equals(current.artist, ignoreCase = true)
        fun sameAlbum(item: VaultItem) =
            !current.album.isNullOrBlank() &&
                item.album.equals(current.album, ignoreCase = true)
        val ranked = pool.filter { sameArtist(it) && sameAlbum(it) }.shuffled() +
            pool.filter { sameArtist(it) && !sameAlbum(it) }.shuffled() +
            pool.filter { !sameArtist(it) && sameAlbum(it) }.shuffled() +
            pool.filter { !sameArtist(it) && !sameAlbum(it) }.shuffled()
        val wasPlaying = active.isPlaying
        val position = active.currentPosition
        active.setMediaItems(
            listOf(current, *ranked.toTypedArray()).map { toMediaItem(it) },
            0,
            position,
        )
        active.prepare()
        active.playWhenReady = wasPlaying
        publishState(active)
    }

    /**
     * One-button A-B repeat: first tap marks A at the playhead, second tap
     * (past A) marks B and starts looping, third tap clears both. Tapping
     * B at/before A restarts arming from the new position.
     */
    fun toggleLoopPoint() {
        val active = controller ?: return
        val now = active.currentPosition
        when {
            loopStartMs < 0L -> {
                loopStartMs = now
                loopEndMs = -1L
            }
            loopEndMs < 0L && now > loopStartMs -> {
                loopEndMs = now
                mainHandler.removeCallbacks(loopRunnable)
                mainHandler.postDelayed(loopRunnable, LOOP_POLL_MS)
            }
            else -> {
                loopStartMs = -1L
                loopEndMs = -1L
                mainHandler.removeCallbacks(loopRunnable)
            }
        }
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
        mainHandler.removeCallbacks(sleepRunnable)
        mainHandler.removeCallbacks(loopRunnable)
        sleepTimerMinutes = 0
        loopStartMs = -1L
        loopEndMs = -1L
        controller?.stop()
        controller?.clearMediaItems()
        _queueItems.value = emptyMap()
        _state.value = State(connected = controller != null)
    }

    private fun publishState(player: Player) {
        // Persist the resume position at most every 5 s: state publishes on
        // player events, and the encrypted-prefs write is not free.
        val mediaId = player.currentMediaItem?.mediaId
        val duration = player.duration.coerceAtLeast(0L)
        if (mediaId != null && duration > 0L && player.currentPosition > 3_000L) {
            val now = System.currentTimeMillis()
            if (now - lastPositionSaveMs > 5_000L) {
                lastPositionSaveMs = now
                positionSaver(mediaId, player.currentPosition, duration)
            }
        }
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
            playbackSpeed = player.playbackParameters.speed,
            sleepTimerMinutes = sleepTimerMinutes,
            loopStartMs = loopStartMs,
            loopEndMs = loopEndMs,
            // `getMediaItemAt` throws for an out-of-range index rather than
            // returning null, and the timeline can change between the count and
            // the read (a removal from the queue screen, a track ending).
            mediaItems = (0 until player.mediaItemCount).mapNotNull { index ->
                runCatching { player.getMediaItemAt(index) }.getOrNull()
            },
        )
    }

    private suspend fun toMediaItem(item: VaultItem): MediaItem {
        val artworkUri = artworkCache.artworkUri(
            thumbMessageId = item.thumbMessageId,
            thumbIvHex = item.thumbIvHex,
            thumbKey = thumbKeyProvider(),
            channelId = item.channelId,
        )
        // Split uploads play as one logical file: the stream URI lists every
        // part in order. An incomplete group throws (fail-closed) rather
        // than silently playing a truncated file.
        val parts = splitGroupOf(item)
        return MediaItem.Builder()
            .setUri(
                EncryptedStreamDataSource.Factory.uriFor(
                    parts.map { it.payloadPart() },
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
        const val LOOP_POLL_MS = 200L
    }
}
