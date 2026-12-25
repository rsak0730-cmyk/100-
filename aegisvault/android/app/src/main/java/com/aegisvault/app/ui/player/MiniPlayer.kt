package com.aegisvault.app.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The persistent bar that floats above the bottom navigation.
 *
 * It only exists while a track is loaded, so it must not consume vertical space
 * or draw a shadow when idle — [PlaybackController.State.hasTrack] is the gate,
 * and the caller (`MainActivity`'s scaffold) decides whether to compose it at
 * all.
 *
 * The whole bar is one tap target that opens the full player; the play/pause and
 * next buttons are *inside* it and swallow their own taps, which is why they use
 * their own `NeumCircleButton` rather than a shared click modifier on the row.
 */
@Composable
fun MiniPlayer(
    state: PlaybackControllerState,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    onPrevious: () -> Unit = {},
) {
    val palette = NeumTheme.colors

    NeumSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            // Swipe gestures: left = next, right = previous, up = expand.
            // Taps still work — drags only claim the gesture past touch slop.
            .pointerInput(onNext, onPrevious, onExpand) {
                var totalX = 0f
                var totalY = 0f
                detectDragGestures(
                    onDragEnd = {
                        val x = totalX
                        val y = totalY
                        totalX = 0f
                        totalY = 0f
                        when {
                            y < -80.dp.toPx() && kotlin.math.abs(y) > kotlin.math.abs(x) -> onExpand()
                            x < -60.dp.toPx() -> onNext()
                            x > 60.dp.toPx() -> onPrevious()
                        }
                    },
                    onDragCancel = {
                        totalX = 0f
                        totalY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        totalX += dragAmount.x
                        totalY += dragAmount.y
                        change.consume()
                    },
                )
            },
        shape = RoundedCornerShape(20.dp),
        elevation = 12.dp,
        backgroundColor = palette.surface,
        onClick = onExpand,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Tiny cover well.
                NeumInset(
                    modifier = Modifier.size(42.dp),
                    shape = RoundedCornerShape(11.dp),
                    elevation = 4.dp,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Audiotrack,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(Modifier.width(11.dp))

                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.title.ifBlank { "Nothing playing" },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.artist.ifBlank { "AegisVault" },
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.width(6.dp))

                NeumSurface(
                    modifier = Modifier.size(38.dp),
                    shape = RoundedCornerShape(19.dp),
                    elevation = 6.dp,
                    onClick = onPlayPause,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            tint = palette.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(Modifier.width(6.dp))

                NeumSurface(
                    modifier = Modifier.size(38.dp),
                    shape = RoundedCornerShape(19.dp),
                    elevation = 6.dp,
                    backgroundColor = palette.base,
                    onClick = onNext,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.SkipNext,
                            contentDescription = "Next",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Progress hairline pinned to the bottom edge of the bar.
            MiniProgressBar(
                progress = state.progress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }
    }
}

@Composable
private fun MiniProgressBar(progress: Float, modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier) {
        drawRect(color = track)
        val filled = size.width * progress.coerceIn(0f, 1f)
        if (filled > 0f) {
            drawRect(
                color = palette.accentFill,
                size = androidx.compose.ui.geometry.Size(filled, size.height),
            )
            drawCircle(
                color = palette.accentFill,
                radius = 2.dp.toPx(),
                center = Offset(filled, size.height / 2f),
            )
        }
    }
}

/**
 * Structural alias so the UI layer does not have to import the controller's
 * nested type in every signature. Keeps `MiniPlayer` readable and lets the
 * controller's `State` evolve without touching call sites.
 */
typealias PlaybackControllerState = com.aegisvault.app.playback.PlaybackController.State

/** Convenience row used by the now-playing metadata block. */
@Composable
fun MetaRow(label: String, value: String, modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
