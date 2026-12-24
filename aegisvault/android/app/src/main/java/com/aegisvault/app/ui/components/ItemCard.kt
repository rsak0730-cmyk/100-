package com.aegisvault.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PlayArrow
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.categoryAccent

/**
 * Grid tile for photos, videos and files.
 *
 * The preview area is a recessed well rather than a raised card: content sits
 * *inside* a neomorphic frame, which is how a physical light table works. When
 * there is no thumbnail the well shows a category glyph on a tinted gradient so
 * the grid never has empty holes; when there is one, the decrypted cover is
 * layered over that gradient so a slow load never flashes a hard hole.
 *
 * @param container supplies the artwork cache. When null the tile stays on the
 *        category gradient — the tile is still usable, just without a cover.
 * @param selected draws the multi-select check badge and flattens the card.
 */
@Composable
fun ItemTile(
    item: VaultItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    container: AppContainer? = null,
    selected: Boolean = false,
) {
    val palette = NeumTheme.colors
    val accent = palette.categoryAccent(item.category)
    val artwork = rememberArtworkUri(container, item)

    NeumSurface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        elevation = if (selected) 3.dp else 8.dp,
        backgroundColor = palette.surface,
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        Column {
            NeumInset(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .padding(10.dp),
                shape = RoundedCornerShape(13.dp),
                elevation = 5.dp,
                backgroundColor = palette.base,
            ) {
                ArtworkLayer(
                    item = item,
                    accent = accent,
                    artworkUri = artwork,
                    modifier = Modifier.fillMaxSize(),
                )

                if (item.isPlayable) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(38.dp),
                    ) {
                        PlayBadge()
                    }
                }

                if (selected) {
                    SelectionBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 11.dp, top = 1.dp),
            ) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item.tileSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The play affordance over a video/audio tile. */
