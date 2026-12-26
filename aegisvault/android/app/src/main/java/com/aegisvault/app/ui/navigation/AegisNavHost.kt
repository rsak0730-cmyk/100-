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
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.aegisvault.app.ui.components.HeroBackdrop
import com.aegisvault.app.ui.player.MiniPlayer
import com.aegisvault.app.ui.player.NowPlayingScreen
import com.aegisvault.app.ui.player.QueueScreen
import com.aegisvault.app.ui.screens.downloads.DownloadCenterScreen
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
import com.aegisvault.app.ui.screens.entry.TeleVaultIntroHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aegisvault.app.ui.screens.profile.ProfileScreen
import com.aegisvault.app.ui.screens.profile.ProfileViewModel
import android.os.SystemClock
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aegisvault.app.ui.screens.applock.AppLockInviteAccumulator
import com.aegisvault.app.ui.screens.applock.AppLockInviteSheet
import com.aegisvault.app.ui.screens.applock.AppLockSetupDialog
import com.aegisvault.app.ui.screens.applock.AppLockDialogMode
import com.aegisvault.app.ui.screens.applock.appLockInviteDue
import kotlinx.coroutines.delay

/** Route names. Kept as constants so a typo is a compile error, not a crash. */
/** Two-letter avatar monogram from display name, else email, else "T". */
private fun profileInitials(user: com.aegisvault.app.auth.AuthUser?): String {
    val source = user?.displayName?.trim().takeIf { !it.isNullOrEmpty() }
        ?: user?.email?.substringBefore('@')?.trim().takeIf { !it.isNullOrEmpty() }
        ?: return "T"
    val parts = source.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "T"
    val initials = if (parts.size >= 2) {
        "${parts[0].first()}${parts[1].first()}"
    } else {
        parts[0].take(2)
    }
    return initials.uppercase()
}

object Routes {
    const val UNLOCK = "unlock"
    /** Home: the smart dashboard + library hub (route name kept for saved state). */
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
    const val DOWNLOAD = "download"
    const val PROFILE = "profile"

    const val ARG_ITEM_ID = "itemId"
    const val ARG_PLAYLIST_ID = "playlistId"

    fun viewer(itemId: String) = "$VIEWER/$itemId"
    fun playlist(playlistId: String) = "$PLAYLIST/$playlistId"
}

/** The three primary tabs. Music, Folders, Settings, Trash and Lock stay
 * reachable from Home (header buttons / library rows) but are not tabs. */
private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    HOME(Routes.VAULT, "Home", Icons.Outlined.Home),
    UPLOAD(Routes.TIMELINE, "Upload", Icons.Outlined.CloudUpload),
    DOWNLOAD(Routes.DOWNLOAD, "Download", Icons.Outlined.Download),
}

