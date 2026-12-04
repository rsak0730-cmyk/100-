package com.aegisvault.app.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.player.MiniPlayer
import com.aegisvault.app.ui.player.NowPlayingScreen
import com.aegisvault.app.ui.screens.downloads.DownloadViewModel
import com.aegisvault.app.ui.screens.folders.FoldersScreen
import com.aegisvault.app.ui.screens.music.MusicScreen
import com.aegisvault.app.ui.screens.music.MusicViewModel
import com.aegisvault.app.ui.screens.music.PlaylistScreen
import com.aegisvault.app.ui.screens.settings.SettingsScreen
import com.aegisvault.app.ui.screens.settings.SettingsViewModel
import com.aegisvault.app.ui.screens.unlock.UnlockScreen
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.screens.vault.VaultScreen
import com.aegisvault.app.ui.screens.vault.VaultViewModel
import com.aegisvault.app.ui.screens.viewer.MediaViewerScreen
import com.aegisvault.app.ui.screens.viewer.ViewerViewModel
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.ThemeMode
import kotlinx.coroutines.launch

/** Route names. Kept as constants so a typo is a compile error, not a crash. */
object Routes {
    const val UNLOCK = "unlock"
    const val VAULT = "vault"
    const val MUSIC = "music"
    const val SETTINGS = "settings"
    const val FOLDERS = "folders"
    const val NOW_PLAYING = "now_playing"
    const val VIEWER = "viewer"
    const val PLAYLIST = "playlist"

    const val ARG_ITEM_ID = "itemId"
    const val ARG_PLAYLIST_ID = "playlistId"

    fun viewer(itemId: String) = "$VIEWER/$itemId"
    fun playlist(playlistId: String) = "$PLAYLIST/$playlistId"
}

/** The three primary tabs. */
private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    VAULT(Routes.VAULT, "Vault", Icons.Outlined.VideoLibrary),
    MUSIC(Routes.MUSIC, "Music", Icons.Outlined.LibraryMusic),
    FOLDERS(Routes.FOLDERS, "Folders", Icons.Outlined.Folder),
}

/**
 * The whole navigation graph.
 *
 * Structure notes that matter:
 *  - Unlock and the main tabs are separate destinations, so leaving the vault is
 *    a real navigation (the ViewModels are cleared), not a dialog.
 *  - The mini player and bottom bar are drawn *outside* the NavHost so they do
 *    not animate during page transitions and the mini player keeps playing.
 *  - The now-playing screen is a full destination rather than a sheet, because it
 *    has its own download action and needs the full height.
 */
