package com.aegisvault.app.ui.player

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlaylistPlay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.core.media.LrcParser
import com.aegisvault.app.playback.AudioEffects
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The full now-playing screen.
 *
 * Layout is deliberately a single scrollable column rather than a pager: with
 * the album art capped at a square that fits the width, the controls and the
 * download affordance all fit on a 6" screen without scrolling, and on a small
 * phone the column scrolls instead of clipping.
 *
 * @param artwork the decrypted cover, already resolved by the caller; null shows
 *        the sculpted placeholder.
 */
@Composable
fun NowPlayingScreen(
    state: PlaybackControllerState,
    artworkUri: String?,
    isDownloaded: Boolean,
    downloadProgress: Float?,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onSeek: (Float) -> Unit,
    onDownload: () -> Unit,
    onOpenQueue: () -> Unit = {},
    onCycleSpeed: () -> Unit = {},
    onCycleSleepTimer: () -> Unit = {},
    onSmartQueue: () -> Unit = {},
    onToggleLoopPoint: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Synced lyrics for the current track, or null when there is no .lrc. */
    lyrics: LrcParser.Lyrics? = null,
    /** Position driver for the lyric highlight, in milliseconds. */
    positionMs: Long = 0L,
    /** Live effects controller, or null until the service publishes a session. */
    effects: AudioEffects? = null,
    /** What the FX sheet renders; "unsupported" until a session exists. */
    effectsState: AudioEffects.State = AudioEffects.State(supported = false),
) {
    val palette = NeumTheme.colors
    var showFx by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }

    // Liquid backdrop: the cover's dominant colour, extracted async (cached
    // per artwork) and washed diagonally behind the player. The wash drifts
    // only while playing and only when the system animator scale allows
    // motion — with reduced motion it is a still tint, never a loop.
    val context = LocalContext.current
    val dynamicColor by produceState<Color?>(
        initialValue = null,
        key1 = artworkUri,
    ) {
        value = artworkUri?.let { ArtworkDominantColors.dominant(context, it) }
    }
    val motionAllowed = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }
    val glowTransition = rememberInfiniteTransition(label = "player-glow")
    val glowPhase by glowTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glow-phase",
    )
    val glowShift = if (motionAllowed && state.isPlaying) glowPhase else 0f

    Column(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val tint = dynamicColor ?: return@drawBehind
                val shift = size.width * 0.25f * glowShift
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            tint.copy(alpha = 0.30f),
                            tint.copy(alpha = 0.08f),
                            Color.Transparent,
                        ),
                        start = Offset(-shift, 0f),
                        end = Offset(size.width * 0.9f + shift, size.height * 0.7f),
                    ),
                    size = size,
                )
            }
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // --- top bar -----------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumSurface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(20.dp),
                elevation = 6.dp,
                onClick = onBack,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            Text(
                text = "NOW PLAYING",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textTertiary,
            )

            Spacer(Modifier.weight(1f))

            NeumSurface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(20.dp),
                elevation = 6.dp,
                onClick = onOpenQueue,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.PlaylistPlay,
                        contentDescription = "Queue",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // --- album art ---------------------------------------------------
        AlbumArtFrame(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (artworkUri != null) {
                    AsyncImage(
                        model = artworkUri,
                        contentDescription = "Album art",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    SculptedArtPlaceholder()
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // --- waveform ----------------------------------------------------
        WaveformVisualizer(
            intensity = if (state.isPlaying) 1f else 0.18f,
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp),
            barCount = 32,
        )

        Spacer(Modifier.height(16.dp))

        // --- title / artist ----------------------------------------------
        ShimmerText(
            text = state.title.ifBlank { "Nothing playing" },
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = listOf(state.artist, state.album)
                .filter { it.isNotBlank() }
                .joinToString(" — ")
                .ifBlank { "AegisVault" },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(20.dp))

        // --- seek ---------------------------------------------------------
        NeumSeekBar(progress = state.progress, onSeek = onSeek)
        TrackTimes(positionMs = state.positionMs, durationMs = state.durationMs)

        Spacer(Modifier.height(18.dp))

        // --- transport ----------------------------------------------------
        TransportControls(
            isPlaying = state.isPlaying,
            shuffle = state.shuffle,
            repeatMode = state.repeatMode,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onShuffle = onShuffle,
            onRepeat = onRepeat,
        )

        Spacer(Modifier.height(22.dp))

        // --- download -----------------------------------------------------
        NeumButton(
            text = when {
                isDownloaded -> "Saved to Downloads"
                downloadProgress != null -> "Downloading ${(downloadProgress * 100).toInt()}%"
                else -> "Download for offline"
            },
            icon = Icons.Outlined.Download,
            enabled = !isDownloaded && downloadProgress == null,
            loading = downloadProgress != null,
            onClick = onDownload,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(14.dp))

        // --- technical strip ----------------------------------------------
        // Scrollable so every chip stays reachable on narrow phones when
        // FX/lyrics/sleep all appear at once.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Center,
        ) {
            NeumChip(
                label = "Encrypted stream",
                selected = false,
                onClick = {},
            )
            Spacer(Modifier.width(8.dp))
            NeumChip(
                label = "${state.queueSize} in queue",
                selected = false,
                onClick = onOpenQueue,
            )
            Spacer(Modifier.width(8.dp))
            NeumChip(
                label = "Smart queue",
                selected = false,
                onClick = onSmartQueue,
            )
            Spacer(Modifier.width(8.dp))
            NeumChip(
                label = when {
                    state.loopEndMs >= 0L -> "A-B looping"
                    state.loopStartMs >= 0L -> "A set, tap B"
                    else -> "A-B repeat"
                },
                selected = state.loopEndMs >= 0L,
                onClick = onToggleLoopPoint,
            )
            Spacer(Modifier.width(8.dp))
            NeumChip(
                label = speedLabel(state.playbackSpeed),
                selected = state.playbackSpeed != 1f,
                onClick = onCycleSpeed,
            )
            Spacer(Modifier.width(8.dp))
            NeumChip(
                label = if (state.sleepTimerMinutes > 0) {
                    "Sleep ${state.sleepTimerMinutes}m"
                } else {
                    "Sleep"
                },
                selected = state.sleepTimerMinutes > 0,
                onClick = onCycleSleepTimer,
            )
            if (effects != null && effectsState.supported) {
                Spacer(Modifier.width(8.dp))
                NeumChip(
                    label = "FX",
                    selected = showFx,
                    onClick = { showFx = true },
                )
            }
            if (lyrics != null) {
                Spacer(Modifier.width(8.dp))
                NeumChip(
                    label = "Lyrics",
                    selected = showLyrics,
                    onClick = { showLyrics = true },
                )
            }
        }

        Spacer(Modifier.height(30.dp))

        if (showFx && effects != null) {
            AudioFxSheet(
                state = effectsState,
                onToggle = effects::setEnabled,
                onBandChange = effects::setBand,
                onBassChange = effects::setBass,
                onPresetChange = { preset -> effects.setPreset(preset) },
                onVirtualizerChange = effects::setVirtualizer,
            )
        }

        if (showLyrics) {
            LyricsPane(
                lyrics = lyrics,
                positionMs = positionMs,
            )
        }
    }
}

