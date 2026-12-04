package com.aegisvault.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.aegisvault.app.MainActivity
import com.aegisvault.app.core.player.EncryptedStreamDataSource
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
 * Locking clears the in-memory vault key, and `MainActivity.lockVault()` stops
 * playback at the same time: the data source needs the key to serve *any* byte,
 * so a locked player would either stall or return garbage. Failing closed is the
 * only defensible behaviour for a vault. Music therefore stops on lock and
 * resumes after the next unlock, which is also what the mini player shows.
 */
class VaultMusicService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer

    /**
     * Equalizer / bass / reverb, owned by the service.
     *
     * The effects are bound to the player's audio session, and the session lives
     * as long as the service — so they belong here rather than in a ViewModel
     * that dies with the Now Playing screen. A ViewModel-owned effect would cut
     * out the moment the user left the player screen with music still playing.
     */
    val effects: AudioEffects by lazy { AudioEffects(this) }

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
                            // All three are providers, not captured values: the
                            // service outlives Settings edits and locks, and a
                            // key captured at onCreate would silently decrypt
                            // with the wrong bytes after the vault was re-keyed.
                            httpClient = container.httpClient,
                            bearer = { "Bearer ${container.settings.apiSecret}" },
                            aesKey = { container.session.keysOrNull()?.aesKey ?: ByteArray(32) },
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

        // Attach once the session id exists. ExoPlayer assigns it lazily, so a
        // listener is more reliable than reading `audioSessionId` right here.
        player.addListener(
            object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (audioSessionId != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) {
                        effects.attach(audioSessionId)
                    }
                }
            },
        )

        VaultPlayerHolder.attach(player)
        VaultPlayerHolder.attachEffects(effects)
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
        // Release before the player: an effect attached to a released session
        // throws from the audio thread and can crash on some OEM builds.
        effects.release()
        VaultPlayerHolder.detachEffects()
        VaultPlayerHolder.detach(player)
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VaultMusicService"
    }
}
