package com.aegisvault.app.ui.components

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Audiotrack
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 * the grid never has empty holes.
 */
@Composable
fun ItemTile(
    item: VaultItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    val accent = palette.categoryAccent(item.category)

    NeumSurface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        elevation = 8.dp,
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
                CategoryArtwork(
                    item = item,
                    accent = accent,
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
 */
@Composable
fun ItemRow(
    item: VaultItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = NeumTheme.colors
    val accent = palette.categoryAccent(item.category)

    NeumSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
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
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = iconFor(item.category),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(19.dp),
                    )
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

            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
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
