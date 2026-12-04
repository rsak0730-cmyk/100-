package com.aegisvault.app.ui.screens.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.domain.model.VaultPlaylist
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The Music tab: playlists shelf, "Shuffle all", and the full track list.
 *
 * A separate tab (rather than a filter chip over the file grid) is the right
 * shape here because music has a different primary action: you come here to
 * *play*, not to browse. The vault grid is for managing files.
 *
 * @param onTrackLongPress opens the per-track sheet. Adding a track to a
 *        playlist needs a gesture that does not also start playback, so it is
 *        the long-press rather than a trailing button on every row.
 */
@Composable
fun MusicScreen(
    tracks: List<VaultItem>,
    playlists: List<VaultPlaylist>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (index: Int) -> Unit,
    onShuffleAll: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenPlaylist: (VaultPlaylist) -> Unit,
    modifier: Modifier = Modifier,
    onTrackLongPress: (VaultItem) -> Unit = {},
) {
    val palette = NeumTheme.colors

    // `statusBarsPadding` was missing here while every sibling screen
    // (Vault, Folders, Playlist, Settings, Trash) has it. The app draws edge to
    // edge (`setDecorFitsSystemWindows(false)`), so the "Music" heading was
    // rendered underneath the status bar's clock and battery icons.
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ShimmerText(
                text = "Music",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
            )
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NeumPill(
                    text = "${tracks.size} tracks",
                    color = palette.accent,
                )
                Spacer(Modifier.width(8.dp))
                if (tracks.isNotEmpty()) {
                    NeumPill(
                        text = formatTotalDuration(tracks.sumOf { it.durationMs }),
                        color = palette.textSecondary,
                    )
                }
            }
        }

        // --- playlist shelf ---------------------------------------------
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "PLAYLISTS",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textTertiary,
                    modifier = Modifier.weight(1f),
                )
                NeumCircleButton(diameter = 32.dp, onClick = onCreatePlaylist) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "New playlist",
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(playlists, key = { it.id }) { playlist ->
                    PlaylistCard(playlist = playlist, onClick = { onOpenPlaylist(playlist) })
                }
                if (playlists.isEmpty()) {
                    item { EmptyPlaylistHint() }
                }
            }
        }

        // --- shuffle all -------------------------------------------------
        if (tracks.isNotEmpty()) {
            item {
                NeumButton(
                    text = "Shuffle all",
                    icon = Icons.Outlined.Shuffle,
                    onClick = onShuffleAll,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                )
            }
        }

        item {
            Text(
                text = "ALL TRACKS",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textTertiary,
                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
            )
        }

        if (tracks.isEmpty()) {
            item { EmptyMusicState() }
        } else {
            itemsIndexed(tracks, key = { _, item -> item.id }) { index, track ->
                TrackRow(
                    track = track,
                    index = index,
                    isCurrent = track.id == currentTrackId,
                    isPlaying = isPlaying && track.id == currentTrackId,
                    onClick = { onPlayTrack(index) },
                    onLongClick = { onTrackLongPress(track) },
                )
            }
        }
    }
}

@Composable
private fun PlaylistCard(
    playlist: VaultPlaylist,
    onClick: () -> Unit,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        // Was a fixed 132x112 box holding a 34.dp icon plus two text lines. At a
        // 200% font scale the name line was clipped by the card edge instead of
        // the text wrapping or ellipsising inside it.
        modifier = Modifier
            .width(132.dp)
            .heightIn(min = 112.dp),
        shape = RoundedCornerShape(18.dp),
        elevation = 8.dp,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            NeumInset(
                modifier = Modifier.size(34.dp),
                shape = RoundedCornerShape(10.dp),
                elevation = 4.dp,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.LibraryMusic,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Column {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${playlist.trackCount} · ${formatTotalDuration(playlist.totalDurationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * One track row: index or playing indicator, title, artist, duration.
 *
 * The index doubles as the play-state indicator, which keeps the row from
 * needing a separate play button and makes the list scannable.
 */
@Composable
private fun TrackRow(
    track: VaultItem,
    index: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = if (isCurrent) 3.dp else 5.dp,
        backgroundColor = if (isCurrent) palette.base else palette.surface,
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (isCurrent || isPlaying) {
                    androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
                        // Fill role: the white inner dot supplies the contrast,
                        // so the ring can stay saturated.
                        drawCircle(color = palette.accentFill.copy(alpha = 0.9f))
                        drawCircle(color = palette.base, radius = size.minDimension * 0.22f)
                    }
                } else {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = track.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist ?: "Unknown artist",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))

            Text(
                text = track.durationLabel,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
    }
}

@Composable
private fun EmptyMusicState() {
    val palette = NeumTheme.colors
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
                imageVector = Icons.Outlined.Audiotrack,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "No music yet",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Upload an MP3, FLAC or M4A to start your library",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }
    }
}

@Composable
private fun EmptyPlaylistHint() {
    val palette = NeumTheme.colors
    NeumInset(
        modifier = Modifier
            .width(220.dp)
            .heightIn(min = 112.dp),
        shape = RoundedCornerShape(18.dp),
        elevation = 5.dp,
    ) {
        Box(Modifier.fillMaxWidth().padding(14.dp), contentAlignment = Alignment.CenterStart) {
            Text(
                text = "Create a playlist to group tracks you play together.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }
    }
}

/** "1 h 12 m" / "42 min" for aggregate durations. */
internal fun formatTotalDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0 min"
    val minutes = (durationMs / 60_000).toInt()
    return if (minutes >= 60) {
        "${minutes / 60} h ${minutes % 60} m"
    } else {
        "$minutes min"
    }
}
