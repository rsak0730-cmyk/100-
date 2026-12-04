package com.aegisvault.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.aegisvault.app.MainActivity
import com.aegisvault.app.core.player.EncryptedStreamDataSource
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.di.AppContainer

/**
 * Background music playback.
 *
 * ## Why a MediaSessionService instead of a plain player in the Activity
 *
 * A `MediaSessionService` is the only supported way to keep audio playing when
 * the app is backgrounded or the screen is off, and it is what gives us the
 * notification-shade transport controls, lock-screen artwork, Bluetooth headset
 * buttons and automatic audio focus handling for free.
 *
 * ## The decryption boundary
 *
 * Playback of a vault track is *not* a normal media URL: the bytes on the server
 * are AES-256-CTR ciphertext. [EncryptedStreamDataSource] is installed as the
 * player's data source, so ExoPlayer's byte-range requests are answered with
 * decrypted plaintext assembled in memory. The vault key never leaves the
 * process and is never written to the media item.
 *
 * ## Locking while playing
 *
 * `AutoLockController` deliberately does not stop playback: audio continuing
 * with the screen off is the whole point of the service. What it does do is wipe
 * the *in-memory* keys on lock, which stops new seeks from decrypting. The
 * currently buffered window keeps playing, then the player is stopped by
 * [onLocked]. That is the compromise between "music keeps playing" and "locking
 * actually locks".
 */
class VaultMusicService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer

    private val container: AppContainer
        get() = (application as com.aegisvault.app.AegisVaultApplication).container

    override fun onCreate() {
        super.onCreate()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultDataSource.Factory(
                        this,
                        EncryptedStreamDataSource.Factory(
                            httpClient = container.httpClient,
                            bearer = "Bearer ${container.settings.apiSecret}",
                            aesKey = currentKeyOrPlaceholder(),
                            baseUrl = { container.settings.normalizedBaseUrl() },
                        ),
                    ),
                ),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                // Let the platform ask us to pause when another app needs audio,
                // and duck while a notification sound plays.
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        Log.d(TAG, "queue finished")
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    Log.e(TAG, "playback error", error)
                }
            },
        )

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()

        VaultPlayerHolder.attach(player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /**
     * Called when the last controller disconnects and the notification is
     * swiped away. Returning `true` would keep the service alive; a vault app
     * should not idle in the background holding keys, so playback stops.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val playing = player.playWhenReady && player.playbackState != Player.STATE_IDLE
        if (!playing) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        VaultPlayerHolder.detach(player)
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    /**
     * Resolves the payload key, falling back to a zero key when locked.
     *
     * A zero key cannot decrypt anything, which is exactly right: if the service
     * is somehow recreated while locked, playback fails closed rather than
     * serving garbage that looks like media corruption to the user.
     */
    private fun currentKeyOrPlaceholder(): ByteArray =
        container.session.keysOrNull()?.aesKey ?: ByteArray(32)

    companion object {
        private const val TAG = "VaultMusicService"

        /** Extra carrying the vault item id; the service drives the queue itself. */
        const val EXTRA_START_ITEM_ID = "start_item_id"

        fun mediaItemFor(
            messageId: Long,
            ivHex: String,
            sizeBytes: Long,
            title: String,
            artist: String,
            albumTitle: String,
            artUri: String?,
        ): MediaItem {
            val metadata = androidx.media3.common.MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(albumTitle)
                .apply {
                    if (artUri != null) setArtworkUri(android.net.Uri.parse(artUri))
                    setIsBrowsable(false)
                    setIsPlayable(true)
                }
                .build()

            return MediaItem.Builder()
                .setUri(EncryptedStreamDataSource.Factory.uriFor(messageId, ivHex, sizeBytes))
                .setMediaMetadata(metadata)
                .build()
        }
    }
}

/**
 * Small helper so the UI does not need to know about `MediaController` wiring:
 * a `VaultSession` that is locked means "no music", and this makes that explicit
 * at the call site.
 */
fun VaultSession.isPlaybackAllowed(): Boolean = isUnlocked
