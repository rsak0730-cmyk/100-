package com.aegisvault.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.drawNeumorphicRing

/**
 * The biometric affordance on the unlock screen.
 *
 * Three concentric elements, each doing a job:
 *  - a raised outer disc (the neomorphic "button"),
 *  - an inset groove,
 *  - a sweeping arc that animates only while [pulsing] is true, so the ring
 *    communicates "waiting for your fingerprint" rather than decorating.
 */
@Composable
fun BiometricRing(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 74.dp,
    pulsing: Boolean = false,
) {
    val palette = NeumTheme.colors
    val accent = if (enabled) palette.accent else palette.textTertiary

    val transition = rememberInfiniteTransition(label = "bioRing")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bioSweep",
    )

    NeumCircleButton(
        modifier = modifier,
        diameter = diameter,
        onClick = { if (enabled) onClick() },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (pulsing) {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.minDimension / 2f - 4.dp.toPx()
                    drawNeumorphicRing(
                        palette = palette,
                        center = center,
                        radius = radius,
                        strokeWidth = 2.5.dp.toPx(),
                        progress = sweep,
                        glow = false,
                    )
                }
            }
            Icon(
                imageVector = Icons.Outlined.Fingerprint,
                contentDescription = "Unlock with biometrics",
                tint = accent,
                modifier = Modifier.size(diameter * 0.42f),
            )
        }
    }
}

/**
 * The vault dial on the unlock screen: a sculpted, slowly rotating ring of tick
 * marks around a keyhole. It signals "encrypted vault" without a single word and
 * without an icon font.
 *
 * @param progress 0..1; drives how many ticks are lit.
 */
@Composable
fun VaultDial(
    progress: Float,
    modifier: Modifier = Modifier,
    diameter: Dp = 168.dp,
    busy: Boolean = false,
) {
    val palette = NeumTheme.colors

    val transition = rememberInfiniteTransition(label = "vaultDial")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (busy) 2_400 else 9_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dialRotation",
    )

    Box(modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f
            val stroke = 2.5.dp.toPx()

            // Outer raised bevel.
            drawCircle(
                color = palette.highlight.copy(alpha = if (palette.isLight) 0.95f else 0.55f),
                radius = radius - stroke,
                center = center - Offset(stroke * 0.4f, stroke * 0.4f),
                style = Stroke(width = stroke),
            )
            drawCircle(
                color = palette.shadow.copy(alpha = 0.75f),
                radius = radius - stroke,
                center = center + Offset(stroke * 0.4f, stroke * 0.4f),
                style = Stroke(width = stroke),
            )

            // Inner recessed well.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.shadow.copy(alpha = 0.55f), palette.base),
                    center = center,
                    radius = radius * 0.78f,
                ),
                radius = radius * 0.74f,
                center = center,
            )

            // Tick marks: 48 around the dial, the lit ones track `progress`.
            val ticks = 48
            val litCount = (ticks * progress.coerceIn(0f, 1f)).toInt()
            val tickRadius = radius * 0.63f
            for (index in 0 until ticks) {
                val angle = Math.toRadians((index * (360.0 / ticks)) + rotation)
                val inner = tickRadius - if (index < litCount) 7.dp.toPx() else 4.dp.toPx()
                val outer = tickRadius
                val color = if (index < litCount) palette.accent else palette.textTertiary.copy(alpha = 0.35f)
                drawLine(
                    color = color,
                    start = Offset(
                        center.x + (inner * kotlin.math.cos(angle)).toFloat(),
                        center.y + (inner * kotlin.math.sin(angle)).toFloat(),
                    ),
                    end = Offset(
                        center.x + (outer * kotlin.math.cos(angle)).toFloat(),
                        center.y + (outer * kotlin.math.sin(angle)).toFloat(),
                    ),
                    strokeWidth = 2.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }

            // Keyhole.
            drawCircle(color = palette.accent.copy(alpha = 0.9f), radius = radius * 0.075f, center = center)
            drawRoundRect(
                color = palette.accent.copy(alpha = 0.9f),
                topLeft = Offset(center.x - radius * 0.028f, center.y + radius * 0.04f),
                size = androidx.compose.ui.geometry.Size(radius * 0.056f, radius * 0.16f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius * 0.028f),
            )
        }
    }
}

/** Hairline divider: a shadow slot with a light rim above it. */
@Composable
fun NeumDivider(modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    Canvas(modifier.fillMaxWidth().height(2.dp)) {
        drawLine(
            color = palette.shadow.copy(alpha = 0.55f),
            start = Offset(0f, 1f),
            end = Offset(size.width, 1f),
            strokeWidth = 1.5f,
        )
        drawLine(
            color = palette.highlight.copy(alpha = 0.55f),
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1f,
        )
    }
}
