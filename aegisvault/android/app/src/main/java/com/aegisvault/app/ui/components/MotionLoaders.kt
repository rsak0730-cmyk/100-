package com.aegisvault.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme
import kotlin.math.sin

/**
 * Loading states, drawn rather than shipped as assets.
 *
 * All three run on `rememberInfiniteTransition`, which is vsync-driven: on a 120 Hz
 * display they are re-sampled 120 times a second and the motion is genuinely smoother
 * rather than simulated by a CSS-like fixed-duration loop.
 */

/**
 * An arc that sweeps and breathes, like a charging energy ring.
 *
 * Two arcs at different speeds: the bright one leads and the dim one trails behind,
 * which reads as acceleration rather than a uniform spinner. A single rotating arc is
 * what every framework ships; the counter-rotating pair is what makes it feel like a
 * power building up.
 */
@Composable
fun EnergySpinner(
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    strokeWidth: Dp = 2.5.dp,
    color: Color = NeumTheme.colors.accent,
) {
    val transition = rememberInfiniteTransition(label = "energySpinner")
    val lead by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "lead",
    )
    val trail by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1650, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "trail",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.72f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(760, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )

    Canvas(modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2f
        val arcSize = androidx.compose.ui.geometry.Size(
            this.size.width - stroke,
            this.size.height - stroke,
        )
        val topLeft = Offset(inset, inset)

        // trailing arc: long, dim, slow
        drawArc(
            color = color.copy(alpha = 0.22f * pulse),
            startAngle = trail,
            sweepAngle = 210f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        // leading arc: short, bright, fast — flat solid colour, no gradient.
        drawArc(
            color = color,
            startAngle = lead,
            sweepAngle = 96f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/**
 * Three dots that rise and fall out of phase.
 *
 * Phase offset rather than simultaneous bounce: three dots moving together read as a
 * block, three out of phase read as a wave, which is what "alive" looks like.
 */
@Composable
fun PulseDots(
    modifier: Modifier = Modifier,
    dotSize: Dp = 6.dp,
    color: Color = NeumTheme.colors.accent,
) {
    val transition = rememberInfiniteTransition(label = "pulseDots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(dotSize / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val offset = (phase + index * 1.9f)
            val lift = (sin(offset) * 0.5f + 0.5f)
            Canvas(Modifier.size(dotSize)) {
                drawCircle(
                    color = color.copy(alpha = 0.35f + lift * 0.65f),
                    radius = (this.size.minDimension / 2f) * (0.62f + lift * 0.38f),
                    center = Offset(this.size.width / 2f, this.size.height / 2f),
                )
            }
        }
    }
}

/**
 * A flat skeleton placeholder block.
 *
 * Kept under its historical name; the travelling sheen band is gone, so
 * placeholders are static solid container tones that cost no animation.
 */
@Composable
fun SheenBox(
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    base: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(radius))
            .background(base),
    )
}
