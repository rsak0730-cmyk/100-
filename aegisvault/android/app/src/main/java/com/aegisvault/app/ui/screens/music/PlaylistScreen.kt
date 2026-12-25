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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.domain.model.VaultPlaylist
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.components.SecureDialogWindow
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * One playlist: play-all, shuffle, and the track list.
 *
 * Removing a track from a playlist never deletes the file — the sheet says so
 * explicitly, because the two destructive-looking actions must not be confused.
 *
 * Rename and delete live here rather than on the shelf: a playlist only has a
 * name and a set of tracks, and both are worth changing while looking at the
 * contents.
 */
@Composable
fun PlaylistScreen(
    playlist: VaultPlaylist,
    viewModel: MusicViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRename: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    val palette = NeumTheme.colors
    val tracks by viewModel.playlistTracks.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(playlist.id) { viewModel.loadPlaylist(playlist.id) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = palette.surface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("Delete \"${playlist.name}\"?") },
            text = {
                SecureDialogWindow()
                Text(
                    text = "The playlist is removed. Its tracks stay in the vault and are not deleted.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) {
                    Text("Delete", color = palette.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel", color = palette.textTertiary)
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 8.dp),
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
                ShimmerText(text = playlist.name, style = MaterialTheme.typography.headlineLarge)
                Text(
                    text = "${tracks.size} tracks · ${formatTotalDuration(tracks.sumOf { it.durationMs })}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            NeumCircleButton(diameter = 36.dp, onClick = onRename) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Rename playlist",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            NeumCircleButton(diameter = 36.dp, onClick = { confirmDelete = true }) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete playlist",
                        tint = palette.danger,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // --- header card ---------------------------------------------------
        NeumSurface(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
            shape = RoundedCornerShape(20.dp),
            elevation = 10.dp,
            sheen = true,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeumInset(
                    modifier = Modifier.size(72.dp),
                    shape = RoundedCornerShape(16.dp),
                    elevation = 6.dp,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.LibraryMusic,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    NeumButton(
                        text = "Play all",
                        icon = Icons.Outlined.VolumeUp,
                        onClick = { viewModel.playPlaylist(playlist.id) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    NeumButton(
                        text = "Shuffle",
                        icon = Icons.Outlined.Shuffle,
                        onClick = { viewModel.playPlaylist(playlist.id, shuffle = true) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (tracks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "This playlist is empty.\nAdd tracks from the Music tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 210.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(tracks, key = { _, item -> item.id }) { index, track ->
                    NeumSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(13.dp),
                        elevation = 5.dp,
                        onClick = { viewModel.playPlaylist(playlist.id) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textTertiary,
                                modifier = Modifier.width(20.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = track.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary,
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
                            Text(
                                text = track.durationLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textTertiary,
                            )
                            Spacer(Modifier.width(8.dp))
                            NeumCircleButton(
                                diameter = 28.dp,
                                onClick = { viewModel.removeFromPlaylist(track) },
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "Remove from playlist",
                                        tint = palette.textTertiary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
