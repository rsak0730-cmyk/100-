package com.aegisvault.app.ui.screens.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumDivider
import com.aegisvault.app.ui.components.NeumGhostButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.SecureDialogWindow
import com.aegisvault.app.ui.screens.downloads.DownloadViewModel
import com.aegisvault.app.ui.theme.AegisVaultTheme
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * Bottom sheet chrome shared by every dialog in the vault.
 *
 * Dialogs are a separate composition window, so the neomorphic palette has to be
 * re-provided explicitly — otherwise `NeumTheme.colors` inside the dialog would
 * read the default palette and the theme switch would visibly break the sheets.
 */
@Composable
fun SheetScaffold(
    title: String,
    onDismiss: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    AegisVaultTheme(mode = NeumTheme.mode) {
        val palette = NeumTheme.colors
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.base.copy(alpha = 0.9f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // The sheet itself must eat every tap. Without this the dismiss
            // clickable on the backdrop also fires for taps that land on the
            // panel, so the *first* tap on any button inside a sheet closed the
            // sheet and the action never ran.
            NeumSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(26.dp),
                    elevation = 16.dp,
                    sheen = true,
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (actionLabel != null && onAction != null) {
                                TextButton(onClick = onAction) {
                                    Text(
                                        text = actionLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = palette.accent,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        content()
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
}

/** Folder picker with create/delete. */
@Composable
fun FolderSheet(
    folders: List<VaultFolder>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (VaultFolder) -> Unit,
    onDismiss: () -> Unit,
    pinnedFolderIds: List<String> = emptyList(),
    onTogglePin: (VaultFolder) -> Unit = {},
) {
    val palette = NeumTheme.colors
    var newName by remember { mutableStateOf("") }

    SheetScaffold(title = "Folders", onDismiss = onDismiss) {
        Column {
            NeumInset(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                elevation = 5.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = newName,
                        onValueChange = { newName = it.take(40) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            Box {
                                if (newName.isEmpty()) {
                                    Text(
                                        text = "New folder name",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textTertiary,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    NeumCircleButton(
                        diameter = 32.dp,
                        onClick = {
                            if (newName.isNotBlank()) {
                                onCreate(newName)
                                newName = ""
                            }
                        },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "Create folder",
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Pinned folders first, in pin order; the rest keep their
            // incoming order. Computed here (not inside the LazyColumn)
            // because remember cannot run in the lazy DSL scope.
            val orderedFolders = remember(folders, pinnedFolderIds) {
                val byId = folders.associateBy { it.id }
                val pinned = pinnedFolderIds.mapNotNull { byId[it] }
                val rest = folders.filter { it.id !in pinnedFolderIds.toSet() }
                pinned + rest
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FolderRow(
                        name = "Unsorted",
                        selected = selectedId == null,
                        onClick = { onSelect(null) },
                        onDelete = null,
                    )
                }
                items(orderedFolders, key = { it.id }) { folder ->
                    FolderRow(
                        name = folder.name,
                        selected = folder.id == selectedId,
                        pinned = folder.id in pinnedFolderIds,
                        onClick = { onSelect(folder.id) },
                        onTogglePin = { onTogglePin(folder) },
                        onDelete = { onDelete(folder) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
    pinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = if (selected) 3.dp else 6.dp,
        backgroundColor = if (selected) palette.base else palette.surface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = if (selected) palette.accent else palette.textTertiary,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) palette.accent else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onTogglePin != null) {
                NeumCircleButton(diameter = 28.dp, onClick = onTogglePin) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.PushPin,
                            contentDescription = if (pinned) "Unpin folder" else "Pin folder",
                            tint = if (pinned) palette.accent else palette.textTertiary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            if (onDelete != null) {
                NeumCircleButton(diameter = 28.dp, onClick = onDelete) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = "Delete folder",
                            tint = palette.danger,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Reserved tag backing the Favorites section (stored in the encrypted tags blob). */
const val FAVORITE_TAG = "favorite"

/**
 * Reserved tag backing the Pinned section (same encrypted-tags mechanism as
 * favorites, so pins are per-vault, sync across devices, and never leak to
 * the server in plaintext).
 */
const val PINNED_TAG = "pinned"

/**
 * The long-press action sheet for one item.
 *
 * @param onAddToPlaylist null for anything that is not audio; the row is hidden
 *        rather than disabled, because a playlist of a PDF is not a thing.
 */
@Composable
fun ItemActionsSheet(
    item: VaultItem,
    folders: List<VaultFolder>,
    onMove: (String?) -> Unit,
    onEditTags: () -> Unit,
    onRename: (String) -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onTogglePinned: (() -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    var renaming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(item.displayName) }
    var moving by remember { mutableStateOf(false) }

    SheetScaffold(title = item.displayName, onDismiss = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (renaming) {
                NeumInset(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 5.dp,
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
                NeumButton(
                    text = "Save name",
                    onClick = {
                        onRename(name)
                        renaming = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                ActionRow(Icons.Outlined.DriveFileRenameOutline, "Rename", onClick = { renaming = true })
            }

            if (moving) {
                Text(
                    text = "Move to",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 200.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        MoveRow("Unsorted", item.folderId == null) { onMove(null) }
                    }
                    items(folders, key = { it.id }) { folder ->
                        MoveRow(folder.name, item.folderId == folder.id) { onMove(folder.id) }
                    }
                }
            } else {
                ActionRow(Icons.Outlined.Folder, "Move to folder", onClick = { moving = true })
            }

            if (onAddToPlaylist != null) {
                ActionRow(Icons.Outlined.LibraryMusic, "Add to playlist", onClick = onAddToPlaylist)
            }

            ActionRow(Icons.Outlined.Download, "Download offline", onClick = onDownload)
            if (onToggleFavorite != null) {
                val favorite = item.tags.any { it.equals(FAVORITE_TAG, ignoreCase = true) }
                ActionRow(
                    if (favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                    if (favorite) "Remove from Favorites" else "Add to Favorites",
                    onClick = onToggleFavorite,
                )
            }
            if (onTogglePinned != null) {
                val pinned = item.tags.any { it.equals(PINNED_TAG, ignoreCase = true) }
                ActionRow(
                    Icons.Outlined.PushPin,
                    if (pinned) "Unpin" else "Pin to Home",
                    onClick = onTogglePinned,
                )
            }
            ActionRow(Icons.Outlined.Sell, "Edit tags", onClick = onEditTags)
            Spacer(Modifier.height(2.dp))
            ActionRow(Icons.Outlined.Delete, "Delete permanently", tint = palette.danger, onClick = onDelete)
        }
    }
}

@Composable
private fun MoveRow(name: String, selected: Boolean, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = if (selected) 3.dp else 5.dp,
        backgroundColor = if (selected) palette.base else palette.surface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (selected) Icons.Outlined.Folder else Icons.Outlined.FolderOff,
                contentDescription = null,
                tint = if (selected) palette.accent else palette.textTertiary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) palette.accent else palette.textSecondary,
            )
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val palette = NeumTheme.colors
    val color = tint ?: palette.textPrimary
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(13.dp),
        elevation = 6.dp,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint ?: palette.accent,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(11.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = color,
            )
        }
    }
}

/** Tag editor: comma separated, trimmed, de-duplicated. */
@Composable
fun TagEditDialog(
    initial: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial.joinToString(", ")) }
    val palette = NeumTheme.colors

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Label,
                contentDescription = null,
                tint = palette.accent,
            )
        },
        title = { Text("Tags") },
        text = {
            SecureDialogWindow()
            Column {
                Text(
                    text = "Separate tags with commas. Up to 24 tags, " +
                        "48 characters each — longer lists can't sync.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(10.dp))
                NeumInset(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 4.dp,
                    backgroundColor = palette.base,
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // Caps keep the encrypted tags blob under the bridge's
                    // 4 KiB sync limit: 24 short tags worst-case still fit,
                    // while unbounded input would be rejected (400) forever.
                    val tags = text.split(',')
                        .map { it.trim().take(48) }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .take(24)
                    onConfirm(tags)
                },
            ) {
                Text("Save", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textTertiary)
            }
        },
    )
}

/**
 * Destructive confirmation. Deleting removes the ciphertext from the Telegram
 * channel *and* the index row, so it must never be one tap.
 */
@Composable
fun DeleteConfirmDialog(
    item: VaultItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = NeumTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = null,
                tint = palette.danger,
            )
        },
        title = {
            Text(
                text = "Delete this file?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            SecureDialogWindow()
            Text(
                text = "The encrypted blob is removed from the Telegram channel and the index row " +
                    "is deleted. This cannot be undone.",
                style = MaterialTheme.typography.bodySmall,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = palette.danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textTertiary)
            }
        },
    )
}

/**
 * Recently finished downloads, with a one-tap "Open file".
 *
 * The file is written to `Downloads/AegisVault/` through `MediaStore`, so the URI
 * we hold is a content URI that *any* viewer can read once we grant it. That is
 * why this uses `ACTION_VIEW` with `FLAG_GRANT_READ_URI_PERMISSION` rather than
 * trying to build a `FileProvider` path: the document is not ours to expose, it
 * already belongs to the Downloads provider.
 *
 * A file with no registered handler (an odd MIME type, a stripped-down ROM) falls
 * through to the system "open with" chooser; if even that fails there is nothing
 * sensible to do but tell the user, so that case is silent by design.
 */
@Composable
fun DownloadsSheet(
    completed: List<DownloadViewModel.Status.Done>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
) {
    SheetScaffold(
        title = if (completed.isEmpty()) "No downloads yet" else "Downloads",
        onDismiss = onDismiss,
        actionLabel = if (completed.isEmpty()) null else "Clear",
        onAction = onClear,
    ) {
        val context = LocalContext.current
        Column(Modifier.fillMaxWidth()) {
            completed.takeLast(12).reversed().forEach { done ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        Column {
                            Text(
                                text = done.fileName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = NeumTheme.colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Saved to Downloads/AegisVault",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeumTheme.colors.textTertiary,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    NeumGhostButton(
                        text = "Open",
                        onClick = { openDownloaded(context, done) },
                    )
                }
                NeumDivider(Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

/**
 * One-line text prompt.
 *
 * Used for "New playlist", "Rename playlist" and "New folder". Those consumed
 * the same inline-field-then-confirm shape, and creating a playlist used to
 * happen with no input at all (auto-named "Playlist N"), which is how it ended
 * up with a rename as the only way to give it a real name.
 *
 * The dialog re-provides the theme for the same reason [SheetScaffold] does.
 */
@Composable
fun NamePromptDialog(
    title: String,
    label: String,
    initial: String = "",
    confirmLabel: String = "Create",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AegisVaultTheme(mode = NeumTheme.mode) {
        val palette = NeumTheme.colors
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = palette.surface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            icon = {
                Icon(
                    imageVector = Icons.Outlined.Label,
                    contentDescription = null,
                    tint = palette.accent,
                )
            },
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                SecureDialogWindow()
                NeumInset(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 4.dp,
                    backgroundColor = palette.base,
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = text,
                        onValueChange = { text = it.take(64) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (text.isEmpty()) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textTertiary,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { if (text.isNotBlank()) onConfirm(text.trim()) },
                    enabled = text.isNotBlank(),
                ) {
                    Text(
                        text = confirmLabel,
                        color = if (text.isNotBlank()) palette.accent else palette.textTertiary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = palette.textTertiary)
                }
            },
        )
    }
}

/** One choice in a [ChoiceSheet]. */
data class SheetOption(
    val id: String,
    val label: String,
    val supporting: String? = null,
    val icon: ImageVector? = null,
    val selected: Boolean = false,
    val dividerBefore: Boolean = false,
)

/**
 * A generic bottom sheet of single-line choices.
 *
 * Backs three screens: "Add to playlist" in the Music tab, "Move to playlist"
 * in the vault's item sheet, and the new-playlist prompt that both can open.
 * Returning the chosen id keeps the callers free of duplicated row painting.
 */
@Composable
fun ChoiceSheet(
    title: String,
    options: List<SheetOption>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    footnote: String? = null,
    createLabel: String? = null,
    onCreate: (() -> Unit)? = null,
) {
    SheetScaffold(
        title = title,
        onDismiss = onDismiss,
        actionLabel = createLabel,
        onAction = onCreate,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (options.isEmpty() && footnote != null) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.bodySmall,
                    color = NeumTheme.colors.textTertiary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                items(options, key = { it.id }) { option ->
                    if (option.dividerBefore) {
                        NeumDivider(Modifier.padding(vertical = 4.dp))
                    }
                    ChoiceRow(option = option, onClick = { onSelect(option.id) })
                }
            }
            if (footnote != null && options.isNotEmpty()) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.labelSmall,
                    color = NeumTheme.colors.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun ChoiceRow(option: SheetOption, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = if (option.selected) 3.dp else 6.dp,
        backgroundColor = if (option.selected) palette.base else palette.surface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (option.icon != null) {
                Icon(
                    imageVector = option.icon,
                    contentDescription = null,
                    tint = if (option.selected) palette.accent else palette.textTertiary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (option.selected) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (option.supporting != null) {
                    Text(
                        text = option.supporting,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (option.selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** Hands a completed download to whatever app can display it. */
private fun openDownloaded(context: android.content.Context, done: DownloadViewModel.Status.Done) {
    if (done.uri.isBlank()) return
    val uri = android.net.Uri.parse(done.uri)
    val mime = context.contentResolver.getType(uri) ?: "*/*"
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }
}
