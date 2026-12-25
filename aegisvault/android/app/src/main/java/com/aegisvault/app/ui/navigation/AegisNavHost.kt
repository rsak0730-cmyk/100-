package com.aegisvault.app.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Timeline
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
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
import com.aegisvault.app.core.media.LrcParser
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.di.containerFactory
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.playback.AudioEffects
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.aegisvault.app.ui.components.HeroBackdrop
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.player.MiniPlayer
import com.aegisvault.app.ui.player.NowPlayingScreen
import com.aegisvault.app.ui.player.QueueScreen
import com.aegisvault.app.ui.screens.downloads.DownloadViewModel
import com.aegisvault.app.ui.screens.folders.FoldersScreen
import com.aegisvault.app.ui.screens.music.MusicScreen
import com.aegisvault.app.ui.screens.timeline.UploadTimelineScreen
import com.aegisvault.app.ui.components.UploadFab
import com.aegisvault.app.ui.screens.music.MusicViewModel
import com.aegisvault.app.ui.screens.music.PlaylistScreen
import com.aegisvault.app.ui.screens.settings.SettingsScreen
import com.aegisvault.app.ui.screens.settings.SettingsViewModel
import com.aegisvault.app.ui.screens.trash.TrashScreen
import com.aegisvault.app.ui.screens.trash.TrashViewModel
import com.aegisvault.app.ui.screens.unlock.UnlockScreen
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.screens.vault.ChoiceSheet
import com.aegisvault.app.ui.screens.vault.NamePromptDialog
import com.aegisvault.app.ui.screens.vault.SheetOption
import com.aegisvault.app.ui.screens.vault.VaultScreen
import com.aegisvault.app.ui.screens.vault.VaultViewModel
import com.aegisvault.app.ui.screens.viewer.MediaViewerScreen
import com.aegisvault.app.ui.screens.viewer.ViewerViewModel
import com.aegisvault.app.ui.theme.Motion
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    const val QUEUE = "queue"
    const val TRASH = "trash"
    const val TIMELINE = "timeline"

    const val ARG_ITEM_ID = "itemId"
    const val ARG_PLAYLIST_ID = "playlistId"

    fun viewer(itemId: String) = "$VIEWER/$itemId"
    fun playlist(playlistId: String) = "$PLAYLIST/$playlistId"
}

/** The three primary tabs. */
private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    VAULT(Routes.VAULT, "Vault", Icons.Outlined.VideoLibrary),
    MUSIC(Routes.MUSIC, "Music", Icons.Outlined.LibraryMusic),
    TIMELINE(Routes.TIMELINE, "Uploads", Icons.Outlined.Timeline),
    FOLDERS(Routes.FOLDERS, "Folders", Icons.Outlined.Folder),
}