@Composable
fun AegisNavHost(
    container: AppContainer,
    unlockViewModel: UnlockViewModel,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onBiometricRequest: () -> Unit,
    onRequestPickFiles: () -> Unit,
    sharedUris: List<String>,
    onConsumeSharedUris: () -> Unit,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val palette = NeumTheme.colors
    val scope = rememberCoroutineScope()

    val unlockState by unlockViewModel.state.collectAsStateWithLifecycle()
    val playbackState by container.playback.state.collectAsStateWithLifecycle()

    // Connect to the media service as soon as the vault is open.
    LaunchedEffect(unlockState.unlocked) {
        if (unlockState.unlocked) container.playback.connect()
    }

    // Push shared files into the vault's upload queue exactly once.
    LaunchedEffect(sharedUris) {
        if (sharedUris.isNotEmpty()) {
            navController.navigate(Routes.VAULT) {
                popUpTo(Routes.VAULT) { inclusive = true }
            }
            onConsumeSharedUris()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val showChrome = unlockState.unlocked &&
        currentRoute != Routes.NOW_PLAYING &&
        currentRoute != Routes.SETTINGS &&
        !currentRoute.orEmpty().startsWith(Routes.VIEWER)

    Box(modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = if (unlockState.unlocked) Routes.VAULT else Routes.UNLOCK,
            modifier = Modifier.fillMaxSize(),
        ) {
            // --- unlock ---------------------------------------------------
            composable(Routes.UNLOCK) {
                UnlockScreen(
                    state = unlockState,
                    onSubmitPin = unlockViewModel::unlockWithPin,
                    onConfirmSetup = { pin, confirm ->
                        if (pin == confirm) unlockViewModel.createVault(pin)
                        else unlockViewModel.showError("The two PINs do not match")
                    },
                    onBiometric = onBiometricRequest,
                )
                LaunchedEffect(unlockState.unlocked) {
                    if (unlockState.unlocked) {
                        navController.navigate(Routes.VAULT) {
                            popUpTo(Routes.UNLOCK) { inclusive = true }
                        }
                    }
                }
            }

            // --- vault ----------------------------------------------------
            composable(Routes.VAULT) {
                val vaultViewModel: VaultViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        VaultViewModel(container)
                    },
                )
                val downloads: DownloadViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        DownloadViewModel(container)
                    },
                )

                LaunchedEffect(sharedUris) {
                    if (sharedUris.isNotEmpty()) {
                        vaultViewModel.uploadUris(sharedUris.map(android.net.Uri::parse))
                    }
                }

                VaultScreen(
                    viewModel = vaultViewModel,
                    downloads = downloads,
                    onOpenItem = { id -> navController.navigate(Routes.viewer(id)) },
                    onPickFiles = onRequestPickFiles,
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                    onLock = { unlockViewModel.lock() },
                    onManageFolders = { navController.navigate(Routes.FOLDERS) },
                )
            }

            // --- music ----------------------------------------------------
            composable(Routes.MUSIC) {
                val musicViewModel: MusicViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        MusicViewModel(container)
                    },
                )
                val tracks by musicViewModel.tracks.collectAsStateWithLifecycle()
                val playlists by musicViewModel.playlists.collectAsStateWithLifecycle()

                MusicScreen(
                    tracks = tracks,
                    playlists = playlists,
                    currentTrackId = playbackState.currentMediaId,
                    isPlaying = playbackState.isPlaying,
                    onPlayTrack = musicViewModel::playTrack,
                    onShuffleAll = musicViewModel::shuffleAll,
                    onCreatePlaylist = { musicViewModel.createPlaylist("Playlist ${playlists.size + 1}") },
                    onOpenPlaylist = { playlist -> navController.navigate(Routes.playlist(playlist.id)) },
                )
            }

            composable(
                route = "${Routes.PLAYLIST}/{${Routes.ARG_PLAYLIST_ID}}",
                arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.StringType }),
            ) { entry ->
                val playlistId = entry.arguments?.getString(Routes.ARG_PLAYLIST_ID).orEmpty()
                val musicViewModel: MusicViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        MusicViewModel(container)
                    },
                )
                val playlists by musicViewModel.playlists.collectAsStateWithLifecycle()
                val playlist = playlists.firstOrNull { it.id == playlistId }
                if (playlist != null) {
                    PlaylistScreen(
                        playlist = playlist,
                        viewModel = musicViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }

            // --- folders --------------------------------------------------
            composable(Routes.FOLDERS) {
                FoldersScreen(
                    container = container,
                    onBack = { navController.popBackStack() },
                )
            }

            // --- settings -------------------------------------------------
            composable(Routes.SETTINGS) {
                val settingsViewModel: SettingsViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        SettingsViewModel(container)
                    },
                )
                SettingsScreen(
                    viewModel = settingsViewModel,
                    themeMode = themeMode,
                    onSelectTheme = onSelectTheme,
                    keyFingerprint = SettingsViewModel.fingerprint(
                        container.session.keysOrNull()?.vaultKey,
                    ),
                    onBack = { navController.popBackStack() },
                    onLockNow = {
                        unlockViewModel.lock()
                        navController.popBackStack()
                    },
                )
            }

            // --- viewer ---------------------------------------------------
            composable(
                route = "${Routes.VIEWER}/{${Routes.ARG_ITEM_ID}}",
                arguments = listOf(navArgument(Routes.ARG_ITEM_ID) { type = NavType.StringType }),
            ) { entry ->
                val itemId = entry.arguments?.getString(Routes.ARG_ITEM_ID).orEmpty()
                val item: VaultItem? = rememberItemById(container, itemId)

                if (item != null) {
                    val viewerViewModel: ViewerViewModel = viewModel(
                        factory = androidx.lifecycle.ViewModelProvider.Factory {
                            ViewerViewModel(container)
                        },
                    )
                    val downloads: DownloadViewModel = viewModel(
                        factory = androidx.lifecycle.ViewModelProvider.Factory {
                            DownloadViewModel(container)
                        },
                    )
                    MediaViewerScreen(
                        item = item,
                        container = container,
                        viewModel = viewerViewModel,
                        downloads = downloads,
                        onClose = { navController.popBackStack() },
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "This item is no longer available",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                        )
                    }
                }
            }

            // --- now playing ----------------------------------------------
            composable(Routes.NOW_PLAYING) {
                val downloads: DownloadViewModel = viewModel(
                    factory = androidx.lifecycle.ViewModelProvider.Factory {
                        DownloadViewModel(container)
                    },
                )
                val statuses by downloads.statuses.collectAsStateWithLifecycle()

                val vaultItems by container.repository.items
                    .collectAsStateWithLifecycle(initialValue = emptyList())
                val currentId = playbackState.currentMediaId
                val current = currentId?.let { id -> vaultItems.firstOrNull { it.id == id } }
                val status = currentId?.let(statuses::get) ?: DownloadViewModel.Status.Idle

                NowPlayingScreen(
                    state = playbackState,
                    artworkUri = playbackState.artworkUri,
                    isDownloaded = status is DownloadViewModel.Status.Done,
                    downloadProgress = (status as? DownloadViewModel.Status.Running)
                        ?.progress?.fraction,
                    onBack = { navController.popBackStack() },
                    onPlayPause = container.playback::togglePlayPause,
                    onNext = container.playback::next,
                    onPrevious = container.playback::previous,
                    onShuffle = container.playback::toggleShuffle,
                    onRepeat = container.playback::cycleRepeat,
                    onSeek = container.playback::seekToFraction,
                    onDownload = {
                        // The track on the deck is resolved through the live Room
                        // flow, so a rename or playlist move cannot leave a stale
                        // item pointing at the wrong message id.
                        if (current != null) downloads.download(current)
                    },
                    onOpenQueue = {
                        navController.navigate(Routes.MUSIC) {
                            popUpTo(Routes.VAULT) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
        }

        // --- chrome -------------------------------------------------------
        AnimatedVisibility(
            visible = showChrome,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                if (playbackState.hasTrack) {
                    MiniPlayer(
                        state = playbackState,
                        onExpand = { navController.navigate(Routes.NOW_PLAYING) },
                        onPlayPause = container.playback::togglePlayPause,
                        onNext = container.playback::next,
                    )
                    Spacer(Modifier.height(8.dp))
                }

                BottomBar(
                    currentRoute = currentRoute,
                    onSelect = { tab ->
                        scope.launch {
                            navController.navigate(tab.route) {
                                popUpTo(Routes.VAULT) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    },
                    onSettings = { navController.navigate(Routes.SETTINGS) },
                    onLock = { unlockViewModel.lock() },
                )
            }
        }
    }
}

@Composable
private fun BottomBar(
    currentRoute: String?,
    onSelect: (Tab) -> Unit,
    onSettings: () -> Unit,
    onLock: () -> Unit,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
        elevation = 14.dp,
        sheen = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { tab ->
                BarItem(
                    tab = tab,
                    selected = currentRoute == tab.route,
                    onClick = { onSelect(tab) },
                )
            }
            BarAction(Icons.Outlined.Settings, "Settings", onClick = onSettings)
            BarAction(Icons.Outlined.Lock, "Lock", onClick = onLock)
        }
    }
}

@Composable
private fun BarItem(tab: Tab, selected: Boolean, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier
            .width(64.dp)
            .height(46.dp),
        shape = RoundedCornerShape(14.dp),
        elevation = if (selected) 3.dp else 6.dp,
        backgroundColor = if (selected) palette.base else palette.surface,
        state = if (selected) com.aegisvault.app.ui.theme.NeumState.Inset else null,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                tint = if (selected) palette.accent else palette.textTertiary,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = tab.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) palette.accent else palette.textTertiary,
            )
        }
    }
}

@Composable
private fun BarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier
            .width(46.dp)
            .height(46.dp),
        shape = RoundedCornerShape(14.dp),
        elevation = 6.dp,
        onClick = onClick,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = palette.textTertiary,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/**
 * Resolves an item by id from the live Room flow.
 *
 * A one-shot fetch would go stale if the item were renamed or deleted while the
 * viewer was open, and re-fetching the whole list in the composable is fine at
 * vault granularity (hundreds of rows, decrypted names already cached).
 */
@Composable
private fun rememberItemById(container: AppContainer, itemId: String): VaultItem? {
    val items by container.repository.items.collectAsStateWithLifecycle(initialValue = emptyList())
    return items.firstOrNull { it.id == itemId }
}