/** What the Upload center's picker chips ask the system for. */
enum class PickKind { PHOTOS, VIDEOS, AUDIO, DOCUMENTS, FOLDER, ANY }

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
    onRequestPickKind: (PickKind) -> Unit = { onRequestPickFiles() },
    sharedUris: List<String>,
    onConsumeSharedUris: () -> Unit,
    externalTab: String? = null,
    onConsumeExternalTab: () -> Unit = {},
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val palette = NeumTheme.colors
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current as? Activity

    val unlockState by unlockViewModel.state.collectAsStateWithLifecycle()
    val playbackState by container.playback.state.collectAsStateWithLifecycle()

    // Liquid sign-in gate: while active (mandatory post-migration, or demo
    // preview) and unauthenticated, the auth flow replaces the whole nav
    // host. After sign-in the existing PIN unlock still stands in front of
    // the vault — authentication identifies the user, it unlocks nothing.
    val vaultSettings by container.settings.state.collectAsStateWithLifecycle()
    val authState by container.authViewModel.state.collectAsStateWithLifecycle()

    // First-launch intro (welcome + onboarding), in front of every other gate.
    // decideIntro keeps established installs out of it entirely: completed
    // intros, live/pending sessions, and pre-intro installs that already
    // configured their server (apiSecret set) all skip straight to the flow
    // they had before. SKIP also persists completion once, so the check
    // runs a single time per install. Settings can replay the tour.
    var replayIntro by remember { mutableStateOf(false) }
    val showIntro = decideIntro(
        onboardingCompleted = vaultSettings.introCompleted,
        existingVaultSignal = vaultSettings.apiSecret.isNotBlank(),
        authenticatedOrPending = authState.authenticated || authState.user != null,
        replay = replayIntro,
    ) == IntroDecision.SHOW
    LaunchedEffect(showIntro, vaultSettings.introCompleted) {
        if (!showIntro && !vaultSettings.introCompleted) {
            container.settings.setIntroCompleted(true)
        }
    }
    if (showIntro) {
        TeleVaultIntroHost(
            isReplay = replayIntro,
            onFinished = {
                container.settings.setIntroCompleted(true)
                replayIntro = false
            },
            onCancelReplay = { replayIntro = false },
            modifier = modifier,
        )
        return
    }

    if ((vaultSettings.authGateMandatory || vaultSettings.liquidAuthPreview) &&
        !authState.authenticated
    ) {
        com.aegisvault.app.ui.screens.auth.LiquidAuthHost(
            viewModel = container.authViewModel,
            modifier = modifier,
        )
        return
    }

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

    // Launcher-shortcut deep links: held until the vault is unlocked (the
    // shortcut may cold-start the app onto the lock screen), then routed to
    // the matching tab exactly once.
    LaunchedEffect(unlockState.unlocked, externalTab) {
        val tab = externalTab
        if (tab != null && unlockState.unlocked) {
            val route = when (tab) {
                "upload" -> Routes.TIMELINE
                "download" -> Routes.DOWNLOAD
                else -> Routes.VAULT
            }
            if (navController.currentDestination?.route != route) {
                navController.navigate(route) {
                    popUpTo(Routes.VAULT) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            onConsumeExternalTab()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // ---- App Lock invitation --------------------------------------------
    // One-time, optional prompt after 60 seconds of *eligible* foreground
    // Home use: vault unlocked (hence signed in), on Home, nothing playing,
    // and no other dialog or sheet in the way. Banking pauses the moment
    // eligibility ends and resumes when it returns; backgrounding banks via
    // the lifecycle observer. The shown flag persists in SecureSettings, so
    // the sheet can never fire twice — dismissal leaves only the gentle
    // Profile reminder.
    val appLockInviteTimer = remember { AppLockInviteAccumulator() }
    var appLockInviteForeground by remember { mutableStateOf(true) }
    var appLockInviteOpen by remember { mutableStateOf(false) }
    var appLockSetupOpen by remember { mutableStateOf(false) }
    val appLockLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(appLockLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> appLockInviteForeground = true
                Lifecycle.Event.ON_STOP -> {
                    appLockInviteForeground = false
                    appLockInviteTimer.endSegment(SystemClock.elapsedRealtime())
                }
                else -> Unit
            }
        }
        appLockLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            appLockLifecycleOwner.lifecycle.removeObserver(observer)
            appLockInviteTimer.endSegment(SystemClock.elapsedRealtime())
        }
    }
    val appLockEligible = unlocked &&
        currentRoute == Routes.VAULT &&
        !playbackState.isPlaying &&
        playlistTarget == null &&
        renameTargetId == null &&
        createPrompt == null &&
        !appLockInviteOpen &&
        !appLockSetupOpen &&
        appLockInviteForeground
    LaunchedEffect(appLockEligible) {
        if (!appLockEligible) return@LaunchedEffect
        appLockInviteTimer.beginSegment(SystemClock.elapsedRealtime())
        try {
            while (true) {
                delay(1_000L)
                val settingsNow = container.settings.state.value
                if (appLockInviteDue(
                        accumulatedMs = appLockInviteTimer.accumulatedMs(SystemClock.elapsedRealtime()),
                        inviteShown = settingsNow.appLockInviteShown,
                        appLockConfigured = settingsNow.appLockConfigured,
                        eligible = true,
                    )
                ) {
                    appLockInviteTimer.reset()
                    container.settings.setAppLockInviteShown()
                    appLockInviteOpen = true
                    break
                }
            }
        } finally {
            appLockInviteTimer.endSegment(SystemClock.elapsedRealtime())
        }
    }

    val showChrome = unlockState.unlocked &&
        currentRoute != Routes.NOW_PLAYING &&
        currentRoute != Routes.QUEUE &&
        currentRoute != Routes.SETTINGS &&
        !currentRoute.orEmpty().startsWith(Routes.VIEWER)

    // The one-time App Lock invitation (and its setup wizard) float above
    // the graph as popups; eligibility above guarantees they only ever
    // appear over an idle, unlocked Home — never over previews, playback
    // controls, or blocking work.
    if (appLockInviteOpen) {
        AppLockInviteSheet(
            onSetup = {
                appLockInviteOpen = false
                appLockSetupOpen = true
            },
            onDismiss = { appLockInviteOpen = false },
        )
    }
    if (appLockSetupOpen) {
        AppLockSetupDialog(
            container = container,
            mode = AppLockDialogMode.SETUP,
            onDismiss = { appLockSetupOpen = false },
            onConfigured = { appLockSetupOpen = false },
        )
    }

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
                    onRestoreWithPassword = { pin, secret ->
                        unlockViewModel.restoreWithPassword(pin, secret)
                    },
                    onRestoreWithRecovery = { recoveryKey, newPin, secret ->
                        unlockViewModel.restoreWithRecovery(recoveryKey, newPin, secret)
                    },
                    onCreateAnyway = { pin ->
                        unlockViewModel.createVault(pin, forceNewKey = true)
                    },
                    onDismissRecoveryKey = unlockViewModel::dismissRecoveryKey,
                    onRetryAuthInit = unlockViewModel::retryAuthInit,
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
                    onOpenMusic = { navController.navigate(Routes.MUSIC) },
                    container = container,
                    onAddToPlaylists = { item -> playlistTarget = item },
                    onOpenProfile = { navController.navigate(Routes.PROFILE) },
                    profileInitials = profileInitials(authState.user),
                    profilePhotoUrl = authState.user?.photoUrl,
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
                    onPickKind = onRequestPickKind,
                    onPause = { entryId -> container.uploadEngine.pause(entryId) },
                    onResume = { entryId -> container.uploadEngine.resume(entryId) },
                    onCancel = { entryId -> container.uploadEngine.cancel(entryId) },
                    onRetry = { entryId -> container.uploadEngine.retry(entryId) },
                )
            }

            // --- download center -----------------------------------------
            composable(Routes.DOWNLOAD) {
                DownloadCenterScreen(container = container)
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
                    onReplayOnboarding = { replayIntro = true },
                    onOpenProfile = { navController.navigate(Routes.PROFILE) },
                )
            }

            composable(Routes.PROFILE) {
                val profileViewModel: ProfileViewModel = viewModel(
                    factory = containerFactory(container) { ProfileViewModel(it) },
                )
                ProfileScreen(
                    container = container,
                    viewModel = profileViewModel,
                    themeMode = themeMode,
                    onSelectTheme = onSelectTheme,
                    onBack = { navController.popBackStack() },
                    onReplayOnboarding = { replayIntro = true },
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
                    LaunchedEffect(itemId) { container.settings.recordOpened(itemId) }
                    val viewerViewModel: ViewerViewModel = viewModel(factory = containerFactory(container) { ViewerViewModel(it) })
                    val downloads: DownloadViewModel = viewModel(factory = containerFactory(container) { DownloadViewModel(it) })
                    val photoSiblings = remember(itemId, items) {
                        items.filter {
                            it.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS
                        }.sortedByDescending { it.createdAtEpochMs }
                    }
                    MediaViewerScreen(
                        item = item,
                        container = container,
                        viewModel = viewerViewModel,
                        downloads = downloads,
                        onClose = { navController.popBackStack() },
                        photoSiblings = photoSiblings,
                        initialPhotoIndex = photoSiblings
                            .indexOfFirst { it.id == itemId }
                            .coerceAtLeast(0),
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
                    downloadProgress = when (val s = status) {
                        is DownloadViewModel.Status.Running -> s.progress.fraction
                        is DownloadViewModel.Status.Paused -> s.progress.fraction
                        else -> null
                    },
                    onBack = { navController.popBackStack() },
                    onPlayPause = container.playback::togglePlayPause,
                    onNext = container.playback::next,
                    onPrevious = container.playback::previous,
                    onShuffle = container.playback::toggleShuffle,
                    onCycleSpeed = container.playback::cycleSpeed,
                    onCycleSleepTimer = container.playback::cycleSleepTimer,
                    onSmartQueue = { scope.launch { container.playback.smartQueue() } },
                    onToggleLoopPoint = container.playback::toggleLoopPoint,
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
                        onPrevious = container.playback::previous,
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
                    downloadingCount = container.downloadTracker.entries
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
    downloadingCount: Int,
    onSelect: (Tab) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // Flat floating bar: one container tone, a hairline outline and a small
    // standard shadow. The previous liquid indicator (an under-damped spring
    // driving a radial accent bloom behind the tabs) is gone; selection is a
    // plain secondary-container pill on the active tab.
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
        color = scheme.surfaceContainer,
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, scheme.outlineVariant),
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
                    badge = when (tab) {
                        Tab.HOME -> 0
                        Tab.UPLOAD -> uploadingCount
                        Tab.DOWNLOAD -> downloadingCount
                    },
                    onClick = { onSelect(tab) },
                )
            }
        }
    }
}

@Composable
private fun RowScope.BarItem(tab: Tab, selected: Boolean, badge: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    // `weight(1f)` shares the row instead of a hard width, which overflowed on
    // narrow screens. Height is a 48dp minimum (not a fixed size) so labels stay
    // intact at large font scales.
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) scheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab),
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
                    tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                // A static dot while files are uploading, so the tab announces work
                // that is happening even when it is not the one on screen.
                if (badge > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 5.dp, y = (-3).dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(scheme.primary),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = tab.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
