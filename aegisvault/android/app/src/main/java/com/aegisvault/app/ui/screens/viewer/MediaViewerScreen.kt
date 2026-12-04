package com.aegisvault.app.ui.screens.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.theme.NeumTheme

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
) {
    val palette = NeumTheme.colors
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(item.id) {
        when {
            item.category == com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> viewModel.load(item)
            else -> viewModel.clear()
        }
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
                    text = item.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatBytes(item.sizeBytes)} · ${item.category.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            NeumCircleButton(diameter = 40.dp, onClick = { downloads.download(item) }) {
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

                else -> NoPreview(item)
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
            .aspectRatio(16f / 9f)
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

    val player = remember(item.id, keys) {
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
                setMediaItem(
                    androidx.media3.common.MediaItem.fromUri(
                        com.aegisvault.app.core.player.EncryptedStreamDataSource.Factory.uriFor(
                            messageId = item.tgMessageId,
                            ivHex = item.ivHex,
                            sizeBytes = item.sizeBytes,
                        ),
                    ),
                )
                prepare()
                playWhenReady = true
            }
    }

    androidx.compose.runtime.DisposableEffect(player) {
        onDispose { player.release() }
    }

    androidx.compose.ui.viewinterop.AndroidView(
        factory = { ctx ->
            androidx.media3.ui.PlayerView(ctx).apply {
                this.player = player
                useController = true
                setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_ALWAYS)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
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
