package com.aegisvault.app.ui.screens.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.ItemRow
import com.aegisvault.app.ui.components.ItemTile
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The vault hub: search, category filters, folders and the file grid.
 *
 * Layout is header → search → filters → grid, all inside one screen with a
 * fixed header, because the filters must stay reachable while scrolling a long
 * grid. The grid itself scrolls; everything above it does not.
 */
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    downloads: com.aegisvault.app.ui.screens.downloads.DownloadViewModel,
    onOpenItem: (String) -> Unit,
    onPickFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onLock: () -> Unit,
    onManageFolders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val items by viewModel.items.collectAsStateWithLifecycle()
    val filters by viewModel.filters.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val upload by viewModel.upload.collectAsStateWithLifecycle()
    val backup by viewModel.backup.collectAsStateWithLifecycle()

    var gridMode by remember { mutableStateOf(true) }
    var actionTarget by remember { mutableStateOf<VaultItem?>(null) }
    var showFolders by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<VaultItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.wakeServer()
        viewModel.sync()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // --- header -------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 14.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "VAULT",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textTertiary,
                )
                ShimmerText(
                    text = "${items.size} items",
                    style = MaterialTheme.typography.headlineLarge,
                )
            }

            NeumCircleButton(diameter = 42.dp, onClick = onOpenSettings) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Spacer(Modifier.width(9.dp))
            NeumCircleButton(diameter = 42.dp, onClick = onLock) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = "Lock vault",
                        tint = palette.danger,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // --- search -------------------------------------------------------
        NeumInset(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(18.dp),
            elevation = 7.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = filters.query,
                    onValueChange = viewModel::setQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.textPrimary),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Search,
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (filters.query.isEmpty()) {
                                Text(
                                    text = "Search names, artists, tags…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.textTertiary,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (filters.query.isNotEmpty()) {
                    NeumCircleButton(diameter = 26.dp, onClick = { viewModel.setQuery("") }) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear search",
                                tint = palette.textTertiary,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // --- category filters ---------------------------------------------
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                NeumChip(
                    label = "All",
                    selected = filters.category == null,
                    onClick = { viewModel.setCategory(null) },
                )
            }
            items(VaultCategory.tabOrder) { category ->
                NeumChip(
                    label = category.label,
                    selected = filters.category == category,
                    onClick = {
                        viewModel.setCategory(if (filters.category == category) null else category)
                    },
                )
            }
        }

        // --- folder + layout row ------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeFolder = folders.firstOrNull { it.id == filters.folderId }
            if (activeFolder != null) {
                NeumChip(
                    label = activeFolder.name,
                    selected = true,
                    onClick = { viewModel.setFolder(null) },
                )
            } else {
                NeumChip(
                    label = "${folders.size} folders",
                    selected = false,
                    onClick = onManageFolders,
                )
            }

            Spacer(Modifier.weight(1f))

            if (backup.syncing) {
                NeumPill(text = "Syncing", color = palette.accent)
                Spacer(Modifier.width(8.dp))
            }

            NeumCircleButton(diameter = 34.dp, onClick = { gridMode = !gridMode }) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (gridMode) Icons.Outlined.ViewList else Icons.Outlined.GridView,
                        contentDescription = "Toggle layout",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // --- upload banner ------------------------------------------------
        if (upload.active) {
            UploadBanner(
                fileName = upload.fileName,
                fraction = upload.fraction,
                completed = upload.completed,
                total = upload.total,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
            )
        }

        if (upload.error != null) {
            Text(
                text = upload.error.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = palette.danger,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        // --- content ------------------------------------------------------
        Box(Modifier.weight(1f)) {
            when {
                items.isEmpty() && filters.query.isNotBlank() -> NoResults(filters.query)
                items.isEmpty() -> EmptyVault(onPickFiles = onPickFiles)
                gridMode -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = 150.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        ItemTile(
                            item = item,
                            onClick = { onOpenItem(item.id) },
                            onLongClick = { actionTarget = item },
                        )
                    }
                }

                else -> LazyColumn(
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = 150.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        ItemRow(
                            item = item,
                            onClick = { onOpenItem(item.id) },
                            onLongClick = { actionTarget = item },
                        )
                    }
                }
            }
        }
    }

    // --- floating add button ---------------------------------------------
    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        NeumCircleButton(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 22.dp, bottom = 104.dp),
            diameter = 58.dp,
            onClick = onPickFiles,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "Add files",
                    tint = palette.accent,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }

    // --- dialogs ------------------------------------------------------------
    actionTarget?.let { item ->
        ItemActionsSheet(
            item = item,
            folders = folders,
            onMove = { folderId ->
                viewModel.moveToFolder(item, folderId)
                actionTarget = null
            },
            onEditTags = { actionTarget = null },
            onRename = { name ->
                viewModel.renameItem(item, name)
                actionTarget = null
            },
            onDownload = {
                downloads.download(item)
                actionTarget = null
            },
            onDelete = {
                confirmDelete = item
                actionTarget = null
            },
            onDismiss = { actionTarget = null },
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

    if (showFolders) {
        FolderSheet(
            folders = folders,
            selectedId = filters.folderId,
            onSelect = { id ->
                viewModel.setFolder(id)
                showFolders = false
            },
            onCreate = viewModel::createFolder,
            onDelete = viewModel::deleteFolder,
            onDismiss = { showFolders = false },
        )
    }
}

// ---------------------------------------------------------------------
// States
// ---------------------------------------------------------------------

@Composable
private fun UploadBanner(
    fileName: String,
    fraction: Float,
    completed: Int,
    total: Int,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    NeumInset(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = 5.dp,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Encrypting · $fileName",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${completed + 1}/$total",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp),
            ) {
                drawRoundRect(
                    color = palette.shadow,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                )
                drawRoundRect(
                    color = palette.accent,
                    size = androidx.compose.ui.geometry.Size(size.width * fraction.coerceIn(0f, 1f), size.height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun EmptyVault(onPickFiles: () -> Unit) {
    val palette = NeumTheme.colors
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 40.dp),
        ) {
            NeumInset(
                modifier = Modifier.size(88.dp),
                shape = RoundedCornerShape(44.dp),
                elevation = 8.dp,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = palette.textTertiary,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Nothing here yet",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Files you add are encrypted on this device before they are uploaded.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            NeumButton(
                text = "Add your first file",
                icon = Icons.Outlined.Add,
                onClick = onPickFiles,
            )
        }
    }
}

@Composable
private fun NoResults(query: String) {
    val palette = NeumTheme.colors
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "No matches for \"$query\"",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
        }
    }
}
