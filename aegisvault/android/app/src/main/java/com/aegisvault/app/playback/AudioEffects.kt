package com.aegisvault.app.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.util.Log

/**
 * Equalizer, bass boost and the two character presets, applied to the player's
 * audio session.
 *
 * ## Why this wraps `AudioEffect` rather than using ExoPlayer's own DSP
 *
 * Media3 ships no equalizer. The platform `Equalizer`/`BassBoost` effects attach
 * to an audio *session id*, and ExoPlayer's `AudioSink` exposes that id through
 * `ExoPlayer.audioSessionId`. That is the supported integration path and it costs
 * nothing in battery — the effects run in the AudioFlinger mixer, not on the
 * app's main thread.
 *
 * ## Session ids and the lifecycle trap
 *
 * The session id changes whenever the player is recreated, and attaching an effect
 * to a stale id silently does nothing (or throws). Every `apply` therefore checks
 * the current id and re-attaches, and [release] is called from the service's
 * `onDestroy` — an unreleased `AudioEffect` holds a native handle and a hardware
 * effect slot, and the platform only has a handful of those.
 *
 * ## Why "Slowed + Reverb" and "Nightcore" are pitch/tempo, not filters
 *
 * They are defined by speed: Nightcore is the same audio ~1.25× faster and
 * higher, Slowed + Reverb is ~0.85× and lower. `Equalizer` cannot produce either.
 * Playback speed is applied through `ExoPlayer.setPlaybackSpeed` (which preserves
 * pitch by default, so pitch shift needs `PlaybackParameters` with a matched
 * pitch), and the reverb is a `PresetReverb` on the same session.
 */
class AudioEffects(private val context: Context) {

    /** User-visible preset names, in the order the FX sheet shows them. */
    enum class Preset(val label: String, val speed: Float) {
        NORMAL("Normal", 1.0f),
        SLOWED("Slowed + Reverb", 0.85f),
        NIGHTCORE("Nightcore", 1.25f),
    }

    /**
     * The full FX state the UI renders.
     *
     * Band levels are in millibels, which is what `Equalizer` speaks; converting
     * to and from a 0..1 slider happens in the ViewModel so this layer stays
     * unit-honest.
     */
    data class State(
        val enabled: Boolean = false,
        val preset: Preset = Preset.NORMAL,
        val bandLevels: List<Short> = emptyList(),
        val bandCount: Int = 0,
        val bandCenterHz: List<Int> = emptyList(),
        val bassStrength: Short = 0,
        val virtualizerOn: Boolean = false,
        val supported: Boolean = true,
    )

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var reverb: PresetReverb? = null
    private var attachedSession = 0

    private var enabled = false
    private var preset = Preset.NORMAL
    private var userBands: List<Short> = emptyList()
    private var bassStrength: Short = 0
    private var virtualizerOn = false

    /**
     * Attaches the effects to [audioSessionId], replacing any previous attachment.
     *
     * Safe to call repeatedly: it is a no-op when the id has not changed, which
     * is the common case since ExoPlayer keeps one session for its lifetime.
     */
    fun attach(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == attachedSession) return
        release()
        attachedSession = audioSessionId

        runCatching { Equalizer(0, audioSessionId) }
            .onSuccess { eq ->
                equalizer = eq
                // Capture the device's own band count and centres so the UI shows
                // five sliders only if the hardware really has five.
                userBands = runCatching {
                    (0 until eq.numberOfBands.toInt()).map { eq.getBandLevel(it.toShort()) }
                }.getOrDefault(emptyList())
                applyToHardware()
            }
            .onFailure { Log.w(TAG, "equalizer unavailable on this device", it) }

        runCatching { BassBoost(0, audioSessionId) }
            .onSuccess { bassBoost = it; applyToHardware() }
            .onFailure { Log.w(TAG, "bass boost unavailable", it) }

        runCatching { Virtualizer(0, audioSessionId) }
            .onSuccess { virtualizer = it; applyToHardware() }
            .onFailure { Log.w(TAG, "virtualizer unavailable", it) }

