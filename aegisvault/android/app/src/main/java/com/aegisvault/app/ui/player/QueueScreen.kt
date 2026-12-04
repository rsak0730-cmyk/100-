package com.aegisvault.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The playback queue.
 *
 * This used to be a button that navigated to the Music tab, which showed the
 * *library* rather than the queue — two different lists that happen to overlap
 * when you started playback from the top of the library. The real queue is
 * whatever the `MediaController` holds, in controller order, which is why this
 * screen renders [MediaItem]s rather than vault items: `playNext` can add an
 * entry that was never in the list the user pressed play on.
 *
 * @param items the domain items for the current queue, keyed by id. Missing
 *        entries fall back to the media metadata, so an item queued one at a
 *        time still renders with a title, just without a duration.
 * @param onJumpTo seeks to a queue position; the currently playing entry is
 *        allowed here, it just restarts it.
 * @param onRemove returns false when the player refused (the current track).
 */
@Composable
fun QueueScreen(
    state: PlaybackControllerState,
    items: Map<String, VaultItem>,
    onBack: () -> Unit,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Boolean,
    modifier: Modifier = Modifier,
    /** Moves the track at [from] so it sits at [to]. */
    onMove: (Int, Int) -> Unit = { _, _ -> },
) {
    val palette = NeumTheme.colors

    // The queue lives in the controller, not in a StateFlow: Media3 only hands
    // out the timeline through the Player interface. The controller copies it
    // into every state emission, so this screen stays a pure function of state
    // and removals show up without a second listener.
    val queue: List<MediaItem> = state.mediaItems

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumCircleButton(diameter = 40.dp, onClick = onBack) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                ShimmerText(text = "Queue", style = MaterialTheme.typography.headlineLarge)
                Text(
                    text = if (queue.isEmpty()) {
                        "Nothing queued"
                    } else {
                        "${queue.size} tracks · ${state.currentIndex + 1} playing"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
        }

        if (queue.isEmpty()) {
            NeumInset(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp),
                shape = RoundedCornerShape(20.dp),
                elevation = 7.dp,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QueueMusic,
                        contentDescription = null,
                        tint = palette.textTertiary,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Start a track to build a queue",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textTertiary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            // ---- drag to reorder ----------------------------------------
            // Implemented with a manual pointer watcher and a per-row vertical
            // offset rather than a reorderable-list library, because the queue is
            // owned by Media3: the list must not reorder locally and then tell the
            // player, or a rejected move leaves the UI lying. The row follows the
            // finger; the actual move is issued once, on release.
            val listState = rememberLazyListState()
            var draggingIndex by remember { mutableIntStateOf(-1) }
            var dragOffset by remember { mutableFloatStateOf(0f) }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 4.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.pointerInput(queue.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            // Which row is under the finger?
                            val visible = listState.layoutInfo.visibleItemsInfo
                            val hit = visible.firstOrNull { info ->
                                offset.y >= info.offset && offset.y <= info.offset + info.size
                            }
                            draggingIndex = hit?.index ?: -1
                            dragOffset = 0f
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            dragOffset += amount.y
                            if (draggingIndex < 0) return@detectDragGesturesAfterLongPress
                            val info = listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.index == draggingIndex }
                                ?: return@detectDragGesturesAfterLongPress
                            // Crossed the midpoint of the next or previous row?
                            val rowHeight = info.size.toFloat()
                            if (dragOffset > rowHeight && draggingIndex < queue.lastIndex) {
                                onMove(draggingIndex, draggingIndex + 1)
                                draggingIndex++
                                dragOffset -= rowHeight
                            } else if (dragOffset < -rowHeight && draggingIndex > 0) {
                                onMove(draggingIndex, draggingIndex - 1)
                                draggingIndex--
                                dragOffset += rowHeight
                            }
                        },
                        onDragEnd = {
                            draggingIndex = -1
                            dragOffset = 0f
                        },
                        onDragCancel = {
                            draggingIndex = -1
                            dragOffset = 0f
                        },
                    )
                },
            ) {
                itemsIndexed(queue, key = { index, item -> "$index:${item.mediaId}" }) { index, media ->
                    val isCurrent = index == state.currentIndex
                    val domain = items[media.mediaId]
                    QueueEntry(
                        media = media,
                        domain = domain,
                        isCurrent = isCurrent,
                        // Lift the dragged row above its neighbours and let it
                        // track the finger.
                        dragOffsetY = if (index == draggingIndex) dragOffset else 0f,
                        isDragging = index == draggingIndex,
                        onClick = { onJumpTo(index) },
                        // The controller refuses to drop the track on the deck,
                        // so the row hides the control rather than offering an
                        // action that can only fail.
                        canRemove = !isCurrent,
                        onRemove = { onRemove(index) },
                    )
                }
            }
        }
    }
}

/**
 * Adapter between the controller's timeline and [QueueRow].
 *
 * The domain item is a hint, not a guarantee: an entry added with `playNext`
 * never went through [com.aegisvault.app.playback.PlaybackController.play], so
 * its title has to come from the media metadata instead.
 */
@Composable
private fun QueueEntry(
    media: MediaItem,
    domain: VaultItem?,
    isCurrent: Boolean,
    onClick: () -> Unit,
    canRemove: Boolean,
    onRemove: () -> Unit,
    dragOffsetY: Float = 0f,
    isDragging: Boolean = false,
) {
    val palette = NeumTheme.colors
    val title = domain?.displayName
        ?: media.mediaMetadata.title?.toString().orEmpty().ifBlank { "Untitled track" }
    val subtitle = domain?.artist?.takeIf { it.isNotBlank() }
        ?: media.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }

    QueueRow(
        title = title,
        subtitle = subtitle,
        durationLabel = domain?.durationLabel.orEmpty(),
        isCurrent = isCurrent,
        onClick = onClick,
        modifier = Modifier
            .graphicsLayer {
                translationY = dragOffsetY
                // A dragged row must visually float, so it gets a shadow and
                // slightly grows.
                if (isDragging) {
                    scaleX = 1.02f
                    scaleY = 1.02f
                    shadowElevation = 12.dp.toPx()
                }
            }
            .zIndex(if (isDragging) 1f else 0f),
        trailing = if (!canRemove) {
            null
        } else {
            {
                NeumCircleButton(diameter = 28.dp, onClick = onRemove) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove from queue",
                            tint = palette.textTertiary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        },
    )
}
