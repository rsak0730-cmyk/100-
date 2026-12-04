package com.aegisvault.app.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.neonCyan

/**
 * The transport row: shuffle, previous, play/pause, next, repeat.
 *
 * Play/pause is deliberately larger and raised further than its neighbours —
 * that size hierarchy is what lets the eye find it without reading icons.
 */
@Composable
fun TransportControls(
    isPlaying: Boolean,
    shuffle: Boolean,
    repeatMode: Int,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeumCircleButton(diameter = 46.dp, onClick = onShuffle) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Shuffle,
                    contentDescription = "Shuffle",
                    tint = if (shuffle) palette.accent else palette.textTertiary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        NeumCircleButton(diameter = 54.dp, onClick = onPrevious) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.SkipPrevious,
                    contentDescription = "Previous",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        NeumCircleButton(diameter = 78.dp, onClick = onPlayPause) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = palette.accent,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        NeumCircleButton(diameter = 54.dp, onClick = onNext) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.SkipNext,
                    contentDescription = "Next",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        NeumCircleButton(diameter = 46.dp, onClick = onRepeat) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (repeatMode == 1) Icons.Outlined.RepeatOne else Icons.Outlined.Repeat,
                    contentDescription = "Repeat",
                    tint = if (repeatMode != 0) palette.accent else palette.textTertiary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

/**
 * The seek bar.
 *
 * Drawn by hand rather than with Material `Slider` for two reasons: a Material
 * slider carries its own thumb shadow that fights the neomorphic groove, and we
 * need the groove itself to be *inset*. Drag and tap both map to a fraction so
 * tapping anywhere seeks immediately — which is what people expect from a music
 * player, and what a default Slider does not do on a track without a thumb.
 */
@Composable
fun NeumSeekBar(
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    var widthPx by remember { mutableStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (widthPx > 0f) onSeek((offset.x / widthPx).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (widthPx > 0f) onSeek((offset.x / widthPx).coerceIn(0f, 1f))
                    },
                ) { change, _ ->
                    if (widthPx > 0f) onSeek((change.position.x / widthPx).coerceIn(0f, 1f))
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        ) {
            widthPx = size.width
            val trackHeight = 7.dp.toPx()
            val top = (size.height - trackHeight) / 2f
            val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

            // Inset groove: dark on top, light rim underneath.
            drawRoundRect(
                color = palette.shadow.copy(alpha = 0.85f),
                topLeft = Offset(0f, top),
                size = Size(size.width, trackHeight),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = palette.highlight.copy(alpha = 0.45f),
                topLeft = Offset(0f, top + 1.5f),
                size = Size(size.width, trackHeight - 1.5f),
                cornerRadius = corner,
            )

            val filled = (size.width * progress.coerceIn(0f, 1f))
            if (filled > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(palette.accent, palette.neonCyan),
                        startX = 0f,
                        endX = maxOf(filled, 1f),
                    ),
                    topLeft = Offset(0f, top),
                    size = Size(filled, trackHeight),
                    cornerRadius = corner,
                )
                // Outer glow on the thumb end.
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.accentGlow, Color.Transparent),
                        center = Offset(filled, size.height / 2f),
                        radius = 18.dp.toPx(),
                    ),
                    radius = 18.dp.toPx(),
                    center = Offset(filled, size.height / 2f),
                )
                drawCircle(
                    // A 14dp solid disc: fill role, so the vivid hue. Its shape and
                    // position already say "thumb" without hue carrying meaning.
                    color = palette.accentFill,
                    radius = 7.dp.toPx(),
                    center = Offset(filled, size.height / 2f),
                )
                drawCircle(
                    color = lerp(palette.accent, Color.White, 0.45f),
                    radius = 3.dp.toPx(),
                    center = Offset(filled - 1.dp.toPx(), size.height / 2f - 1.dp.toPx()),
                )
            }
        }
    }
}

/** `1:23 / 4:07` under the seek bar. */
@Composable
fun TrackTimes(positionMs: Long, durationMs: Long, modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = VaultItem.formatDuration(positionMs).ifEmpty { "0:00" },
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = VaultItem.formatDuration(durationMs).ifEmpty { "--:--" },
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
    Spacer(Modifier.height(2.dp))
}

/**
 * The album art frame.
 *
 * A photograph on a neomorphic page needs to *look mounted*: recessed well,
 * then the art, then a raised lip. The three layers are what stop it reading
 * like a sticker pasted on top.
 */
@Composable
fun AlbumArtFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    com.aegisvault.app.ui.components.NeumSurface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        elevation = 14.dp,
        sheen = true,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            com.aegisvault.app.ui.components.NeumInset(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(0.dp),
                shape = RoundedCornerShape(18.dp),
                elevation = 8.dp,
            ) {
                content()
            }
        }
    }
}

/** Small helper: icon that reads as a dim slash when disabled. */
@Composable
fun DimIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    size: Int = 20,
) {
    val palette = NeumTheme.colors
    Icon(
        imageVector = icon,
        contentDescription = description,
        tint = if (enabled) palette.textSecondary else palette.textTertiary.copy(alpha = 0.4f),
        modifier = modifier.size(size.dp),
    )
}