        runCatching { PresetReverb(0, audioSessionId) }
            .onSuccess { reverb = it; applyToHardware() }
            .onFailure { Log.w(TAG, "reverb unavailable", it) }
        refreshState()
    }

    /**
     * Observable FX state.
     *
     * A `MutableStateFlow` rather than a getter because the sheet has to react to
     * changes it did not make — attaching a session, a preset that clamps a band,
     * an effect that fails to initialise. Recomputing on every read would also
     * query `Equalizer` from the main thread on every recomposition.
     */
    private val _state = MutableStateFlow(State(supported = false))
    val state: StateFlow<State> = _state.asStateFlow()

    /** Recomputes [state] from the live hardware. Called after every mutation. */
    fun refreshState() {
        _state.value = readHardwareState()
    }

    private fun readHardwareState(): State {
        val eq = equalizer
        val bandCount = eq?.numberOfBands?.toInt() ?: 0
        val centres = if (eq == null) {
            emptyList()
        } else {
            runCatching {
                (0 until bandCount).map { band ->
                    // getCenterFreq returns milliHertz.
                    (eq.getCenterFreq(band.toShort()) / 1000)
                }
            }.getOrDefault(emptyList())
        }
        return State(
            enabled = enabled,
            preset = preset,
            bandLevels = userBands.ifEmpty { List<Short>(bandCount) { 0 } },
            bandCount = bandCount,
            bandCenterHz = centres,
            bassStrength = bassStrength,
            virtualizerOn = virtualizerOn,
            supported = equalizer != null,
        )
    }

    /** Toggles the whole chain, which is what the header switch controls. */
    fun setEnabled(on: Boolean) {
        enabled = on
        applyToHardware()
        refreshState()
    }

    /** Moves one band. Level is clamped to the effect's own reported range. */
    fun setBand(index: Int, levelMb: Short) {
        val eq = equalizer ?: return
        val range = runCatching { eq.bandLevelRange }.getOrNull() ?: return
        val clamped = levelMb.coerceIn(range[0], range[1])
        val mutable = userBands.toMutableList()
        while (mutable.size <= index) mutable.add(0)
        mutable[index] = clamped
        userBands = mutable
        if (enabled) runCatching { eq.setBandLevel(index.toShort(), clamped) }
        refreshState()
    }

    fun setBass(strength: Short) {
        bassStrength = strength.coerceIn(0, 1000)
        if (enabled) runCatching { bassBoost?.setStrength(bassStrength) }
        refreshState()
    }

    fun setVirtualizer(on: Boolean) {
        virtualizerOn = on
        applyToHardware()
        refreshState()
    }

    /**
     * Switches preset.
     *
     * The playback speed is returned rather than applied here: this class has no
     * player reference, and `setPlaybackParameters` belongs to the caller that
     * owns the ExoPlayer instance.
     */
    fun setPreset(next: Preset): Float {
        preset = next
        if (next != Preset.NORMAL) enabled = true
        applyToHardware()
        refreshState()
        return next.speed
    }

    /**
     * Pushes the current state into the hardware effects.
     *
     * Every call is wrapped: `setEnabled(true)` throws on some Xiaomi and Samsung
     * builds when another app holds the session, and an exception escaping here
     * would crash playback rather than merely skipping the effect.
     */
    private fun applyToHardware() {
        val eq = equalizer
        if (eq != null) {
            runCatching {
                eq.enabled = enabled
                if (enabled) {
                    userBands.forEachIndexed { band, level ->
                        runCatching { eq.setBandLevel(band.toShort(), level) }
                    }
                }
            }.onFailure { Log.w(TAG, "could not apply the equalizer", it) }
        }

        runCatching {
            bassBoost?.let {
                it.enabled = enabled && bassStrength > 0
                // `setStrength` normalises against the device's own range, so
                // 0..1000 maps to "off" .. "as loud as this phone allows".
                it.setStrength(bassStrength)
            }
        }.onFailure { Log.w(TAG, "could not apply bass boost", it) }

        runCatching { virtualizer?.setEnabled(enabled && virtualizerOn) }
            .onFailure { Log.w(TAG, "could not apply the virtualizer", it) }

        runCatching {
            reverb?.let {
                it.enabled = enabled && preset == Preset.SLOWED
                it.preset = PresetReverb.PRESET_LARGEHALL.toInt().toShort()
            }
        }.onFailure { Log.w(TAG, "could not apply reverb", it) }
    }

    /** Releases every native effect. Idempotent. */
    fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { virtualizer?.release() }
        runCatching { reverb?.release() }
        equalizer = null
        bassBoost = null
        virtualizer = null
        reverb = null
        attachedSession = 0
    }

    private companion object {
        const val TAG = "AudioEffects"
    }
}
