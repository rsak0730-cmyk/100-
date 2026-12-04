package com.aegisvault.app.ui.screens.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.AmbientGlow
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.components.ItemRow
import com.aegisvault.app.ui.components.ItemTile
import com.aegisvault.app.ui.components.NeonButton
import com.aegisvault.app.ui.components.StatusPill
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.theme.AegisColors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Main library screen: search, category tabs, folders and a grid/list toggle.
 * Upload progress floats above the list so browsing is never blocked.
 */
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    onOpenItem: (VaultItem) -> Unit,
    onPickFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onLock: () -> Unit,
    onManageFolders: () -> Unit,
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val filters by viewModel.filters.collectAsStateWithLifecycle()
    val upload by viewModel.upload.collectAsStateWithLifecycle()
    val backup by viewModel.backup.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()

    var gridMode by remember { mutableStateOf(true) }
    var deleteTarget by remember { mutableStateOf<VaultItem?>(null) }
    var showFolderSheet by remember { mutableStateOf(false) }
    var tagTarget by remember { mutableStateOf<VaultItem?>(null) }
    var confirmDelete by remember { mutableStateOf<VaultItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.wakeServer()
        viewModel.sync()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(AegisColors.Abyss, Color(0xFF060B16), AegisColors.Abyss),
                ),
            ),
    ) {
        AmbientGlow(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp),
            color = AegisColors.Violet,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            VaultHeader(
                itemCount = items.size,
                totalBytes = items.sumOf { it.sizeBytes },
                syncing = backup.syncing,
                onSync = { viewModel.sync(showToast = true) },
                onSettings = onOpenSettings,
                onLock = onLock,
                onFolders = { showFolderSheet = true },
            )

            SearchField(
                query = filters.query,
                onQueryChange = viewModel::setQuery,
                onClear = { viewModel.setQuery("") },
            )

            CategoryTabs(selected = filters.category, onSelect = viewModel::setCategory)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeFolder = folders.firstOrNull { it.id == filters.folderId }
                if (activeFolder != null) {
                    StatusPill(text = activeFolder.name, color = AegisColors.Violet)
                    Spacer(Modifier.width(6.dp))
                    HeaderIcon(
                        icon = Icons.Outlined.Close,
                        label = "Clear folder filter",
                        onClick = { viewModel.setFolder(null) },
                        size = 30.dp,
                    )
                }
                Spacer(Modifier.weight(1f))
                HeaderIcon(
                    icon = if (gridMode) Icons.Outlined.ViewList else Icons.Outlined.ViewModule,
                    label = "Toggle layout",
                    onClick = { gridMode = !gridMode },
                )
            }

            AnimatedVisibility(visible = backup.error != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudOff,
                        contentDescription = null,
                        tint = AegisColors.Warning,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = backup.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = AegisColors.Warning,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(Modifier.weight(1f)) {
                when {
                    items.isEmpty() && filters.query.isNotBlank() -> NoMatchesState(filters.query)
                    items.isEmpty() -> EmptyState(onPickFiles = onPickFiles)
                    gridMode -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items, key = { it.id }) { item ->
                            ItemTile(
                                item = item,
                                onClick = { onOpenItem(item) },
                                onLongClick = { deleteTarget = item },
                            )
                        }
                    }

                    else -> LazyColumn(
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items, key = { it.id }) { item ->
                            ItemRow(
                                item = item,
                                onClick = { onOpenItem(item) },
                                onLongClick = { deleteTarget = item },
                                trailing = {
                                    HeaderIcon(
                                        icon = Icons.Outlined.Delete,
                                        label = "Delete",
                                        onClick = { deleteTarget = item },
                                        tint = AegisColors.Danger.copy(alpha = 0.8f),
                                        size = 34.dp,
                                        iconSize = 17.dp,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(end = 20.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.End,
        ) {
            AnimatedVisibility(
                visible = upload.active || upload.error != null,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
            ) {
                UploadBanner(
                    fileName = upload.fileName,
                    fraction = upload.fraction,
                    completed = upload.completed,
                    total = upload.total,
                    error = upload.error,
                )
            }
            Spacer(Modifier.height(12.dp))
            NeonButton(
                text = "Add",
                onClick = onPickFiles,
                icon = Icons.Outlined.Add,
                modifier = Modifier.width(132.dp),
            )
        }
    }

    if (showFolderSheet) {
        FolderSheet(
            folders = folders,
            selectedId = filters.folderId,
            onSelect = { folderId ->
                viewModel.setFolder(folderId)
                showFolderSheet = false
            },
            onOpenItemIntoFolder = { folderId ->
                viewModel.setFolder(folderId)
                showFolderSheet = false
                onPickFiles()
            },
            onCreate = { name -> viewModel.createFolder(name) },
            onDelete = { folder -> viewModel.deleteFolder(folder) },
            onManage = {
                showFolderSheet = false
                onManageFolders()
            },
            onDismiss = { showFolderSheet = false },
        )
    }

    deleteTarget?.let { item ->
        ItemActionsSheet(
            item = item,
            folders = folders,
            onMove = { folderId ->
                viewModel.moveToFolder(item, folderId)
                deleteTarget = null
            },
            onEditTags = {
                tagTarget = item
                deleteTarget = null
            },
            onRename = { newName ->
                viewModel.renameItem(item, newName)
                deleteTarget = null
            },
            onDelete = {
                confirmDelete = item
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    confirmDelete?.let { item ->
        DeleteConfirmDialog(
            item = item,
            onConfirm = {
                viewModel.deleteItem(item)
                confirmDelete = null
            },
            onDismiss = { confirmDelete = null },
        )
    }

    tagTarget?.let { item ->
        TagEditDialog(
            initial = item.tags,
            onConfirm = { tags ->
                viewModel.updateTags(item, tags)
                tagTarget = null
            },
            onDismiss = { tagTarget = null },
        )
    }
}

@Composable
private fun VaultHeader(
    itemCount: Int,
    totalBytes: Long,
    syncing: Boolean,
    onSync: () -> Unit,
    onSettings: () -> Unit,
    onLock: () -> Unit,
    onFolders: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "AEGISVAULT",
                style = MaterialTheme.typography.labelMedium,
                color = AegisColors.Cyan.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "$itemCount item${if (itemCount == 1) "" else "s"}  ·  ${formatBytes(totalBytes)}",
                style = MaterialTheme.typography.headlineMedium,
                color = AegisColors.TextPrimary,
            )
        }
        HeaderIcon(Icons.Outlined.Folder, "Folders", onFolders)
        HeaderIcon(
            icon = Icons.Outlined.Sync,
            label = if (syncing) "Syncing" else "Sync",
            onClick = onSync,
            tint = if (syncing) AegisColors.Violet else AegisColors.TextSecondary,
        )
        HeaderIcon(Icons.Outlined.Settings, "Settings", onSettings)
        HeaderIcon(Icons.Outlined.Lock, "Lock", onLock)
    }
}

@Composable
private fun HeaderIcon(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = AegisColors.TextSecondary,
    size: androidx.compose.ui.unit.Dp = 36.dp,
    iconSize: androidx.compose.ui.unit.Dp = 18.dp,
) {
    GlassSurface(
        modifier = Modifier
            .padding(start = 6.dp)
            .size(size),
        shape = RoundedCornerShape(11.dp),
        accent = tint,
        onClick = onClick,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, onClear: () -> Unit) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .height(50.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = AegisColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search names, tags, extensions…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AegisColors.TextTertiary,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = AegisColors.TextPrimary,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    ),
                    cursorBrush = SolidColor(AegisColors.Cyan),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                HeaderIcon(
                    icon = Icons.Outlined.Close,
                    label = "Clear",
                    onClick = onClear,
                    size = 26.dp,
                    iconSize = 14.dp,
                )
            }
        }
    }
}