/** Which name prompt is open. One state, because they are mutually exclusive. */
private enum class CreatePrompt { PLAYLIST, RENAME }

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
 *  - The add-to-playlist sheet and the name prompts live here rather than inside
 *    a destination: both the vault and the music tab open them, and a sheet that
 *    closed when the user navigated would lose the track it was holding.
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
    val activity = LocalContext.current as? Activity

    val unlockState by unlockViewModel.state.collectAsStateWithLifecycle()
    val playbackState by container.playback.state.collectAsStateWithLifecycle()

    // `effects` is null until the service publishes a session. Collect from a
    // stable flow so the composable does not have to handle a null source; the
    // sheet simply reports "unsupported" until the session arrives.
    // `playback.effects` is a plain volatile field set by the service, so there is
    // nothing to recompose on. Snapshot it on each playback state emission — the
    // same tick that already drives this screen — which is frequent enough that
    // the FX chip appears as soon as a session exists.
    val effects = container.playback.effects
    val effectsState by (effects?.state ?: flowOf(AudioEffects.State(supported = false)))
        .collectAsStateWithLifecycle(AudioEffects.State(supported = false))

    /**
     * Parses the `.lrc` next to the current track, if the downloader stored one.
     *
     * Parsed off the main thread and keyed on the track id: an LRC file is small
     * but parsing it on every position update (four times a second) would be
     * wasteful, so this only re-parses when the track changes.
     */
    val items by container.repository.items.collectAsStateWithLifecycle(emptyList())

    val lyrics: LrcParser.Lyrics? by produceState<LrcParser.Lyrics?>(
        initialValue = null,
        key1 = playbackState.currentMediaId,
    ) {
        value = withContext(Dispatchers.IO) {
            val id = playbackState.currentMediaId ?: return@withContext null
            val track = items.firstOrNull { it.id == id } ?: return@withContext null
            // Lyrics are only available for tracks the user has downloaded; a
            // stream has no companion file to read.
            val cached = container.mediaCache.cachedFileFor(track.id) ?: return@withContext null
            val lrc = LrcParser.findFor(cached) ?: return@withContext null
            runCatching { LrcParser.parseFile(lrc) }.getOrNull()
        }
    }

    // The graph keys off this one flag in both directions: it is the start
    // destination, it gates the chrome, and it drives the navigation to and
    // from the lock screen below.
    val unlocked = unlockState.unlocked

    // One MusicViewModel for the whole graph, not one per destination. The music
    // tab, the playlist screen and the add-to-playlist picker all read the same
    // playlist list and the same playlist-tracks cache; two instances meant two
    // copies of that cache and a picker that could not see a playlist created a
    // moment earlier.
    val musicViewModel: MusicViewModel =
        viewModel(factory = containerFactory(container) { MusicViewModel(it) })
    val playlists by musicViewModel.playlists.collectAsStateWithLifecycle()

    // The shared playlist picker. Playlists belong to the music side, so the
    // sheet lives here once and both the Music tab and the vault open it with
    // the item they want filed.
    var playlistTarget by remember { mutableStateOf<VaultItem?>(null) }
    var playlistPendingFor by remember { mutableStateOf<VaultItem?>(null) }
    var renameTargetId by remember { mutableStateOf<String?>(null) }

    // Which name prompt is open. One state instead of a boolean per prompt:
    // "new playlist" and "rename playlist" share a dialog and can never
    // legitimately be open at the same time.
    var createPrompt by remember { mutableStateOf<CreatePrompt?>(null) }

    // The controller's timeline is a plain list, so joining it against the
    // domain map is cheap enough to do on every playback emission.
    val queueDomain by container.playback.queueItems.collectAsStateWithLifecycle()
    val queueItems = remember(playbackState.mediaItems, queueDomain) {
        playbackState.mediaItems.mapNotNull { queueDomain[it.mediaId] }
            .associateBy { it.id }
    }

    // Connect to the media service as soon as the vault is open.
    LaunchedEffect(unlocked) {
        if (unlocked) container.playback.connect()
    }

    // ---- backend warmth ---------------------------------------------------
    // Wake the Render instance while the user is still on the lock screen, so
    // the cold start overlaps with them entering a PIN instead of stalling the
    // first list load afterwards.
    WakeOnLockScreen(
        enabled = !unlocked,
        ping = { container.repository.ping() },
    )

    // Keep it awake only while something is actually running. An idle vault on
    // screen does not need the backend, and pinging anyway would hold a free
    // instance up all day for nothing.
    //
    // Playback drives this flag because the player is the one long-lived
    // operation owned here. Uploads and downloads are scoped to the vault
    // destination, which pings through its own DownloadViewModel and only exists
    // while that screen is composed — so they never outlive this gate.
    KeepServerAwake(
        active = unlocked && playbackState.isPlaying,
        ping = { container.repository.ping() },
    )

    // Locking must *navigate*, not just flip a flag.
    //
    // Nothing used to move the graph back to the lock screen: `lock()` cleared
    // the session and the bottom bar hid itself, but the vault destination and
    // its back stack stayed mounted, so the decrypted list stayed on screen. The
    // BackHandler on the lock route is the second half of this — once locked,
    // Back can only leave the task.
    LaunchedEffect(unlocked) {
        if (!unlocked) {
            navController.navigate(Routes.UNLOCK) {
                popUpTo(navController.graph.id) { inclusive = true }
            }
        }
    }

    // One request per unlock, after the vault is actually open. Asking any
    // earlier would race the key derivation, and asking on every recomposition
    // would nag after the user has already declined once.
    val notificationPermission = rememberNotificationPermissionState()
    LaunchedEffect(unlocked) {
        if (unlocked) notificationPermission.requestIfNeeded()
    }

    // Bring the user to the vault when files arrive from outside.
    //
    // This deliberately does *not* call `onConsumeSharedUris()`. It used to, and
    // that was the bug: consume clears the list, so the vault screen's own effect
    // (which reads the same list to start the upload) always saw an empty list and
    // uploads silently did nothing. The vault screen is the single consumer, and it
    // clears the list only after handing the URIs to the upload queue.
    LaunchedEffect(sharedUris) {
        // Only move to the Vault when the user is somewhere else. Re-navigating
        // with popUpTo(inclusive) while already on it destroyed the destination
        // that was in the middle of starting the upload, so picked files were
        // dropped without a trace.
        val here = navController.currentDestination?.route
        if (sharedUris.isNotEmpty() && unlockState.unlocked && here != Routes.VAULT) {
            navController.navigate(Routes.VAULT) {
                popUpTo(Routes.VAULT) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val showChrome = unlockState.unlocked &&
        currentRoute != Routes.NOW_PLAYING &&
        currentRoute != Routes.QUEUE &&
        currentRoute != Routes.SETTINGS &&
        !currentRoute.orEmpty().startsWith(Routes.VIEWER)

    // The backdrop wraps the whole graph, so every destination inherits the same
    // artwork without any screen needing to know about it. A screen that wants a
    // plain surface just paints over it, which is why this is a Box and not a
    // theme-level background.
    HeroBackdrop(modifier = modifier) {
        NavHost(
            navController = navController,
            startDestination = if (unlockState.unlocked) Routes.VAULT else Routes.UNLOCK,
            modifier = Modifier.fillMaxSize(),
        ) {
            // --- unlock ---------------------------------------------------
            composable(Routes.UNLOCK) {
                // While locked, Back must leave the app rather than pop a back
                // stack entry. There is nothing behind the lock screen that the
                // user is allowed to see, so popping into anything is wrong by
                // construction; moving the task to the back is what every
                // banking app does, and it keeps the vault in memory so the
                // next launch re-locks instead of starting cold.
                BackHandler(enabled = true) { activity?.moveTaskToBack(true) }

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
                val vaultViewModel: VaultViewModel = viewModel(factory = containerFactory(container) { VaultViewModel(it) })
                val downloads: DownloadViewModel = viewModel(factory = containerFactory(container) { DownloadViewModel(it) })

                // The activity owns this ViewModel too, so a lock/unlock cycle
                // does not strand a pending delete-original request.
                //
                // This is the only place shared files are consumed. Handing the
                // URIs to the queue and clearing the list in the same effect means
                // a recomposition cannot enqueue the same batch twice.
                LaunchedEffect(sharedUris) {
                    if (sharedUris.isNotEmpty()) {
                        vaultViewModel.uploadUris(sharedUris.map(android.net.Uri::parse))
                        onConsumeSharedUris()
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
                    onOpenTrash = { navController.navigate(Routes.TRASH) },
                    container = container,
                    onAddToPlaylists = { item -> playlistTarget = item },
                )
            }

            // --- music ----------------------------------------------------
            composable(Routes.MUSIC) {
                val tracks by musicViewModel.tracks.collectAsStateWithLifecycle()

                MusicScreen(
                    tracks = tracks,
                    playlists = playlists,
                    currentTrackId = playbackState.currentMediaId,
                    isPlaying = playbackState.isPlaying,
                    onPlayTrack = musicViewModel::playTrack,
                    onShuffleAll = musicViewModel::shuffleAll,
                    onCreatePlaylist = { createPrompt = CreatePrompt.PLAYLIST },
                    onOpenPlaylist = { playlist -> navController.navigate(Routes.playlist(playlist.id)) },
                    onTrackLongPress = { track -> playlistTarget = track },
                )
            }

            composable(
                route = "${Routes.PLAYLIST}/{${Routes.ARG_PLAYLIST_ID}}",
                arguments = listOf(navArgument(Routes.ARG_PLAYLIST_ID) { type = NavType.StringType }),
            ) { entry ->
                val playlistId = entry.arguments?.getString(Routes.ARG_PLAYLIST_ID).orEmpty()
                val playlist = playlists.firstOrNull { it.id == playlistId }
                if (playlist != null) {
                    PlaylistScreen(
                        playlist = playlist,
                        viewModel = musicViewModel,
                        onBack = { navController.popBackStack() },
                        onRename = {
                            renameTargetId = playlist.id
                            createPrompt = CreatePrompt.RENAME
                        },
                        onDelete = {
                            musicViewModel.deletePlaylist(playlist.id)
                            navController.popBackStack()
                        },
                    )
                }
            }

            // --- queue ----------------------------------------------------
            composable(Routes.QUEUE) {
                QueueScreen(
                    state = playbackState,
                    items = queueItems,
                    onBack = { navController.popBackStack() },
                    onJumpTo = container.playback::seekToQueueIndex,
                    onRemove = container.playback::removeFromQueue,
                    onMove = container.playback::moveInQueue,
                )
            }

            // --- trash ----------------------------------------------------
            composable(Routes.TRASH) {
                val trashViewModel: TrashViewModel = viewModel { TrashViewModel(container) }
                TrashScreen(
                    viewModel = trashViewModel,
                    onBack = { navController.popBackStack() },
                )
            }

            // --- folders --------------------------------------------------
            // --- uploads timeline -----------------------------------------
            composable(Routes.TIMELINE) {
                UploadTimelineScreen(
                    tracker = container.uploadTracker,
                    onPickFiles = onRequestPickFiles,
                )
            }

            composable(Routes.FOLDERS) {
                FoldersScreen(
                    container = container,
                    onBack = { navController.popBackStack() },
                )
            }

            // --- settings -------------------------------------------------
            composable(Routes.SETTINGS) {
                val settingsViewModel: SettingsViewModel = viewModel(factory = containerFactory(container) { SettingsViewModel(it) })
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
                    val viewerViewModel: ViewerViewModel = viewModel(factory = containerFactory(container) { ViewerViewModel(it) })
                    val downloads: DownloadViewModel = viewModel(factory = containerFactory(container) { DownloadViewModel(it) })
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
                val downloads: DownloadViewModel = viewModel(factory = containerFactory(container) { DownloadViewModel(it) })
                val statuses by downloads.statuses.collectAsStateWithLifecycle()

                // Shares the graph-scope collection rather than subscribing a
                // second time: two collectors of the same Room flow is two queries
                // per change for identical data.
                val vaultItems = items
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
                    onOpenQueue = { navController.navigate(Routes.QUEUE) },
                    effects = effects,
                    effectsState = effectsState,
                    lyrics = lyrics,
                    positionMs = playbackState.positionMs,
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

                // One floating Upload button for every tab. It sits in the same stack as the
                // mini player and the tab bar, so neither can ever cover it (the old "+" was
                // drawn by the Vault screen alone, 104 dp up, and hid behind the player).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 18.dp, bottom = 10.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    UploadFab(
                        activeCount = container.uploadTracker.entries
                            .collectAsStateWithLifecycle().value.count { it.isActive },
                        onClick = onRequestPickFiles,
                    )
                }

                BottomBar(
                    currentRoute = currentRoute,
                    uploadingCount = container.uploadTracker.entries
                        .collectAsStateWithLifecycle().value.count { it.isActive },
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

        // --- shared playlist picker -------------------------------------
        // Hosted above both the vault and the music tab, because a track can be
        // filed into a playlist from either one and there is only one playlist
        // list to choose from.
        playlistTarget?.let { item ->
            ChoiceSheet(
                title = "Add to playlist",
                options = playlists.map { playlist ->
                    SheetOption(
                        id = playlist.id,
                        label = playlist.name,
                        supporting = "${playlist.trackCount} tracks",
                        icon = Icons.Outlined.LibraryMusic,
                        selected = item.playlistId == playlist.id,
                    )
                },
                onSelect = { playlistId ->
                    musicViewModel.addToPlaylist(item, playlistId)
                    playlistTarget = null
                },
                onDismiss = { playlistTarget = null },
                footnote = if (playlists.isEmpty()) {
                    "No playlists yet. Create one here, then add this track to it."
                } else {
                    "The track stays in the vault; a playlist is only a grouping."
                },
                createLabel = "New",
                onCreate = {
                    playlistPendingFor = item
                    playlistTarget = null
                    createPrompt = CreatePrompt.PLAYLIST
                },
            )
        }

        when (createPrompt) {
            CreatePrompt.PLAYLIST -> NamePromptDialog(
                title = "New playlist",
                label = "Playlist name",
                confirmLabel = "Create",
                onConfirm = { name ->
                    // If the prompt came from "Add to playlist", the new list is
                    // where the track was headed: the user opened the sheet to
                    // file this track and then had to make a list first, so
                    // creating it should finish the job they started.
                    val pendingItem = playlistPendingFor
                    musicViewModel.createPlaylist(name) { playlistId ->
                        if (pendingItem != null) {
                            musicViewModel.addToPlaylist(pendingItem, playlistId)
                        }
                    }
                    playlistPendingFor = null
                    createPrompt = null
                },
                onDismiss = {
                    playlistPendingFor = null
                    createPrompt = null
                },
            )

            CreatePrompt.RENAME -> {
                val playlist = playlists.firstOrNull { it.id == renameTargetId }
                if (playlist == null) {
                    createPrompt = null
                } else {
                    NamePromptDialog(
                        title = "Rename playlist",
                        label = "Playlist name",
                        initial = playlist.name,
                        confirmLabel = "Save",
                        onConfirm = { name ->
                            musicViewModel.renamePlaylist(playlist.id, name)
                            createPrompt = null
                        },
                        onDismiss = { createPrompt = null },
                    )
                }
            }

            null -> Unit
        }
    }
}

@Composable
private fun BottomBar(
    currentRoute: String?,
    uploadingCount: Int,
    onSelect: (Tab) -> Unit,
    onSettings: () -> Unit,
    onLock: () -> Unit,
) {
    val palette = NeumTheme.colors
    val tabs = Tab.entries
    val selectedIndex = tabs.indexOfFirst { it.route == currentRoute }

    // Where the liquid indicator should sit, in fractions of the row. Derived from
    // the index rather than from measured positions so the spring can be seeded
    // before the first layout — a pill that jumps into place on open reads as a
    // glitch, not as liquid.
    val target = if (selectedIndex < 0) 0f else (selectedIndex + 0.5f) / (tabs.size + 2)

    // AnimateFloatAsState with a spring is integrated against elapsed time, so the
    // deformation is the same on a 60 Hz and a 165 Hz panel; only the sampling
    // improves. `Motion.liquid` is deliberately under-damped so the blob overshoots
    // and settles instead of sliding.
    val position by animateFloatAsState(
        targetValue = target,
        animationSpec = Motion.liquid(),
        label = "liquidPill",
    )

    NeumSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
        elevation = 14.dp,
        sheen = true,
    ) {
        Box(Modifier.fillMaxWidth()) {
            // The indicator is drawn *behind* the items, as a soft accent pool. It is
            // not a filled pill with a hard edge: a hard shape competing with the
            // neomorphic wells is what made the old selection unreadable, so this is
            // a radial bloom that fades before it reaches the next tab.
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                val cx = size.width * position
                val radius = size.height * 0.95f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.accent.copy(alpha = 0.26f),
                            palette.accent.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(cx, size.height / 2f),
                        radius = radius * 2.1f,
                    ),
                    radius = radius * 2.1f,
                    center = Offset(cx, size.height / 2f),
                )
            }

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
                        badge = if (tab == Tab.TIMELINE) uploadingCount else 0,
                        onClick = { onSelect(tab) },
                    )
                }
                BarAction(Icons.Outlined.Settings, "Settings", onClick = onSettings)
                BarAction(Icons.Outlined.Lock, "Lock", onClick = onLock)
            }
        }
    }
}

