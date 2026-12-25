package com.aegisvault.app.ui.screens.viewer

import android.app.PictureInPictureParams
import android.util.Rational
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.delay

/**
 * Photo viewer and video player.
 *
 * Photos are decrypted fully into memory (they are images; a range-decrypted
 * JPEG is not decodable) and then pinch-zoomed with a plain transform. Videos and
 * audio stream through ExoPlayer with the range-decrypting data source, so a
 * 900 MB video costs a few hundred KB of buffers.
 */
@Composable
fun MediaViewerScreen(
    item: VaultItem,
    container: AppContainer,
    viewModel: ViewerViewModel,
    downloads: com.aegisvault.app.ui.screens.downloads.DownloadViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** All photos (newest first) for paging/slideshow; empty = single image. */
    photoSiblings: List<VaultItem> = emptyList(),
    initialPhotoIndex: Int = 0,
) {
    val palette = NeumTheme.colors
    val state by viewModel.state.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()

    // Photo paging: the viewer holds one decrypted bitmap at a time, so
    // prev/next (+ slideshow) swaps the loaded item rather than keeping a
    // pager full of full-size decodes alive.
    var photoIndex by remember(item.id, photoSiblings) {
        mutableIntStateOf(
            initialPhotoIndex.coerceIn(0, maxOf(0, photoSiblings.lastIndex)),
        )
    }
    val shownItem = if (
        item.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS &&
        photoSiblings.isNotEmpty()
    ) {
        photoSiblings[photoIndex.coerceIn(0, photoSiblings.lastIndex)]
    } else {
        item
    }
    var slideshow by remember { mutableStateOf(false) }
    LaunchedEffect(slideshow, photoIndex) {
        if (slideshow && photoSiblings.size > 1) {
            delay(4_000)
            photoIndex = (photoIndex + 1) % photoSiblings.size
        }
    }

    LaunchedEffect(shownItem.id) {
        when (shownItem.category) {
            // Images and documents both decrypt into memory; videos stream.
            com.aegisvault.app.domain.model.VaultCategory.PHOTOS,
            com.aegisvault.app.domain.model.VaultCategory.DOCS,
            -> viewModel.load(shownItem)

            else -> viewModel.clear()
        }
    }

    // Leaving the screen (back, tab switch, config change) must wipe buffers.
    // DisposableEffect runs on the way out of the composition, which covers the
    // back gesture that a lifecycle observer would miss.
    androidx.compose.runtime.DisposableEffect(item.id) {
        onDispose { viewModel.clear() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // --- top bar ------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumCircleButton(diameter = 40.dp, onClick = onClose) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "Close",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = shownItem.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatBytes(shownItem.sizeBytes)} · ${shownItem.category.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            if (shownItem.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS &&
                photoSiblings.size > 1
            ) {
                NeumCircleButton(diameter = 40.dp, onClick = { slideshow = !slideshow }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (slideshow) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (slideshow) "Stop slideshow" else "Start slideshow",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            NeumCircleButton(diameter = 40.dp, onClick = { downloads.download(shownItem) }) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = "Download",
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // --- content ------------------------------------------------------
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                item.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> PhotoStage(
                    state = state,
                    modifier = Modifier.fillMaxSize(),
                )

                item.isPlayable -> VideoStage(
                    item = item,
                    container = container,
                    modifier = Modifier.fillMaxWidth(),
                )

                item.category == com.aegisvault.app.domain.model.VaultCategory.DOCS -> PdfStage(
                    state = state,
                    page = page,
                    onPageChange = viewModel::showPage,
                    modifier = Modifier.fillMaxSize(),
                )

                else -> NoPreview(item)
            }

            if (shownItem.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS &&
                photoSiblings.size > 1
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NeumCircleButton(diameter = 40.dp, onClick = {
                        if (photoIndex > 0) photoIndex--
                    }) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.ChevronLeft,
                                contentDescription = "Previous photo",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    NeumPill(
                        text = "${photoIndex + 1} / ${photoSiblings.size}",
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.width(10.dp))
                    NeumCircleButton(diameter = 40.dp, onClick = {
                        if (photoIndex < photoSiblings.lastIndex) photoIndex++
                    }) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = "Next photo",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }

        // --- footer -------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumPill(text = "AES-256-CTR", color = palette.accent)
            NeumPill(text = item.extension.uppercase().ifBlank { "FILE" }, color = palette.textSecondary)
            Spacer(Modifier.weight(1f))
            NeumPill(text = "zero-knowledge", color = palette.success)
        }
    }
}

