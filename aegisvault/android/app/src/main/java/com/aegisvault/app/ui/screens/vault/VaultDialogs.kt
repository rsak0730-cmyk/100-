package com.aegisvault.app.ui.screens.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.components.NeonButton
import com.aegisvault.app.ui.components.StatusPill
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.theme.AegisColors
import com.aegisvault.app.ui.theme.AegisVaultTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Bottom-sheet style folder picker / manager. */
@Composable
fun FolderSheet(
    folders: List<VaultFolder>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onOpenItemIntoFolder: (String) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (VaultFolder) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    var newFolder by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }

    SheetScaffold(onDismiss = onDismiss, title = "Folders", actionLabel = "Manage", onAction = onManage) {
        LazyColumn(
            modifier = Modifier.heightIn(max = 340.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FolderRow(
                    name = "All files",
                    icon = Icons.Outlined.Tune,
                    selected = selectedId == null,
                    onClick = { onSelect(null) },
                )
            }
            item {
                FolderRow(
                    name = "Unsorted",
                    icon = Icons.Outlined.FolderOff,
                    selected = false,
                    onClick = { onSelect(null) },
                )
            }
            items(folders, key = { it.id }) { folder ->
                FolderRow(
                    name = folder.name,
                    icon = Icons.Outlined.Folder,
                    selected = selectedId == folder.id,
                    onClick = { onSelect(folder.id) },
                    onLongPress = { onDelete(folder) },
                    onAdd = { onOpenItemIntoFolder(folder.id) },
                )
            }
            item {
                Spacer(Modifier.height(4.dp))
                if (!creating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { creating = true }
                            .padding(vertical = 12.dp, horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = AegisColors.Cyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "New folder",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisColors.Cyan,
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlassSurface(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                if (newFolder.isEmpty()) {
                                    Text(
                                        "Folder name",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = AegisColors.TextTertiary,
                                    )
                                }
                                BasicTextField(
                                    value = newFolder,
                                    onValueChange = { newFolder = it.take(40) },
                                    singleLine = true,
                                    textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 14.sp),
                                    cursorBrush = SolidColor(AegisColors.Cyan),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        NeonButton(
                            text = "Add",
                            onClick = {
                                if (newFolder.isNotBlank()) {
                                    onCreate(newFolder.trim())
                                    newFolder = ""
                                    creating = false
                                }
                            },
                            modifier = Modifier.width(84.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    name: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    onAdd: (() -> Unit)? = null,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        accent = if (selected) AegisColors.Cyan else AegisColors.TextTertiary,
        fill = if (selected) AegisColors.Cyan.copy(alpha = 0.12f) else AegisColors.GlassFill,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) AegisColors.Cyan else AegisColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = AegisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = AegisColors.Cyan,
                    modifier = Modifier.size(18.dp),
                )
            } else if (onAdd != null) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "Add files here",
                    tint = AegisColors.TextSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { onAdd() },
                )
            }
            if (onLongPress != null && !selected) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Delete folder",
                    tint = AegisColors.Danger.copy(alpha = 0.7f),
                    modifier = Modifier
                        .size(18.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { onLongPress() },
                )
            }
        }
    }
}

/** Long-press actions for an item: move, tags, rename, delete. */
@Composable
fun ItemActionsSheet(
    item: VaultItem,
    folders: List<VaultFolder>,
    onMove: (String?) -> Unit,
    onEditTags: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(item.displayName) }

    SheetScaffold(onDismiss = onDismiss, title = item.displayName) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(text = item.category.label, color = AegisColors.categoryAccent(item.category))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${formatBytes(item.sizeBytes)}  ·  ${item.extension.ifEmpty { "file" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisColors.TextSecondary,
                )
            }

            if (!renaming) {
                ActionRow(Icons.Outlined.Label, "Rename") { renaming = true }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlassSurface(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                            BasicTextField(
                                value = name,
                                onValueChange = { name = it.take(120) },
                                singleLine = true,
                                textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 14.sp),
                                cursorBrush = SolidColor(AegisColors.Cyan),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    NeonButton(
                        text = "Save",
                        onClick = { onRename(name) },
                        modifier = Modifier.width(84.dp),
                    )
                }
            }

            ActionRow(Icons.Outlined.Label, "Edit tags", onClick = onEditTags)

            Text(
                text = "MOVE TO",
                style = MaterialTheme.typography.labelMedium,
                color = AegisColors.TextTertiary,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScrollRow(),
            ) {
                FolderChip("Unsorted", item.folderId == null) { onMove(null) }
                folders.forEach { folder ->
                    FolderChip(folder.name, item.folderId == folder.id) { onMove(folder.id) }
                }
            }

            Spacer(Modifier.height(4.dp))
            ActionRow(Icons.Outlined.Delete, "Delete permanently", tint = AegisColors.Danger, onClick = onDelete)
        }
    }
}

@Composable
private fun FolderChip(name: String, selected: Boolean, onClick: () -> Unit) {
    GlassSurface(
        shape = RoundedCornerShape(50),
        accent = if (selected) AegisColors.Cyan else AegisColors.TextTertiary,
        fill = if (selected) AegisColors.Cyan.copy(alpha = 0.15f) else AegisColors.GlassFill,
        onClick = onClick,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) AegisColors.Cyan else AegisColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = AegisColors.TextPrimary,
    onClick: () -> Unit,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        accent = tint,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(text = label, style = MaterialTheme.typography.titleMedium, color = tint)
        }
    }
}

/** Tag editor: comma separated, stored encrypted before upload. */
@Composable
fun TagEditDialog(
    initial: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial.joinToString(", ")) }
    Dialog(onDismissRequest = onDismiss) {
        GlassSurface(shape = RoundedCornerShape(24.dp), accent = AegisColors.Violet) {
            Column(Modifier.padding(22.dp)) {
                Text(
                    text = "Tags",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AegisColors.TextPrimary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Separate with commas. Tags are encrypted with your vault key before upload.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisColors.TextSecondary,
                )
                Spacer(Modifier.height(14.dp))
                GlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(AegisColors.Violet),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = AegisColors.TextSecondary)
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = {
                        onConfirm(
                            text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(32),
                        )
                    }) {
                        Text("Save", color = AegisColors.Cyan)
                    }
                }
            }
        }
    }
}

/** Confirmation for destructive delete (removes the Telegram blob too). */
@Composable
fun DeleteConfirmDialog(
    item: VaultItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AegisColors.AbyssElevated,
        titleContentColor = AegisColors.TextPrimary,
        textContentColor = AegisColors.TextSecondary,
        title = { Text("Delete \"${item.displayName}\"?") },
        text = {
            Text(
                "The encrypted blob is removed from the Telegram channel and the index row is deleted. This cannot be undone.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = AegisColors.Danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AegisColors.TextSecondary)
            }
        },
    )
}

/**
 * Shared translucent sheet chrome: dims the background, glass card at bottom.
 */
@Composable
fun SheetScaffold(
    title: String,
    onDismiss: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        AegisVaultTheme {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp)),
            ) {
                GlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(26.dp),
                    accent = AegisColors.Cyan,
                ) {
                    Column(
                        modifier = Modifier
                            .padding(20.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = AegisColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (actionLabel != null && onAction != null) {
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AegisColors.Cyan,
                                    modifier = Modifier
                                        .padding(end = 10.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = onAction)
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(AegisColors.GlassFillStrong)
                                    .clickable(onClick = onDismiss),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "✕",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AegisColors.TextSecondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        content()
                    }
                }
            }
        }
    }
}

private fun Modifier.horizontalScrollRow(): Modifier = horizontalScroll(rememberScrollState())
