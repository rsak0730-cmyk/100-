package com.aegisvault.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * The biometric affordance on the unlock screen: a flat circular button with a
 * fingerprint glyph.
 *
 * The previous sweeping neumorphic ring that animated while [pulsing] is gone;
 * [pulsing] is retained for call-site compatibility. The button still communicates
 * availability by colour (accent when enabled, muted otherwise).
 */
@Composable
fun BiometricRing(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 74.dp,
    pulsing: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    NeumCircleButton(
        modifier = modifier,
        diameter = diameter,
        onClick = { if (enabled) onClick() },
    ) {
        Box(
            modifier = Modifier.size(diameter),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Fingerprint,
                contentDescription = "Unlock with biometrics",
                tint = if (enabled) scheme.primary else scheme.onSurfaceVariant,
                modifier = Modifier.size(diameter * 0.42f),
            )
        }
    }
}

/**
 * The vault dial on the unlock screen: a ring of tick marks around a keyhole.
 * It signals "encrypted vault" without a single word and without an icon font.
 *
 * Flat and static now — the old version slowly rotated the ticks and painted a
 * recessed radial well behind them. [busy] is retained for compatibility.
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
    val scheme = MaterialTheme.colorScheme

    Box(modifier.size(diameter)) {
        Canvas(Modifier.size(diameter)) {
            val radius = size.minDimension / 2f
            val stroke = 2.5.dp.toPx()

            // Outer ring.
            drawCircle(
                color = scheme.outlineVariant,
                radius = radius - stroke,
                style = Stroke(width = stroke),
            )

            // Tick marks: 48 around the dial, the lit ones track `progress`.
            val ticks = 48
            val litCount = (ticks * progress.coerceIn(0f, 1f)).toInt()
            val tickRadius = radius * 0.63f
            for (index in 0 until ticks) {
                val angle = Math.toRadians(index * (360.0 / ticks))
                val inner = tickRadius - if (index < litCount) 7.dp.toPx() else 4.dp.toPx()
                val outer = tickRadius
                val color = if (index < litCount) {
                    scheme.primary
                } else {
                    scheme.outlineVariant.copy(alpha = 0.6f)
                }
                drawLine(
                    color = color,
                    start = Offset(
                        center.x + (inner * cos(angle)).toFloat(),
                        center.y + (inner * sin(angle)).toFloat(),
                    ),
                    end = Offset(
                        center.x + (outer * cos(angle)).toFloat(),
                        center.y + (outer * sin(angle)).toFloat(),
                    ),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Keyhole.
            drawCircle(color = scheme.primary, radius = radius * 0.075f, center = center)
            drawRoundRect(
                color = scheme.primary,
                topLeft = Offset(center.x - radius * 0.028f, center.y + radius * 0.04f),
                size = Size(radius * 0.056f, radius * 0.16f),
                cornerRadius = CornerRadius(radius * 0.028f),
            )
        }
    }
}

/** Hairline divider in the outline-variant tone. */
@Composable
fun NeumDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}
