package com.aegisvault.app.playback

import androidx.media3.common.Player

/**
 * Bridges the playlist UI (which lives in Activities/ViewModels) and the
 * [VaultMusicService] (which owns the `ExoPlayer`).
 *
 * A `MediaSessionService` and an Activity are separate components with no shared
 * ViewModel store, so something process-wide has to publish the player. This
 * object holds the *current* player instance only — it owns nothing, creates
 * nothing, and clears itself when the service is destroyed. Holding a
 * `Player` reference does not leak a Context: `ExoPlayer` is created by the
 * service and released by the service.
 *
 * The UI reads [player] to drive the mini player and the now-playing screen; it
 * must tolerate `null` (music never started this session).
 */
object VaultPlayerHolder {

    @Volatile
    private var current: Player? = null

    /**
     * The live effects chain, published so the FX sheet can drive it.
     *
     * Owned by the service (see `VaultMusicService.effects`); this is a reference,
     * not a second instance. Null until music has started in this process.
     */
    @Volatile
    private var effects: AudioEffects? = null

    val audioEffects: AudioEffects? get() = effects

    fun attachEffects(effects: AudioEffects) {
        this.effects = effects
    }

    fun detachEffects() {
        effects = null
    }

    /** Listener fired whenever the player instance changes (service start/stop). */
    private val listeners = mutableSetOf<(Player?) -> Unit>()

    val player: Player?
        get() = current

    fun attach(player: Player) {
        current = player
        notifyListeners()
    }

    fun detach(player: Player) {
        if (current === player) {
            current = null
            notifyListeners()
        }
    }

    fun addListener(listener: (Player?) -> Unit) {
        listeners += listener
        listener(current)
    }

    fun removeListener(listener: (Player?) -> Unit) {
        listeners -= listener
    }

    private fun notifyListeners() {
        val snapshot = listeners.toList()
        snapshot.forEach { it(current) }
    }
}