// ---------------------------------------------------------------------
// PDFs
// ---------------------------------------------------------------------

/**
 * Page-at-a-time PDF viewer.
 *
 * Only one page bitmap is resident at a time: a 20-page report rendered eagerly
 * at 1080 px would be ~250 MB and OOM a mid-range phone. The page strip at the
 * bottom is the affordance that makes that limitation visible rather than
 * surprising.
 */
@Composable
private fun PdfStage(
    state: ViewerViewModel.State,
    page: Int,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    when (state) {
        is ViewerViewModel.State.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Decrypting document…",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }

        is ViewerViewModel.State.Error -> Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(30.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = palette.danger,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
        }

        is ViewerViewModel.State.PdfReady -> Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                // `graphicsLayer` keeps the Bitmap reference stable across
                // recompositions; wrapping it in remember would pin the old
                // bitmap after a page change.
                Image(
                    bitmap = state.firstPage.asImageBitmap(),
                    contentDescription = "Page ${page + 1} of ${state.pageCount}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (state.pageCount > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NeumCircleButton(
                        diameter = 38.dp,
                        onClick = { if (page > 0) onPageChange(page - 1) },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.ChevronLeft,
                                contentDescription = "Previous page",
                                tint = if (page > 0) palette.textPrimary else palette.textTertiary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Text(
                        text = "Page ${page + 1} of ${state.pageCount}",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 18.dp),
                    )

                    NeumCircleButton(
                        diameter = 38.dp,
                        onClick = { if (page < state.pageCount - 1) onPageChange(page + 1) },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = "Next page",
                                tint = if (page < state.pageCount - 1) {
                                    palette.textPrimary
                                } else {
                                    palette.textTertiary
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        else -> Unit
    }
}

// ---------------------------------------------------------------------
// Photos
// ---------------------------------------------------------------------

@Composable
private fun PhotoStage(
    state: ViewerViewModel.State,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    when (state) {
        is ViewerViewModel.State.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Decrypting…",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }

        is ViewerViewModel.State.Error -> Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(30.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = palette.danger,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }

        is ViewerViewModel.State.Ready -> ZoomableImage(
            bitmap = state.bitmap,
            modifier = modifier,
        )

        // A PhotoStage is only ever mounted for image categories, so a PDF
        // reaching here means the category flipped underneath it. Rendering
        // nothing is correct: PdfStage owns that state.
        is ViewerViewModel.State.PdfReady -> Unit

        ViewerViewModel.State.Idle -> Unit
    }
}

/**
 * Pinch-to-zoom image.
 *
 * Scale is clamped to 1..5 and panning is only enabled while zoomed, so a
 * one-finger drag does not move the image when it fully fits — that drag belongs
 * to the system back gesture.
 */
@Composable
private fun ZoomableImage(
    bitmap: android.graphics.Bitmap,
    modifier: Modifier = Modifier,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    val image = remember(bitmap) { bitmap.asImageBitmap() }

    LaunchedEffect(bitmap) {
        scale = 1f
        offset = Offset.Zero
    }

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                    val nextOffset = if (nextScale <= 1.02f) {
                        Offset.Zero
                    } else {
                        offset + pan
                    }
                    scale = nextScale
                    offset = nextOffset
                }
            }
            .pointerInput(bitmap) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.02f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

// ---------------------------------------------------------------------
// Video / audio
// ---------------------------------------------------------------------

/**
 * ExoPlayer video surface.
 *
 * The player is built once per item and released on dispose. Playback goes
 * through [com.aegisvault.app.core.player.EncryptedStreamDataSource], so seeking
 * only issues a new Range request rather than downloading from the start.
 */
@Composable
private fun VideoStage(
    item: VaultItem,
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val keys = container.session.keysOrNull()
    if (keys == null) {
        Text(
            text = "Vault is locked",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.danger,
        )
        return
    }

    NeumSurface(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(20.dp),
        elevation = 12.dp,
    ) {
        NeumInset(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            shape = RoundedCornerShape(14.dp),
            elevation = 6.dp,
            // The stage is black, not the page colour. The player's controls are fixed
            // white, and white on the pale well of the light theme was unreadable; video
            // also looks right on black and portrait clips now get the whole screen.
            backgroundColor = androidx.compose.ui.graphics.Color.Black,
        ) {
            ExoVideoSurface(item = item, container = container, keys = keys)
        }
    }
}

@Composable
private fun ExoVideoSurface(
    item: VaultItem,
    container: AppContainer,
    keys: com.aegisvault.app.core.security.VaultSession.Keys,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var retryKey by remember { mutableIntStateOf(0) }
    var speedIndex by remember { mutableIntStateOf(2) }
    val speedPresets = listOf(0.5f, 0.85f, 1f, 1.25f, 1.5f, 2f)

    // Split files resolve to their ordered parts before the player is built:
    // the stream URI carries every segment, so playback never stops at the
    // end of part 1. A broken group surfaces its message instead of a
    // black stage.
    var resolvedParts by remember(item.id) { mutableStateOf<List<VaultItem>?>(null) }
    var partsError by remember(item.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(item.id) {
        runCatching { container.repository.splitGroupOf(item) }
            .onSuccess { resolvedParts = it }
            .onFailure { partsError = it.message ?: "This file's parts are unavailable" }
    }

    val player = remember(item.id, keys, retryKey, resolvedParts) {
        val streamParts = resolvedParts ?: return@remember null
        val dataSourceFactory = com.aegisvault.app.core.player.EncryptedStreamDataSource.Factory(
            httpClient = container.httpClient,
            // Providers, matching the service: the viewer can outlive a Settings
            // edit, and lambda capture keeps the current secret without a rebuild.
            bearer = { "Bearer ${container.settings.apiSecret}" },
            aesKey = { keys.aesKey },
            baseUrl = { container.settings.normalizedBaseUrl() },
        )
        androidx.media3.exoplayer.ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    androidx.media3.datasource.DefaultDataSource.Factory(context, dataSourceFactory),
                ),
            )
            .build()
            .apply {
                // The URI has no file extension, so without a MIME type ExoPlayer has to
                // sniff the container, trying extractors one by one over a network
                // stream where each failed probe is a round trip.
                setMediaItem(
                    androidx.media3.common.MediaItem.Builder()
                        .setUri(
                            com.aegisvault.app.core.player.EncryptedStreamDataSource.Factory.uriFor(
                                streamParts.map { it.payloadPart() },
                            ),
                        )
                        .setMimeType(item.mimeType.takeIf { it.startsWith("video/") || it.startsWith("audio/") })
                        .build(),
                )
                prepare()
                playWhenReady = true
                // Continue Watching: resume where this video stopped (saved
                // by the periodic saver below / on dispose).
                container.settings.playbackPosition(item.id)?.let { saved ->
                    if (saved.positionMs > 3_000L) seekTo(saved.positionMs)
                }
            }
    }

    // A playback failure used to leave a black rectangle and nothing else. Keep the
    // reason so it can be shown (and reported) instead of guessed at.
    val failure = remember(player) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var hasVideoTrack by remember(player) { mutableStateOf(false) }
    var isPlaying by remember(player) { mutableStateOf(false) }

    // --- audio / subtitle track selection + frame stepping + screenshots --
    // Track groups mirror ExoPlayer's Tracks (updated in onTracksChanged).
    // textDisabled is tracked locally: it is the only mutator of the TEXT
    // renderer-disabled flag, and TrackSelectionParameters exposes no
    // reliable read-back for it.
    var trackGroups by remember(player) {
        mutableStateOf<List<androidx.media3.common.Tracks.Group>>(emptyList())
    }
    var textDisabled by remember(player) { mutableStateOf(false) }
    var pickerFor by remember(player) { mutableStateOf<Int?>(null) }
    var shotMessage by remember { mutableStateOf<String?>(null) }
    val playerViewRef = remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }
    LaunchedEffect(shotMessage) {
        if (shotMessage != null) {
            delay(3000)
            shotMessage = null
        }
    }

    /** Currently selected (group, trackIndex) for a renderer type, if any. */
    fun currentSelection(type: Int): Pair<androidx.media3.common.Tracks.Group, Int>? {
        val group = trackGroups.firstOrNull { it.type == type && it.isSelected }
            ?: return null
        val index = (0 until group.length).firstOrNull { group.isTrackSelected(it) }
            ?: return null
        return group to index
    }

    fun trackLabel(group: androidx.media3.common.Tracks.Group, index: Int): String {
        val format = group.getTrackFormat(index)
        val lang = format.language?.uppercase()
        val codec = format.codecs?.substringBefore(",")?.trim()
        return when {
            lang != null && codec != null -> "$lang \u00b7 $codec"
            lang != null -> lang
            codec != null -> codec
            else -> "Track ${index + 1}"
        }
    }

    fun selectAudioTrack(group: androidx.media3.common.Tracks.Group, index: Int) {
        val active = player ?: return
        val keepText = if (textDisabled) null else currentSelection(androidx.media3.common.C.TRACK_TYPE_TEXT)
        // Rebuild from DEFAULT rather than clearing overrides: media3 1.5
        // has no clear-selection API on the builder, and this app never sets
        // custom selection parameters, so DEFAULT is the true baseline.
        val builder = androidx.media3.common.TrackSelectionParameters.DEFAULT.buildUpon()
            .addOverride(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, index))
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, textDisabled)
        keepText?.let { (g, i) ->
            builder.addOverride(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i))
        }
        active.trackSelectionParameters = builder.build()
    }

    fun selectTextTrack(group: androidx.media3.common.Tracks.Group?, index: Int) {
        val active = player ?: return
        val keepAudio = currentSelection(androidx.media3.common.C.TRACK_TYPE_AUDIO)
        textDisabled = group == null
        val builder = androidx.media3.common.TrackSelectionParameters.DEFAULT.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, textDisabled)
        keepAudio?.let { (g, i) ->
            builder.addOverride(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i))
        }
        if (group != null) {
            builder.addOverride(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        active.trackSelectionParameters = builder.build()
    }

    fun captureScreenshot() {
        val textureView = playerViewRef.value?.videoSurfaceView as? android.view.TextureView
        if (textureView == null || textureView.width == 0 || textureView.height == 0) {
            shotMessage = "Screenshot unavailable"
            return
        }
        val bitmap = runCatching { textureView.getBitmap(textureView.width, textureView.height) }
            .getOrNull()
        if (bitmap == null) {
            shotMessage = "Screenshot failed"
            return
        }
        val name = "AegisVault-${System.currentTimeMillis()}.png"
        val saved = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_PICTURES + "/AegisVault",
                    )
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
                ) ?: error("no uri")
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
                } ?: error("no stream")
                values.clear()
                values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            } else {
                val dir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
                    ?: error("no pictures dir")
                java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
                }
                true
            }
        }.isSuccess
        shotMessage = if (saved) "Screenshot saved" else "Screenshot failed"
    }

    androidx.compose.runtime.DisposableEffect(player) {
        val activePlayer = player
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                failure.value = "${error.errorCodeName}: " +
                    (error.cause?.message ?: error.message ?: "unknown error")
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                trackGroups = tracks.groups
                hasVideoTrack = tracks.groups.any {
                    it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO
                }
                // The container opened but no video decoder on this phone accepts the video
                // stream (HEVC or AV1 on an older chip, 10-bit colour...). ExoPlayer then
                // plays the sound over a black screen and raises no error at all.
                val video = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
                if (video.isNotEmpty() && video.none { it.isSupported }) {
                    val codec = video.first().getTrackFormat(0).sampleMimeType ?: "unknown"
                    failure.value = "UNSUPPORTED_VIDEO_FORMAT: this phone cannot decode this video ($codec)"
                }
            }
        }
        activePlayer?.addListener(listener)
        onDispose {
            // Last-chance position save: leaving mid-video (back, lock,
            // tab switch) disposes this surface before anything else runs.
            activePlayer?.let { active ->
                val duration = active.duration
                if (duration > 0L && active.currentPosition > 3_000L) {
                    container.settings.savePlaybackPosition(
                        item.id,
                        active.currentPosition,
                        duration,
                    )
                }
                active.removeListener(listener)
                active.release()
            }
        }
    }

    // Periodic resume-position saves while playing (5 s cadence, same
    // encrypted store the music controller writes to).
    LaunchedEffect(player) {
        val activePlayer = player ?: return@LaunchedEffect
        while (true) {
            delay(5_000)
            val duration = activePlayer.duration
            if (activePlayer.isPlaying && duration > 0L && activePlayer.currentPosition > 3_000L) {
                container.settings.savePlaybackPosition(
                    item.id,
                    activePlayer.currentPosition,
                    duration,
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (player == null) {
            Text(
                text = partsError ?: "Preparing…",
                style = MaterialTheme.typography.bodyMedium,
                color = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                // Inflated PlayerView with app:surface_type="texture_view":
                // media3-ui 1.5 exposes no public programmatic surface-type
                // switch, and TextureView lets us grab frames for screenshots.
                val inflated = android.view.LayoutInflater.from(ctx).inflate(
                    com.aegisvault.app.R.layout.player_view_texture, null,
                ) as androidx.media3.ui.PlayerView
                inflated.apply {
                    playerViewRef.value = this
                    this.player = player
                    useController = true
                    setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_ALWAYS)
                    // A solid black stage behind the white controls, whatever theme is active.
                    setBackgroundColor(android.graphics.Color.BLACK)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        // Picture-in-Picture (video only; the player is not lifecycle-bound,
        // so playback continues in the floating window).
        if (hasVideoTrack) {
            NeumChip(
                label = "PiP",
                selected = false,
                onClick = {
                    val activity = context as? android.app.Activity
                    val videoSize = player.videoSize
                    val ratio = if (videoSize.width > 0 && videoSize.height > 0) {
                        Rational(videoSize.width, videoSize.height)
                    } else {
                        Rational(16, 9)
                    }
                    runCatching {
                        activity?.enterPictureInPictureMode(
                            PictureInPictureParams.Builder()
                                .setAspectRatio(ratio)
                                .build(),
                        )
                    }
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
            )
        }

        // Speed cycling (pitch preserved: this is film/speech, not music),
        // with the audio/subtitle track pickers beneath it.
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
        ) {
            NeumChip(
                label = if (speedPresets[speedIndex] % 1f == 0f) {
                    "${speedPresets[speedIndex].toInt()}x"
                } else {
                    "${speedPresets[speedIndex]}x"
                },
                selected = speedPresets[speedIndex] != 1f,
                onClick = {
                    speedIndex = (speedIndex + 1) % speedPresets.size
                    val speed = speedPresets[speedIndex]
                    player.playbackParameters =
                        androidx.media3.common.PlaybackParameters(speed, 1f)
                },
            )
            val audioGroups = trackGroups.filter {
                it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO
            }
            val textGroups = trackGroups.filter {
                it.type == androidx.media3.common.C.TRACK_TYPE_TEXT
            }
            if (audioGroups.size > 1 || audioGroups.sumOf { it.length } > 1) {
                val current = currentSelection(androidx.media3.common.C.TRACK_TYPE_AUDIO)
                NeumChip(
                    label = "Audio" + (current?.let { " \u00b7 " + trackLabel(it.first, it.second) } ?: ""),
                    selected = pickerFor == androidx.media3.common.C.TRACK_TYPE_AUDIO,
                    onClick = {
                        pickerFor = if (pickerFor == androidx.media3.common.C.TRACK_TYPE_AUDIO) {
                            null
                        } else {
                            androidx.media3.common.C.TRACK_TYPE_AUDIO
                        }
                    },
                )
            }
            if (textGroups.isNotEmpty()) {
                val current = currentSelection(androidx.media3.common.C.TRACK_TYPE_TEXT)
                NeumChip(
                    label = if (textDisabled || current == null) {
                        "Subs off"
                    } else {
                        "Subs \u00b7 " + trackLabel(current.first, current.second)
                    },
                    selected = current != null && !textDisabled,
                    onClick = {
                        pickerFor = if (pickerFor == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                            null
                        } else {
                            androidx.media3.common.C.TRACK_TYPE_TEXT
                        }
                    },
                )
            }
            if (hasVideoTrack) {
                NeumChip(
                    label = "Shot",
                    selected = false,
                    onClick = { captureScreenshot() },
                )
            }
        }

        // Frame stepping: pause first so a step lands on a still frame, then
        // seek one nominal 30fps frame (players expose no exact frame-step
        // API this media3 version resolves; a paused seek lands on the frame
        // at that timestamp). Shown only while paused: floating over playing
        // video they obstruct the picture (and subtitle area), and stepping
        // is meaningless mid-playback anyway.
        if (!isPlaying) Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 10.dp, bottom = 64.dp),
        ) {
            NeumChip(
                label = "\u22121 frame",
                selected = false,
                onClick = {
                    player.pause()
                    player.seekTo((player.currentPosition - 33L).coerceAtLeast(0L))
                },
            )
            NeumChip(
                label = "+1 frame",
                selected = false,
                onClick = {
                    player.pause()
                    val target = player.currentPosition + 33L
                    val duration = player.duration
                    player.seekTo(if (duration > 0L) minOf(target, duration) else target)
                },
            )
        }

        // Screenshot result toast (in the stage, auto-clearing).
        shotMessage?.let { message ->
            NeumChip(
                label = message,
                selected = false,
                onClick = {},
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 118.dp),
            )
        }

        // Track picker panel.
        pickerFor?.let { type ->
            val isAudio = type == androidx.media3.common.C.TRACK_TYPE_AUDIO
            val groups = trackGroups.filter { it.type == type }
            NeumSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 0.dp)
                    .padding(bottom = 170.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                elevation = 6.dp,
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = if (isAudio) "Audio track" else "Subtitles",
                        style = MaterialTheme.typography.titleSmall,
                        color = NeumTheme.colors.textPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier.heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!isAudio) {
                            item(key = "off") {
                                NeumChip(
                                    label = "Off",
                                    selected = textDisabled,
                                    onClick = {
                                        selectTextTrack(null, -1)
                                        pickerFor = null
                                    },
                                )
                            }
                        }
                        items(
                            groups.flatMap { g -> (0 until g.length).map { g to it } },
                            key = { (g, i) -> "${g.mediaTrackGroup}#$i" },
                        ) { (group, index) ->
                            val selected = if (isAudio) {
                                currentSelection(type)?.let { it.first == group && it.second == index } == true
                            } else {
                                !textDisabled &&
                                    currentSelection(type)?.let { it.first == group && it.second == index } == true
                            }
                            NeumChip(
                                label = trackLabel(group, index),
                                selected = selected,
                                onClick = {
                                    if (isAudio) {
                                        selectAudioTrack(group, index)
                                    } else {
                                        selectTextTrack(group, index)
                                    }
                                    pickerFor = null
                                },
                            )
                        }
                    }
                }
            }
        }
        failure.value?.let { reason ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Can't play this video\n$reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = androidx.compose.ui.graphics.Color(0xFFFFB4BD),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                NeumChip(
                    label = "Retry",
                    selected = false,
                    onClick = {
                        failure.value = null
                        retryKey++
                    },
                )
            }
        }
        }
    }
}

@Composable
private fun NoPreview(item: VaultItem) {
    val palette = NeumTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        NeumInset(
            modifier = Modifier.size(80.dp),
            shape = RoundedCornerShape(40.dp),
            elevation = 7.dp,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = com.aegisvault.app.ui.components.iconFor(item.category),
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "No inline preview",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Download the file to open it in another app.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary,
        )
    }
}
