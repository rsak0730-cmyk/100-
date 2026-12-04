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
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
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
            LazyColumn(
                contentPadding = PaddingValues(top = 4.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                itemsIndexed(queue, key = { index, item -> "$index:${item.mediaId}" }) { index, media ->
                    val isCurrent = index == state.currentIndex
                    val domain = items[media.mediaId]
                    QueueEntry(
                        media = media,
                        domain = domain,
                        isCurrent = isCurrent,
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
