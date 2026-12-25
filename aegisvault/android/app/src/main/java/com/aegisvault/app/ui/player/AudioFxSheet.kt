package com.aegisvault.app.ui.player

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aegisvault.app.playback.AudioEffects
import com.aegisvault.app.ui.components.NeumDivider
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The audio FX drawer: 5-band EQ, bass, and the two speed presets.
 *
 * ## Layout choices
 *
 * Bands are laid out as *vertical* sliders in a row, the way every hardware
 * equalizer and every music app shows them, because that is the mental model
 * users bring. A horizontal list of five sliders reads as five unrelated
 * settings instead of one curve.
 *
 * ## Why the presets are pills and not switches
 *
 * Slowed + Reverb and Nightcore are mutually exclusive *modes*, not independent
 * toggles — enabling both would mean 0.85× and 1.25× at once. Pills render the
 * mutual exclusion directly; two switches would let the user select an impossible
 * state and then wonder why one silently won.
 */
@Composable
fun AudioFxSheet(
    state: AudioEffects.State,
    onToggle: (Boolean) -> Unit,
    onBandChange: (Int, Short) -> Unit,
    onBassChange: (Short) -> Unit,
    onPresetChange: (AudioEffects.Preset) -> Unit,
    onVirtualizerChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.GraphicEq,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Audio effects",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                Text(
                    text = if (state.supported) {
                        "${state.bandCount}-band equalizer"
                    } else {
                        "Not available on this device"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Switch(
                checked = state.enabled,
                onCheckedChange = onToggle,
                enabled = state.supported,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = palette.accent,
                    checkedTrackColor = palette.accentSoft,
                    uncheckedThumbColor = palette.textTertiary,
                    uncheckedTrackColor = palette.highlight,
                ),
            )
        }

        Spacer(Modifier.height(18.dp))

        if (state.supported && state.bandCount > 0) {
            // ---- bands -------------------------------------------------
            NeumSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                elevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp, horizontal = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    state.bandLevels.forEachIndexed { index, level ->
                        EqBand(
                            label = bandLabel(index, state.bandCenterHz),
                            levelMb = level,
                            enabled = state.enabled,
                            onChange = { onBandChange(index, it) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---- bass ------------------------------------------------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Bass boost",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.width(84.dp),
                )
                Slider(
                    value = state.bassStrength / 1000f,
                    onValueChange = { onBassChange((it * 1000).toInt().toShort()) },
                    enabled = state.enabled,
                    colors = SliderDefaults.colors(
                        thumbColor = palette.accent,
                        activeTrackColor = palette.accent,
                        inactiveTrackColor = palette.highlight,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${(state.bassStrength / 10)}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    modifier = Modifier.width(44.dp),
                )
            }

            Spacer(Modifier.height(4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Widener",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.virtualizerOn,
                    onCheckedChange = onVirtualizerChange,
                    enabled = state.enabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.accent,
                        checkedTrackColor = palette.accentSoft,
                        uncheckedThumbColor = palette.textTertiary,
                        uncheckedTrackColor = palette.highlight,
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))
            NeumDivider()
            Spacer(Modifier.height(14.dp))

            // ---- presets ---------------------------------------------
            Text(
                text = "Playback character",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textTertiary,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                AudioEffects.Preset.entries.forEach { preset ->
                    val selected = state.preset == preset
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { onPresetChange(preset) }
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        NeumPill(
                            text = preset.label,
                            color = if (selected) palette.accent else palette.textTertiary,
                        )
                    }
                }
            }
        } else {
            Text(
                text = "The equalizer is not exposed by this device's audio stack. " +
                    "Speed presets still work.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioEffects.Preset.entries.forEach { preset ->
                    val selected = state.preset == preset
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { onPresetChange(preset) }
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        NeumPill(
                            text = preset.label,
                            color = if (selected) palette.accent else palette.textTertiary,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

/**
 * One equalizer band as a vertical fader.
 *
 * A horizontal `Slider` cannot be rotated without either a graphics `rotate`
 * (which breaks touch mapping, because the gesture area stays horizontal) or a
 * custom track. This draws a recessed well and fills it from the mid point, then
 * reads vertical drags directly — so the thumb follows the finger and the centre
 * line means "flat", which is how every hardware graphic EQ reads.
 *
 * Positive and negative gain are drawn from the centre rather than from the
 * bottom, because +0 dB must look like nothing is happening. A fill from the
 * bottom would sit half-full at zero, which is the single most common bug in
 * hand-rolled EQ UIs.
 */
@Composable
private fun EqBand(
    label: String,
    levelMb: Short,
    enabled: Boolean,
    onChange: (Short) -> Unit,
) {
    val palette = NeumTheme.colors
    val range = 1500f
    // Fraction of the fader's half-height, clamped to -1..1.
    val fraction = (levelMb.toFloat() / range).coerceIn(-1f, 1f)
    val density = androidx.compose.ui.platform.LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(0) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(56.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .width(30.dp)
                .height(120.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(palette.highlight)
                .onSizeChanged { trackHeightPx = it.height }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        // Map the pointer to -1..1 with the top = +1, then to
                        // millibels. `position.y` is relative to this Box.
                        val half = (trackHeightPx / 2f).coerceAtLeast(1f)
                        val centred = (half - change.position.y) / half
                        onChange((centred.coerceIn(-1f, 1f) * range).toInt().toShort())
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    // Tap to jump, without needing a drag first.
                    detectTapGestures { offset ->
                        val half = (trackHeightPx / 2f).coerceAtLeast(1f)
                        val centred = (half - offset.y) / half
                        onChange((centred.coerceIn(-1f, 1f) * range).toInt().toShort())
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // The fill grows up from the centre for positive gain, down for
            // negative.
            val fillFraction = kotlin.math.abs(fraction)
            Box(
                modifier = Modifier
                    .align(if (fraction >= 0f) Alignment.BottomCenter else Alignment.TopCenter)
                    .width(30.dp)
                    .height(with(density) { (fillFraction * 60.dp.toPx()).toDp() })
                    .background(if (enabled) palette.accent else palette.textTertiary),
            )
            // The flat line.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.textTertiary.copy(alpha = 0.5f)),
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = if (levelMb >= 0) "+${levelMb / 100}" else "${levelMb / 100}",
            style = MaterialTheme.typography.labelSmall,
            color = if (fraction == 0f) palette.textTertiary else palette.textSecondary,
        )
    }
}

/** Band centre frequency as a short label: 60 Hz, 1k, 16k. */
private fun bandLabel(index: Int, centers: List<Int>): String {
    val hz = centers.getOrNull(index) ?: return "B${index + 1}"
    return when {
        hz >= 1000 -> "${hz / 1000}k"
        else -> "$hz"
    }
}
