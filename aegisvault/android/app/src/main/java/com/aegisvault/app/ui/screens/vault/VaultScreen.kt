package com.aegisvault.app.ui.screens.vault

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.di.ConnectionStatus
import com.aegisvault.app.ui.components.ConnectionBanner
import com.aegisvault.app.ui.components.SkeletonGrid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.ItemRow
import com.aegisvault.app.ui.components.iconFor
import com.aegisvault.app.ui.components.ItemTile
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.components.SecureDialogWindow
import com.aegisvault.app.core.upload.formatEta
import com.aegisvault.app.ui.screens.downloads.DownloadViewModel
import com.aegisvault.app.ui.theme.NeumTheme
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * The vault hub: search, category filters, folders and the file grid.
 *
 * Layout is header → search → filters → grid, all inside one screen with a
 * fixed header, because the filters must stay reachable while scrolling a long
 * grid. The grid itself scrolls; everything above it does not.
 *
 * Selection is a mode, not a persistent property: a long-press on any tile or
 * row enters it, and while it is on the header is replaced by a contextual bar
 * and a tap toggles membership instead of opening the item. Back leaves the
 * mode before it leaves the screen.
 *
 * @param container supplies the thumbnail cache to the tiles and rows.
 * @param onAddToPlaylists opens the playlist picker for one item; the sheet
 *        itself is hosted by the music side, which owns playlists.
 */
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    downloads: DownloadViewModel,
    onOpenItem: (String) -> Unit,
    onPickFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onLock: () -> Unit,
    onManageFolders: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTrash: () -> Unit = {},
    onOpenMusic: () -> Unit = {},
    container: AppContainer? = null,
    onAddToPlaylists: (VaultItem) -> Unit = {},
    onOpenProfile: () -> Unit = {},
    profileInitials: String = "",
    profilePhotoUrl: String? = null,
) {
    LaunchedEffect(Unit) {
        // The channel is the ViewModel's only out-of-band channel; nothing else
        // collects it, so leaving it unread would fill the buffer and stall the
        // downloader on a long batch.
        downloads.messages.collect { /* surfaced by the banners below */ }
    }
    val downloadBatch by downloads.batch.collectAsStateWithLifecycle()
    val downloadStatuses by downloads.statuses.collectAsStateWithLifecycle()
    val palette = NeumTheme.colors
    val items by viewModel.items.collectAsStateWithLifecycle()
    // Unfiltered list for the Home storage strip: `items` above is already
    // category/search-filtered, so totals taken from it would shrink as the
    // user filters — the strip must describe the vault, not the view.
    val allItemsFlow = remember(container, items) {
        container?.repository?.items ?: MutableStateFlow(items)
    }
    val allItems by allItemsFlow.collectAsStateWithLifecycle(initialValue = items)
    val filters by viewModel.filters.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val upload by viewModel.upload.collectAsStateWithLifecycle()
    val backup by viewModel.backup.collectAsStateWithLifecycle()

    // Connection health lives on the container so it survives navigation; a
    // placeholder flow stands in when no container was passed (previews/tests).
    val connectionFlow = remember(container) {
        container?.connectionStatus ?: MutableStateFlow<ConnectionStatus>(ConnectionStatus.Unknown)
    }
    val connection by connectionFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val serverConfigured = container?.settings?.state?.value?.isConfigured ?: true

    var gridMode by remember { mutableStateOf(true) }
    var actionTarget by remember { mutableStateOf<VaultItem?>(null) }
    var showFolders by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<VaultItem?>(null) }
    var showDownloads by remember { mutableStateOf(false) }
    var positionsRefresh by remember { mutableIntStateOf(0) }
    var tagTarget by remember { mutableStateOf<VaultItem?>(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkDelete by remember { mutableStateOf(false) }
    var showBulkRename by remember { mutableStateOf(false) }
    var savedSearchVersion by remember { mutableIntStateOf(0) }
    val savedSearches = remember(savedSearchVersion) {
        container?.settings?.savedSearches() ?: emptyList()
    }
    var pinnedFoldersVersion by remember { mutableIntStateOf(0) }
    val pinnedFolderIds = remember(pinnedFoldersVersion) {
        container?.settings?.pinnedFolderIds() ?: emptyList()
    }
    val completedDownloads = remember(downloadStatuses) {
        downloadStatuses.values.filterIsInstance<DownloadViewModel.Status.Done>()
    }
    val selecting = selectedIds.isNotEmpty()

    LaunchedEffect(Unit) {
        viewModel.wakeServer()
        viewModel.sync()
    }

    // Refresh safely after returning from the background: first composition
    // is covered above, but resuming a composed screen re-runs neither, so
    // without this the list could stay stale (or errored) after inactivity.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.sync()
                // Playback positions are read from prefs on composition;
                // bump so the Continue row refreshes after viewer/player.
                positionsRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Check the connection once on entry unless it is already known good, so a
    // wrong secret or a bad channel shows up here instead of at the first upload.
    LaunchedEffect(container) {
        val c = container ?: return@LaunchedEffect
        val current = c.connectionStatus.value
        if (c.settings.state.value.isConfigured &&
            current !is ConnectionStatus.Online &&
            current !is ConnectionStatus.Checking
        ) {
            c.connectionStatus.value = ConnectionStatus.Checking
            c.connectionStatus.value = c.probeConnection()
        }
    }

    // A selection that outlives its items (a sync dropped them, a filter changed
    // under it) would show a count with nothing to act on.
    LaunchedEffect(items) {
        if (selectedIds.isNotEmpty()) {
            val live = items.mapTo(mutableSetOf()) { it.id }
            val pruned = selectedIds.intersect(live)
            if (pruned.size != selectedIds.size) selectedIds = pruned
        }
    }

    // Back leaves selection mode before it leaves the screen.
    BackHandler(enabled = selecting) { selectedIds = emptySet() }

    fun toggleSelection(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // --- header -------------------------------------------------------
        if (selecting) {
            SelectionHeader(
                count = selectedIds.size,
                allSelected = selectedIds.size == items.size && items.isNotEmpty(),
                onClose = { selectedIds = emptySet() },
                onToggleAll = {
                    selectedIds = if (selectedIds.size == items.size) {
                        emptySet()
                    } else {
                        items.mapTo(mutableSetOf()) { it.id }
                    }
                },
                onDownload = {
                    val chosen = items.filter { it.id in selectedIds }
                    downloads.downloadAll(chosen)
                    selectedIds = emptySet()
                },
                onDelete = { showBulkDelete = true },
                onRename = { showBulkRename = true },
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 14.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "HOME",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textTertiary,
                    )
                    ShimmerText(
                        text = "${items.size} items",
                        style = MaterialTheme.typography.headlineLarge,
                    )
                }

                NeumCircleButton(diameter = 42.dp, onClick = onOpenMusic) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.LibraryMusic,
                            contentDescription = "Music library",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                NeumCircleButton(diameter = 42.dp, onClick = onOpenProfile) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (profilePhotoUrl != null) {
                            AsyncImage(
                                model = profilePhotoUrl,
                                contentDescription = "Your profile",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                text = profileInitials.ifBlank { "T" },
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.accent,
                                modifier = Modifier.semantics {
                                    contentDescription = "Your profile"
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(9.dp))

                NeumCircleButton(diameter = 42.dp, onClick = onOpenTrash) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Trash",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Spacer(Modifier.width(9.dp))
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
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            container?.settings?.saveSearch(filters.query)
                            savedSearchVersion++
                        },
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
                if (filters.query.isNotBlank() &&
                    savedSearches.none { it.equals(filters.query.trim(), ignoreCase = true) }
                ) {
                    Spacer(Modifier.width(6.dp))
                    NeumChip(
                        label = "Save",
                        selected = false,
                        onClick = {
                            container?.settings?.saveSearch(filters.query)
                            savedSearchVersion++
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                }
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

        if (filters.query.isBlank() && savedSearches.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    Text(
                        text = "Saved",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textTertiary,
                    )
                }
                items(savedSearches, key = { it }) { saved ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NeumChip(
                            label = saved,
                            selected = false,
                            onClick = { viewModel.setQuery(saved) },
                        )
                        NeumCircleButton(diameter = 22.dp, onClick = {
                            container?.settings?.removeSavedSearch(saved)
                            savedSearchVersion++
                        }) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Remove saved search",
                                    tint = palette.textTertiary,
                                    modifier = Modifier.size(11.dp),
                                )
                            }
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
            item {
                NeumChip(
                    label = "Files",
                    selected = filters.filesOnly,
                    onClick = { viewModel.setFilesOnly(!filters.filesOnly) },
                )
            }
            item {
                val favoritesSelected = filters.tag?.equals(FAVORITE_TAG, ignoreCase = true) == true
                NeumChip(
                    label = "Favorites",
                    selected = favoritesSelected,
                    onClick = {
                        viewModel.setTag(if (favoritesSelected) null else FAVORITE_TAG)
                    },
                )
            }
            item {
                val pinnedSelected = filters.tag?.equals(PINNED_TAG, ignoreCase = true) == true
                NeumChip(
                    label = "Pinned",
                    selected = pinnedSelected,
                    onClick = {
                        viewModel.setTag(if (pinnedSelected) null else PINNED_TAG)
                    },
                )
            }
            item {
                val recentSelected = filters.category == null && !filters.filesOnly &&
                    filters.tag == null && filters.sort == VaultViewModel.Filters.Sort.NEWEST
                NeumChip(
                    label = "Recent",
                    selected = recentSelected,
                    onClick = {
                        viewModel.setCategory(null)
                        viewModel.setTag(null)
                        viewModel.setFilesOnly(false)
                        viewModel.setSort(VaultViewModel.Filters.Sort.NEWEST)
                    },
                )
            }
        }

        // --- storage health ----------------------------------------------
        HomeStatsStrip(
            items = allItems,
            lastSyncEpochMs = container?.settings?.state?.value?.lastSyncEpochMs ?: 0L,
        )

        // --- continue watching / listening ------------------------------
        val continueEntries = remember(allItems, positionsRefresh) {
            val settings = container?.settings
            if (settings == null) {
                emptyList()
            } else {
                val byId = allItems.associateBy { it.id }
                settings.playbackPositions().mapNotNull { pos ->
                    byId[pos.itemId]?.let { pos to it }
                }
            }
        }
        ContinueWatchingRow(
            entries = continueEntries,
            onOpenItem = onOpenItem,
        )

        val openedEntries = remember(allItems, positionsRefresh) {
            val settings = container?.settings
            if (settings == null) {
                emptyList()
            } else {
                val byId = allItems.associateBy { it.id }
                settings.recentlyOpened().mapNotNull { (id, _) -> byId[id] }
            }
        }
        val pinnedEntries = remember(allItems) {
            allItems.filter { item ->
                item.tags.any { it.equals(PINNED_TAG, ignoreCase = true) }
            }
        }
        RecentlyOpenedRow(
            entries = pinnedEntries,
            excludeIds = emptySet(),
            title = "Pinned",
            onOpenItem = onOpenItem,
        )

        RecentlyOpenedRow(
            entries = openedEntries,
            excludeIds = continueEntries.mapTo(mutableSetOf()) { it.second.id },
            onOpenItem = onOpenItem,
        )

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

            if (completedDownloads.isNotEmpty()) {
                NeumCircleButton(diameter = 34.dp, onClick = { showDownloads = true }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.DownloadDone,
                            contentDescription = "Completed downloads",
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
            }

            // Sort cycles in place rather than opening a menu: the row already
            // holds folder, sync and download buttons, and four states fit a
            // single tap. `Filters.Sort` and `setSort()` existed but had no UI,
            // so every library was permanently newest-first.
            val isDefaultSort = filters.sort == VaultViewModel.Filters.Sort.NEWEST
            NeumCircleButton(
                diameter = 34.dp,
                onClick = {
                    val order = VaultViewModel.Filters.Sort.entries
                    val next = order[(filters.sort.ordinal + 1) % order.size]
                    viewModel.setSort(next)
                },
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Sort,
                        contentDescription = "Sort: ${filters.sort.label()}",
                        tint = if (isDefaultSort) palette.textSecondary else palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))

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

        // Pinned folders: one-tap filter chips in pin order (ids of deleted
        // folders resolve to nothing and drop out).
        val pinnedFolders = pinnedFolderIds.mapNotNull { id ->
            folders.firstOrNull { it.id == id }
        }
        if (pinnedFolders.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(pinnedFolders, key = { it.id }) { folder ->
                    NeumChip(
                        label = folder.name,
                        selected = filters.folderId == folder.id,
                        onClick = {
                            viewModel.setFolder(
                                if (filters.folderId == folder.id) null else folder.id,
                            )
                        },
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
        }

        // --- connection problems -----------------------------------------
        val problem: Pair<String, String>? = when {
            !serverConfigured ->
                "Server not set up" to "Add your server address and secret in Settings to start uploading."
            connection is ConnectionStatus.Unauthorized ->
                "Secret rejected" to "The server is reachable but didn't accept your secret. Re-enter it in Settings."
            connection is ConnectionStatus.Broken ->
                "Can't reach your vault" to (connection as ConnectionStatus.Broken).reason
            backup.error != null ->
                "Sync failed" to backup.error.orEmpty()
            else -> null
        }
        if (problem != null) {
            ConnectionBanner(
                title = problem.first,
                detail = problem.second,
                retrying = connection is ConnectionStatus.Checking,
                onRetry = {
                    val c = container
                    scope.launch {
                        if (c != null) {
                            c.connectionStatus.value = ConnectionStatus.Checking
                            c.connectionStatus.value = c.probeConnection()
                        }
                        viewModel.sync()
                    }
                },
                onOpenSettings = onOpenSettings,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }

        // --- downloads ----------------------------------------------------
        // A download can be started from this screen, the viewer or the player,
        // so its progress is driven by the activity-scoped ViewModel and shown
        // here whenever anything is in flight.
        if (downloadBatch.active) {
            DownloadBanner(
                batch = downloadBatch,
                onCancelAll = downloads::cancelAll,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
            )
        }

        val singleEntry = downloadStatuses.entries
            .firstOrNull {
                it.value is DownloadViewModel.Status.Running ||
                    it.value is DownloadViewModel.Status.Paused
            }
        val singleProgress = when (val status = singleEntry?.value) {
            is DownloadViewModel.Status.Running -> status.progress
            is DownloadViewModel.Status.Paused -> status.progress
            else -> null
        }
        if (singleEntry != null && singleProgress != null && !downloadBatch.active) {
            val paused = singleEntry.value is DownloadViewModel.Status.Paused
            DownloadBanner(
                progress = singleProgress,
                paused = paused,
                onCancelAll = downloads::cancelAll,
                onTogglePause = {
                    if (paused) downloads.resume(singleEntry.key) else downloads.pause(singleEntry.key)
                },
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
            )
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

        // Shown even when the list is empty: an upload that fails before the first
        // item lands otherwise reports nothing at all, which is exactly how a
        // silent failure looked.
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
                items.isEmpty() && backup.syncing ->
                    SkeletonGrid(Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                items.isEmpty() -> EmptyVault(onPickFiles = onPickFiles)
                gridMode -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = 210.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        ItemTile(
                            item = item,
                            onClick = {
                                if (selecting) toggleSelection(item.id) else onOpenItem(item.id)
                            },
                            onLongClick = {
                                if (selecting) toggleSelection(item.id) else selectedIds = setOf(item.id)
                            },
                            container = container,
                            selected = item.id in selectedIds,
                        )
                    }
                }

                else -> LazyColumn(
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 6.dp,
                        bottom = 210.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        ItemRow(
                            item = item,
                            onClick = {
                                if (selecting) toggleSelection(item.id) else onOpenItem(item.id)
                            },
                            onLongClick = {
                                if (selecting) toggleSelection(item.id) else selectedIds = setOf(item.id)
                            },
                            container = container,
                            selected = item.id in selectedIds,
                        )
                    }
                }
            }
        }
    }

    // The floating Upload button now lives in the navigation host so every tab has
    // the same one; this screen used to draw its own "+" which the mini player
    // could cover and which the other tabs did not have at all.

    // --- dialogs ------------------------------------------------------------
    actionTarget?.let { item ->
        ItemActionsSheet(
            item = item,
            folders = folders,
            onMove = { folderId ->
                viewModel.moveToFolder(item, folderId)
                actionTarget = null
            },
            onEditTags = {
                tagTarget = item
                actionTarget = null
            },
            onAddToPlaylist = if (item.isAudio) {
                {
                    onAddToPlaylists(item)
                    actionTarget = null
                }
            } else {
                null
            },
            onRename = { name ->
                viewModel.renameItem(item, name)
                actionTarget = null
            },
            onDownload = {
                downloads.download(item)
                actionTarget = null
            },
            onToggleFavorite = {
                val favorite = item.tags.any {
                    it.equals(FAVORITE_TAG, ignoreCase = true)
                }
                val nextTags = if (favorite) {
                    item.tags.filterNot { it.equals(FAVORITE_TAG, ignoreCase = true) }
                } else {
                    item.tags + FAVORITE_TAG
                }
                viewModel.updateTags(item, nextTags)
                actionTarget = null
            },
            onTogglePinned = {
                val pinned = item.tags.any {
                    it.equals(PINNED_TAG, ignoreCase = true)
                }
                val nextTags = if (pinned) {
                    item.tags.filterNot { it.equals(PINNED_TAG, ignoreCase = true) }
                } else {
                    item.tags + PINNED_TAG
                }
                viewModel.updateTags(item, nextTags)
                actionTarget = null
            },
            onDelete = {
                confirmDelete = item
                actionTarget = null
            },
            onDismiss = { actionTarget = null },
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

    if (showBulkDelete) {
        BulkDeleteDialog(
            count = selectedIds.size,
            onConfirm = {
                // Resolve the ids against the live list so a stale selection
                // cannot ask the ViewModel to delete something that is gone.
                items.filter { it.id in selectedIds }.forEach(viewModel::deleteItem)
                selectedIds = emptySet()
                showBulkDelete = false
            },
            onDismiss = { showBulkDelete = false },
        )
    }

    if (showBulkRename) {
        BulkRenameDialog(
            count = selectedIds.size,
            onConfirm = { prefix ->
                // Resolve against the live list (same stale-id guard as delete).
                val chosen = items.filter { it.id in selectedIds }
                chosen.forEach { item ->
                    val newName = (prefix + item.displayName).trim()
                    if (newName.isNotEmpty() && newName != item.displayName) {
                        viewModel.renameItem(item, newName)
                    }
                }
                selectedIds = emptySet()
                showBulkRename = false
            },
            onDismiss = { showBulkRename = false },
        )
    }

    if (showDownloads) {
        DownloadsSheet(
            completed = completedDownloads,
            onDismiss = { showDownloads = false },
            onClear = {
                downloads.clearFinished()
                showDownloads = false
            },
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
            pinnedFolderIds = pinnedFolderIds,
            onTogglePin = { folder ->
                val settings = container?.settings
                if (settings != null) {
                    settings.setFolderPinned(folder.id, folder.id !in pinnedFolderIds)
                    pinnedFoldersVersion++
                }
            },
        )
    }
}

// ---------------------------------------------------------------------
// Home storage strip
// ---------------------------------------------------------------------

/**
 * One-line vault health summary for Home: total size and per-section counts
 * from the unfiltered library, so it stays truthful while filters are active.
 * Favorites are counted from the reserved tag in the encrypted tags blob.
 */
@Composable
private fun HomeStatsStrip(items: List<VaultItem>, lastSyncEpochMs: Long = 0L) {
    if (items.isEmpty()) return
    val palette = NeumTheme.colors
    val totalBytes = remember(items) { items.sumOf { it.sizeBytes } }
    val photos = remember(items) { items.count { it.category == VaultCategory.PHOTOS } }
    val videos = remember(items) { items.count { it.category == VaultCategory.VIDEOS } }
    val music = remember(items) { items.count { it.category == VaultCategory.MUSIC } }
    val files = remember(items) {
        items.count {
            it.category == VaultCategory.DOCS || it.category == VaultCategory.APKS ||
                it.category == VaultCategory.OTHER
        }
    }
    val favorites = remember(items) {
        items.count { item -> item.tags.any { it.equals(FAVORITE_TAG, ignoreCase = true) } }
    }
    val pinned = remember(items) {
        items.count { item -> item.tags.any { it.equals(PINNED_TAG, ignoreCase = true) } }
    }
    val syncedText = if (lastSyncEpochMs > 0L) {
        " \u00b7 synced " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
            .format(java.util.Date(lastSyncEpochMs))
    } else {
        ""
    }
    NeumSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
    ) {
        Text(
            text = "${items.size} items \u00b7 ${formatHomeBytes(totalBytes)} stored \u00b7 " +
                "$photos photos \u00b7 $videos videos \u00b7 $music music \u00b7 $files files" +
                (if (favorites > 0) " \u00b7 $favorites favorites" else "") +
                (if (pinned > 0) " \u00b7 $pinned pinned" else "") + syncedText,
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

private fun formatHomeBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L ->
        String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

/**
 * Continue Watching / Listening row: items with a saved playback position
 * (music controller and video viewer share the one encrypted store),
 * newest first. Empty when nothing is part-way through.
 */
@Composable
private fun ContinueWatchingRow(
    entries: List<Pair<SecureSettings.PlaybackPosition, VaultItem>>,
    onOpenItem: (String) -> Unit,
) {
    if (entries.isEmpty()) return
    val palette = NeumTheme.colors
    Spacer(Modifier.height(8.dp))
    Text(
        text = "Continue",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        color = palette.textPrimary,
        modifier = Modifier.padding(horizontal = 18.dp),
    )
    Spacer(Modifier.height(8.dp))
    LazyRow(
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(entries, key = { it.second.id }) { (pos, item) ->
            NeumSurface(
                modifier = Modifier.width(204.dp),
                shape = RoundedCornerShape(16.dp),
                elevation = 6.dp,
                onClick = { onOpenItem(item.id) },
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = iconFor(item.category),
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { pos.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                        color = palette.accent,
                        trackColor = palette.highlight,
                    )
                    Spacer(Modifier.height(6.dp))
                    val remaining = (pos.durationMs - pos.positionMs).coerceAtLeast(0L)
                    Text(
                        text = "${(pos.fraction * 100).toInt()}% \u00b7 " +
                            VaultItem.formatDuration(remaining) + " left",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
        }
    }
}

/**
 * Recently opened row: the last handful of items the viewer opened,
 * newest first, minus anything already shown in Continue (which carries
 * the stronger resume affordance for playable items).
 */
@Composable
private fun RecentlyOpenedRow(
    entries: List<VaultItem>,
    excludeIds: Set<String>,
    onOpenItem: (String) -> Unit,
    title: String = "Recently opened",
) {
    val visible = entries.filter { it.id !in excludeIds }
    if (visible.isEmpty()) return
    val palette = NeumTheme.colors
    Spacer(Modifier.height(12.dp))
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        color = palette.textPrimary,
        modifier = Modifier.padding(horizontal = 18.dp),
    )
    Spacer(Modifier.height(8.dp))
    LazyRow(
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(visible, key = { it.id }) { item ->
            NeumSurface(
                modifier = Modifier.width(168.dp),
                shape = RoundedCornerShape(16.dp),
                elevation = 6.dp,
                onClick = { onOpenItem(item.id) },
            ) {
                Column(Modifier.padding(12.dp)) {
                    Icon(
                        imageVector = iconFor(item.category),
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.category.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------
// Selection
// ---------------------------------------------------------------------

/**
 * The contextual top bar shown while a selection exists.
 *
 * It replaces the normal header rather than stacking under it: the count is the
 * title while the mode is on, and leaving both meant two header heights of dead
 * space on a phone.
 */
@Composable
private fun SelectionHeader(
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleAll: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit = {},
) {
    val palette = NeumTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 14.dp, top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeumCircleButton(diameter = 38.dp, onClick = onClose) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Leave selection",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = "SELECTED",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
            )
            Text(
                text = if (count == 1) "1 item" else "$count items",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.textPrimary,
            )
        }

        NeumCircleButton(diameter = 38.dp, onClick = onToggleAll) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                    contentDescription = if (allSelected) "Select none" else "Select all",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        NeumCircleButton(diameter = 38.dp, onClick = onRename) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.DriveFileRenameOutline,
                    contentDescription = "Rename selected",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        NeumCircleButton(diameter = 38.dp, onClick = onDelete) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Delete selected",
                    tint = palette.danger,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        NeumCircleButton(diameter = 38.dp, onClick = onDownload) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = "Download selected",
                    tint = palette.accent,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun BulkDeleteDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = NeumTheme.colors
    androidx.compose.material3.AlertDialog(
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
                text = if (count == 1) "Delete 1 file?" else "Delete $count files?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            )
        },
        text = {
            SecureDialogWindow()
            Text(
                text = "Each encrypted blob is removed from the Telegram channel and its index " +
                    "row is deleted. This cannot be undone.",
                style = MaterialTheme.typography.bodySmall,
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onConfirm) {
                Text("Delete all", color = palette.danger)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textTertiary)
            }
        },
    )
}

/**
 * Bulk rename: prepends [prefix] to every selected item's current name.
 * Prefixing (rather than replacing or find/replace) keeps every name
 * unique and predictable — the user always knows the result before
 * confirming. Trimmed on apply; an empty prefix is a no-op.
 */
@Composable
private fun BulkRenameDialog(
    count: Int,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = NeumTheme.colors
    var prefix by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        icon = {
            Icon(
                imageVector = Icons.Outlined.DriveFileRenameOutline,
                contentDescription = null,
                tint = palette.accent,
            )
        },
        title = {
            Text(
                text = if (count == 1) "Rename 1 file" else "Rename $count files",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            )
        },
        text = {
            SecureDialogWindow()
            Column {
                Text(
                    text = "Prefix added to every name, e.g. \u201c2026- \u201d makes " +
                        "\u201cphoto.jpg\u201d into \u201c2026- photo.jpg\u201d.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                onClick = { onConfirm(prefix) },
                enabled = prefix.isNotBlank(),
            ) {
                Text("Rename all", color = palette.accent)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textTertiary)
            }
        },
    )
}

// ---------------------------------------------------------------------
// States
// ---------------------------------------------------------------------

/**
 * Progress for an in-flight download, shown under the header.
 *
 * Two shapes because a batch reports completed/total while a single file reports
 * its own fraction; both need the same slot, the same cancel affordance and the
 * same throughput readout, so they share one composable rather than two that
 * drift apart.
 */
@Composable
private fun DownloadBanner(
    batch: DownloadViewModel.BatchState,
    onCancelAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = when {
        batch.total > 0 -> "Downloading ${batch.completed + 1} of ${batch.total}"
        else -> "Downloading"
    }
    val eta = formatEta(batch.etaSeconds)
    DownloadBanner(
        title = if (batch.pausedCount > 0) "$label · ${batch.pausedCount} paused" else label,
        subtitle = batch.currentName + if (eta.isNotEmpty()) " · $eta" else "",
        fraction = batch.fraction,
        megabytesPerSecond = batch.megabytesPerSecond,
        onCancel = onCancelAll,
        modifier = modifier,
    )
}

@Composable
private fun DownloadBanner(
    progress: VaultDownloader.Progress,
    onCancelAll: () -> Unit,
    modifier: Modifier = Modifier,
    paused: Boolean = false,
    onTogglePause: (() -> Unit)? = null,
) {
    val eta = formatEta(progress.etaSeconds)
    DownloadBanner(
        title = if (paused) "Downloading paused" else "Downloading",
        subtitle = progress.fileName + if (eta.isNotEmpty()) " · $eta" else "",
        fraction = progress.fraction,
        megabytesPerSecond = progress.bytesPerSecond / (1024.0 * 1024.0),
        onCancel = onCancelAll,
        onTogglePause = onTogglePause,
        paused = paused,
        modifier = modifier,
    )
}

@Composable
private fun DownloadBanner(
    title: String,
    subtitle: String,
    fraction: Float,
    megabytesPerSecond: Double,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onTogglePause: (() -> Unit)? = null,
    paused: Boolean = false,
) {
    val palette = NeumTheme.colors
    NeumInset(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = 4.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Download,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${(fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                    )
                }
                Text(
                    text = if (megabytesPerSecond > 0.05) {
                        "$subtitle · ${"%.1f".format(megabytesPerSecond)} MB/s"
                    } else {
                        subtitle
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                // The bar is a Canvas rather than LinearProgressIndicator so it
                // glows with the accent and keeps the inset groove look.
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                ) {
                    val trackHeight = size.height
                    drawRoundRect(
                        color = palette.shadow,
                        cornerRadius = CornerRadius(trackHeight / 2f),
                    )
                    drawRoundRect(
                        color = palette.accent,
                        size = Size(size.width * fraction.coerceIn(0f, 1f), trackHeight),
                        cornerRadius = CornerRadius(trackHeight / 2f),
                    )
                }
            }
            if (onTogglePause != null) {
                Spacer(Modifier.width(6.dp))
                NeumCircleButton(
                    diameter = 30.dp,
                    onClick = onTogglePause,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = if (paused) "Resume download" else "Pause download",
                            tint = palette.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            NeumCircleButton(
                diameter = 30.dp,
                onClick = onCancel,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Cancel download",
                        tint = palette.danger,
                        modifier = Modifier.size(14.dp),
                    )
                }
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

/** Human-readable name for the sort order, used as the button's description. */
private fun VaultViewModel.Filters.Sort.label(): String = when (this) {
    VaultViewModel.Filters.Sort.NEWEST -> "Newest first"
    VaultViewModel.Filters.Sort.OLDEST -> "Oldest first"
    VaultViewModel.Filters.Sort.NAME -> "Name A–Z"
    VaultViewModel.Filters.Sort.SIZE -> "Largest first"
}
