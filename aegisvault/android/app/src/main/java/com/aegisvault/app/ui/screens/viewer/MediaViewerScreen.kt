package com.aegisvault.app.ui.screens.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.aegisvault.app.core.player.EncryptedStreamDataSource
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.theme.AegisColors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * In-app encrypted viewer.
 *
 *  - Images: fetched, decrypted in memory, pinch-to-zoom Compose canvas.
 *  - Video/audio: Media3 ExoPlayer with [EncryptedStreamDataSource], so bytes
 *    arrive as HTTP 206 ranges and are decrypted on the fly. Nothing is ever
 *    written to disk in plaintext.
 */
@Composable
fun MediaViewerScreen(
    item: VaultItem,
    container: AppContainer,
    viewModel: ViewerViewModel,
    onClose: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AegisColors.Abyss),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            ViewerHeader(item = item, onClose = onClose)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    item.isPlayable -> EncryptedVideoPlayer(item = item, container = container)
                    else -> EncryptedPhotoViewer(item = item, viewModel = viewModel)
                }
            }
            FooterNote(item = item)
        }
    }
}

@Composable
private fun ViewerHeader(item: VaultItem, onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassSurface(
            modifier = Modifier.size(42.dp),
            shape = RoundedCornerShape(13.dp),
            onClick = onClose,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.ArrowBack,
                    contentDescription = "Close",
                    tint = AegisColors.TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.titleLarge,
                color = AegisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.category.label} · AES-256-CTR",
                style = MaterialTheme.typography.labelSmall,
                color = AegisColors.Cyan.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun FooterNote(item: VaultItem) {
    Text(
        text = "IV ${item.ivHex.take(8)}…${item.ivHex.takeLast(8)}  ·  message ${item.tgMessageId}",
        style = com.aegisvault.app.ui.theme.MonoStyle,
        color = AegisColors.TextTertiary,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

// ---------------------------------------------------------------------
// Photos
// ---------------------------------------------------------------------

@Composable
private fun EncryptedPhotoViewer(item: VaultItem, viewModel: ViewerViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(item.id) {
        viewModel.load(item)
    }

    when (val current = state) {
        is ViewerViewModel.State.Loading -> CircularProgressIndicator(color = AegisColors.Cyan)

        is ViewerViewModel.State.Error -> ErrorState(current.message)

        is ViewerViewModel.State.Ready -> {
            Image(
                bitmap = current.bitmap.asImageBitmap(),
                contentDescription = item.displayName,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    )
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            offset = if (scale > 1f) {
                                offset + pan
                            } else {
                                Offset.Zero
                            }
                        }
                    },
            )
        }

        else -> Unit
    }
}

// ---------------------------------------------------------------------
// Video / audio
// ---------------------------------------------------------------------

@Composable
private fun EncryptedVideoPlayer(item: VaultItem, container: AppContainer) {
    val context = LocalContext.current
    val keys = container.session.keysOrNull()
    val player = remember(item.id, keys) {
        if (keys == null) return@remember null
        val factory = EncryptedStreamDataSource.Factory(
            httpClient = container.httpClient,
            bearer = "Bearer ${container.settings.apiSecret}",
            aesKey = keys.aesKey,
            baseUrl = { container.settings.normalizedBaseUrl() },
        )
        val mediaSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(
            context,
            factory,
        )
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(mediaSourceFactory))
            .build()
            .apply {
                val uri = EncryptedStreamDataSource.Factory.uriFor(
                    messageId = item.tgMessageId,
                    ivHex = item.ivHex,
                    sizeBytes = item.sizeBytes,
                )
                setMediaItem(MediaItem.fromUri(uri))
                prepare()
                playWhenReady = true
            }
    }

    DisposableEffect(player) {
        onDispose {
            player?.release()
        }
    }

    if (player == null) {
        ErrorState("Vault is locked")
        return
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                // SurfaceView is fine here: the content is already decrypted.
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .padding(8.dp),
    )
}

@Composable
private fun ErrorState(message: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(30.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = AegisColors.Danger,
            modifier = Modifier.size(36.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = AegisColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}