@Composable
private fun RowScope.BarItem(tab: Tab, selected: Boolean, badge: Int, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    // Width was a hard 64.dp. Three tabs plus two 46.dp actions is 284.dp of
    // fixed width before any padding in a `SpaceEvenly` row, which overflowed on
    // a 320dp-wide screen and clipped the last action. `weight(1f)` shares the
    // row instead. Height was a hard 46.dp while the content is a 17.dp icon
    // plus a text line, so at a 200% font scale the label spilled out of the
    // pill and overlapped the screen edge.
    NeumSurface(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 46.dp),
        shape = RoundedCornerShape(14.dp),
        elevation = if (selected) 3.dp else 6.dp,
        backgroundColor = if (selected) palette.base else palette.surface,
        state = if (selected) com.aegisvault.app.ui.theme.NeumState.Inset else null,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.label,
                    tint = if (selected) palette.accent else palette.textTertiary,
                    modifier = Modifier.size(17.dp),
                )
                // A pulsing dot while files are uploading, so the tab announces work
                // that is happening even when it is not the one on screen.
                if (badge > 0) {
                    val pulse by androidx.compose.animation.core.rememberInfiniteTransition(label = "badge")
                        .animateFloat(
                            initialValue = 0.7f,
                            targetValue = 1.15f,
                            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                androidx.compose.animation.core.tween(650),
                                androidx.compose.animation.core.RepeatMode.Reverse,
                            ),
                            label = "badge-pulse",
                        )
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 5.dp, y = (-3).dp)
                            .size(9.dp)
                            .scale(pulse)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(palette.accent),
                    )
                }
            }
            Text(
                text = tab.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) palette.accent else palette.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.size(46.dp),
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