/**
 * The cover placeholder: a recessed well with a spinning vinyl ring.
 *
 * Kept flat and monochrome on purpose — it is the *absence* of artwork, and a
 * colourful fake cover would be worse than an honest one.
 */
@Composable
private fun SculptedArtPlaceholder() {
    val palette = NeumTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        NeumInset(
            modifier = Modifier
                .size(96.dp),
            shape = RoundedCornerShape(48.dp),
            elevation = 10.dp,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.PlaylistPlay,
                    contentDescription = null,
                    tint = palette.accent.copy(alpha = 0.55f),
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No cover art",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}

/**
 * Queue row: one entry, tap to jump to it.
 *
 * Takes display strings rather than a [VaultItem] because the authoritative
 * queue is the `MediaController`'s timeline, and an entry queued with
 * `playNext` may have no domain item behind it. Building the row from what the
 * media item knows keeps one layout instead of a "known track" and an "unknown
 * track" variant that drift apart.
 *
 * @param trailing optional end slot; the queue screen puts the remove control
 *        there, and leaves it empty for the current track.
 */
@Composable
fun QueueRow(
    title: String,
    subtitle: String?,
    durationLabel: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = if (isCurrent) 4.dp else 6.dp,
        backgroundColor = if (isCurrent) palette.base else palette.surface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    androidx.compose.foundation.Canvas(Modifier.size(8.dp)) {
                        drawCircle(color = palette.accent)
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (durationLabel.isNotEmpty()) {
                Text(
                    text = durationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
    }
}

private fun speedLabel(speed: Float): String =
    if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

/** Grayscale filter for the "downloaded" state on artwork. */
internal val DownloadedFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.4f) })