@Composable
private fun PlayBadge() {
    val palette = NeumTheme.colors
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(color = palette.shadow.copy(alpha = 0.55f), radius = size.minDimension / 2)
            drawCircle(color = palette.surface, radius = size.minDimension / 2 - 1.5f)
        }
        Icon(
            imageVector = Icons.Outlined.PlayArrow,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * List row for the file list, search results and the music track list.
 *
 * @param trailing optional composable at the end (duration, size, a menu icon).
 * @param container supplies the thumbnail cache; the 44 dp well shows the
 *        decrypted cover when one exists and the category glyph otherwise.
 * @param selected draws the multi-select check badge.
 */
@Composable
fun ItemRow(
    item: VaultItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    container: AppContainer? = null,
    selected: Boolean = false,
) {
    val palette = NeumTheme.colors
    val accent = palette.categoryAccent(item.category)
    val artwork = rememberArtworkUri(container, item)

    NeumSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = if (selected) 3.dp else 6.dp,
        backgroundColor = palette.surface,
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumInset(
                modifier = Modifier.size(44.dp),
                shape = RoundedCornerShape(12.dp),
                elevation = 4.dp,
                backgroundColor = palette.base,
            ) {
                if (artwork != null) {
                    AsyncImage(
                        model = artwork,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconFor(item.category),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item.rowSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (selected) {
                Spacer(Modifier.width(8.dp))
                SelectionBadge()
            }

            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
    }
}

/**
 * Resolves a decrypted cover for [item], or null when there is none.
 *
 * The artwork cache materialises the encrypted thumbnail as a cache JPEG and
 * hands back a FileProvider URI, which is what Coil can read. It is keyed on the
 * thumbnail message id and skips the network entirely once the file exists, so
 * scrolling a list re-uses one decode per item.
 *
 * Every failure path is a null: a missing cover must never break the grid.
 */
private val ARTWORK_RETRY_DELAYS_MS = longArrayOf(1_500, 4_000, 10_000, 20_000, 40_000)

@Composable
private fun rememberArtworkUri(container: AppContainer?, item: VaultItem): String? {
    var uri by remember(item.id, item.thumbMessageId) { mutableStateOf<String?>(null) }
    LaunchedEffect(item.id, item.thumbMessageId, item.thumbIvHex) {
        if (container == null || item.thumbMessageId == null) return@LaunchedEffect
        // One attempt used to be all a tile got. If the server was still waking, or the
        // vault had not finished unlocking, that attempt returned null and the tile stayed
        // blank until the app was restarted. Keep trying, with growing gaps, for as long as
        // the tile is on screen. This effect is cancelled when the tile scrolls out of view
        // and starts again when it scrolls back in, so covers also load as you scroll to
        // them, and nothing is requested for tiles that are not visible.
        for (attempt in 0..ARTWORK_RETRY_DELAYS_MS.size) {
            uri = container.artworkCache.artworkUri(
                thumbMessageId = item.thumbMessageId,
                thumbIvHex = item.thumbIvHex,
                thumbKey = container.session.keysOrNull()?.aesKey,
            )?.toString()
            if (uri != null || attempt == ARTWORK_RETRY_DELAYS_MS.size) return@LaunchedEffect
            delay(ARTWORK_RETRY_DELAYS_MS[attempt])
        }
    }
    return uri
}

/**
 * Category gradient with the decrypted cover layered over it when available.
 *
 * The cover is clipped to the well's radius because `NeumInset` only paints a
 * recessed frame — it does not clip its children, so a `ContentScale.Crop` image
 * would otherwise square off the corners it is supposed to sit inside.
 */
@Composable
private fun ArtworkLayer(
    item: VaultItem,
    accent: Color,
    artworkUri: String?,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clip(RoundedCornerShape(13.dp))) {
        CategoryArtwork(
            item = item,
            accent = accent,
            modifier = Modifier.fillMaxSize(),
        )
        if (artworkUri != null) {
            AsyncImage(
                model = artworkUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** The tick that marks a tile or row as part of the multi-select set. */
@Composable
private fun SelectionBadge(modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    Box(
        modifier = modifier
            .size(22.dp)
            // accentFill, not accent: this is a solid badge, and the legible ink
            // value reads as a dull navy at 22dp against the neon page.
            .background(palette.accentFill, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Check,
            contentDescription = "Selected",
            tint = palette.base,
            modifier = Modifier.size(14.dp),
        )
    }
}

/**
 * Album art / category artwork.
 *
 * When the item has a thumbnail the caller can layer a decoded bitmap on top;
 * this base layer guarantees a pleasant, category-tinted backdrop underneath so
 * asynchronous image loads never flash a hard black square.
 */
@Composable
fun CategoryArtwork(
    item: VaultItem,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        accent.copy(alpha = if (palette.isLight) 0.16f else 0.22f),
                        palette.base,
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                ),
            )
            drawCircle(
                color = accent.copy(alpha = 0.10f),
                radius = size.minDimension * 0.42f,
                center = Offset(size.width * 0.72f, size.height * 0.28f),
            )
        }
        Icon(
            imageVector = iconFor(item.category),
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(26.dp),
        )
    }
}

fun iconFor(category: VaultCategory): ImageVector = when (category) {
    VaultCategory.PHOTOS -> Icons.Outlined.Image
    VaultCategory.VIDEOS -> Icons.Outlined.Movie
    VaultCategory.MUSIC -> Icons.Outlined.Audiotrack
    VaultCategory.DOCS -> Icons.Outlined.Description
    VaultCategory.APKS -> Icons.Outlined.Android
    VaultCategory.OTHER -> Icons.Outlined.InsertDriveFile
}

/** "2.4 MB" style formatting, binary units. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes.toDouble() / 1024
    val units = listOf("KB", "MB", "GB", "TB")
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return if (value >= 100) {
        "%.0f %s".format(value, units[index])
    } else {
        "%.1f %s".format(value, units[index])
    }
}

/** Grid tiles show size (or duration for audio); rows show type and size. */
val VaultItem.tileSubtitle: String
    get() = when {
        isAudio && durationLabel.isNotEmpty() -> durationLabel
        else -> formatBytes(sizeBytes)
    }

val VaultItem.rowSubtitle: String
    get() = when {
        isAudio -> listOfNotNull(
            artist,
            durationLabel.takeIf { it.isNotEmpty() },
        ).joinToString(" · ").ifBlank { formatBytes(sizeBytes) }

        else -> "${extension.uppercase().ifBlank { category.label }} · ${formatBytes(sizeBytes)}"
    }

/** Spacer used by several screens; kept here so they share one implementation. */
@Composable
fun VerticalGap(height: Int = 12) {
    Spacer(Modifier.height(height.dp))
}
