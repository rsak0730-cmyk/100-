package com.aegisvault.app.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.neonCyan
import kotlin.math.abs
import kotlin.math.sin

/**
 * Animated waveform bars behind the now-playing album art.
 *
 * This is a *visualisation of activity*, not an analyser: Media3 can expose a
 * real `Visualizer` via an audio session, but on Android 12+ that requires the
 * `RECORD_AUDIO` permission and a privileged audio session, which a vault app
 * should not ask for. Instead each bar is driven by a phase-shifted sine whose
 * amplitude scales with [intensity], which is 0 when paused and 1 when playing
 * — so the animation visibly stops when the music does.
 *
 * @param barCount number of bars; 28 reads as a waveform at typical widths.
 * @param intensity 0..1 amplitude multiplier, usually `if (isPlaying) 1f else 0f`.
 */
@Composable
fun WaveformVisualizer(
    intensity: Float,
    modifier: Modifier = Modifier,
    barCount: Int = 28,
    barWidth: androidx.compose.ui.unit.Dp = 3.dp,
) {
    val palette = NeumTheme.colors
    val transition = rememberInfiniteTransition(label = "waveform")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )

    Canvas(modifier) {
        val step = size.width / barCount
        val maxHeight = size.height
        val amplitude = intensity.coerceIn(0f, 1f)

        for (index in 0 until barCount) {
            // Two overlapping sines per bar give a non-repeating look.
            val t = index.toFloat() / barCount
            val primary = sin(phase + index * 0.55f)
            val secondary = sin(phase * 1.7f + index * 0.31f)
            val combined = (abs(primary) * 0.65f + abs(secondary) * 0.35f)

            // Idle bars keep a small resting height so the row never disappears.
            val heightFraction = (0.12f + combined * 0.88f) * (0.35f + 0.65f * amplitude)
            val barHeight = (maxHeight * heightFraction).coerceAtLeast(2.dp.toPx())
            val x = step * index + step / 2f
            val top = (maxHeight - barHeight) / 2f

            drawLine(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        palette.accent,
                        palette.neonCyan,
                    ),
                    startY = top,
                    endY = top + barHeight,
                ),
                start = Offset(x, top),
                end = Offset(x, top + barHeight),
                strokeWidth = barWidth.toPx(),
                cap = StrokeCap.Round,
            )
        }

        // A faint reflection line makes the bars feel seated in the surface.
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    palette.accent.copy(alpha = 0.06f * amplitude),
                    androidx.compose.ui.graphics.Color.Transparent,
                ),
            ),
            topLeft = Offset(0f, size.height * 0.5f),
            size = Size(size.width, size.height * 0.5f),
        )
    }
}
