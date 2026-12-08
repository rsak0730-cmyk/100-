package com.aegisvault.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * A moving highlight for placeholder shapes.
 *
 * One infinite transition per call site; the brush is cheap to build and the
 * sweep is just an offset, so a screenful of skeleton cards costs a single
 * animated float each.
 */
@Composable
fun rememberShimmerBrush(): Brush {
    val palette = NeumTheme.colors
    val transition = rememberInfiniteTransition(label = "shimmer")
    val sweep by transition.animateFloat(
        initialValue = -500f,
        targetValue = 1300f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer-sweep",
    )
    val colors = if (palette.shimmer.size >= 2) {
        palette.shimmer
    } else {
        listOf(palette.surface, palette.accentSoft, palette.surface)
    }
    return Brush.linearGradient(
        colors = colors,
        start = Offset(sweep, 0f),
        end = Offset(sweep + 500f, 260f),
    )
}

/** A rounded placeholder block with the shimmer sweep. */
@Composable
fun ShimmerBlock(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
) {
    val brush = rememberShimmerBrush()
    Box(modifier = modifier.clip(shape).background(brush))
}

/**
 * Placeholder cards shown while the first sync is still running, so a slow
 * server wake-up reads as "loading" and not as an empty vault.
 */
@Composable
fun SkeletonGrid(modifier: Modifier = Modifier, rows: Int = 3) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(2) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ShimmerBlock(
                            modifier = Modifier.fillMaxWidth().height(110.dp),
                            shape = RoundedCornerShape(18.dp),
                        )
                        ShimmerBlock(modifier = Modifier.fillMaxWidth(0.7f).height(12.dp))
                        ShimmerBlock(modifier = Modifier.fillMaxWidth(0.4f).height(10.dp))
                    }
                }
            }
        }
    }
}

/** Three dots that rise and fall in turn: for "working…" beside a label. */
@Composable
fun LoadingDots(
    modifier: Modifier = Modifier,
    color: Color = NeumTheme.colors.accent,
    dotSize: Dp = 6.dp,
) {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val scale by transition.animateFloat(
                initialValue = 0.5f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 450, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(index * 150),
                ),
                label = "dot-$index",
            )
            Box(
                Modifier
                    .size(dotSize)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}