@Composable
private fun CategoryTabs(selected: VaultCategory?, onSelect: (VaultCategory?) -> Unit) {
    val entries: List<VaultCategory?> = listOf<VaultCategory?>(null) + VaultCategory.entries
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(entries.size) { index ->
            val entry = entries[index]
            val active = entry == selected
            val accent = entry?.let(AegisColors::categoryAccent) ?: AegisColors.Cyan
            GlassSurface(
                shape = RoundedCornerShape(50),
                accent = accent,
                fill = if (active) accent.copy(alpha = 0.18f) else AegisColors.GlassFill,
                onClick = { onSelect(entry) },
            ) {
                Text(
                    text = entry?.label ?: "All",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) accent else AegisColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun UploadBanner(
    fileName: String,
    fraction: Float,
    completed: Int,
    total: Int,
    error: String?,
) {
    val animatedFraction by animateFloatAsState(fraction, label = "uploadFraction")
    GlassSurface(
        modifier = Modifier.width(280.dp),
        shape = RoundedCornerShape(20.dp),
        accent = if (error != null) AegisColors.Danger else AegisColors.Cyan,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (error != null) "Upload failed" else "Encrypting & uploading",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (error != null) AegisColors.Danger else AegisColors.TextPrimary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${(animatedFraction.coerceIn(0f, 1f) * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = AegisColors.Cyan,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (error != null) error else "$fileName  ·  $completed/$total",
                style = MaterialTheme.typography.bodySmall,
                color = AegisColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(AegisColors.GlassFillStrong),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(animatedFraction.coerceIn(0.02f, 1f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            Brush.horizontalGradient(listOf(AegisColors.Cyan, AegisColors.Violet)),
                        ),
                )
            }
        }
    }
}

@Composable
private fun EmptyState(onPickFiles: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        GlassSurface(
            modifier = Modifier.size(96.dp),
            shape = RoundedCornerShape(30.dp),
            accent = AegisColors.Violet,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = AegisColors.Violet,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "Your vault is empty",
            style = MaterialTheme.typography.headlineMedium,
            color = AegisColors.TextPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Pick files or share them to AegisVault. Everything is encrypted on this device before upload.",
            style = MaterialTheme.typography.bodyMedium,
            color = AegisColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        NeonButton(text = "Select files", onClick = onPickFiles, icon = Icons.Outlined.Add)
    }
}

@Composable
private fun NoMatchesState(query: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = AegisColors.TextTertiary,
            modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No match for \"$query\"",
            style = MaterialTheme.typography.titleLarge,
            color = AegisColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}
