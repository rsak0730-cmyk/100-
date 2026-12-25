package com.aegisvault.app.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aegisvault.app.core.media.LrcParser
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * Synchronized lyrics with smooth auto-scroll.
 *
 * ## Why the scroll is animated rather than a snap
 *
 * A snap to each line reads as a flicker every few seconds. Animating to the
 * highlighted index with the index itself centered keeps the eye anchored on one
 * spot, which is how every karaoke-style lyric view works — the reading position
 * is fixed and the text moves behind it.
 *
 * ## Why lines outside a window are dimmed
 *
 * Highlighting only the current line makes the surrounding lyrics unreadable
 * while the user is catching up. A three-level emphasis (past, current, upcoming)
 * preserves readability and still makes "now" unmistakable.
 */
@Composable
fun LyricsPane(
    lyrics: LrcParser.Lyrics?,
    positionMs: Long,
    modifier: Modifier = Modifier,
    onSeekToLine: ((Long) -> Unit)? = null,
) {
    val palette = NeumTheme.colors

    if (lyrics == null || lyrics.isEmpty) {
        EmptyLyrics(modifier)
        return
    }

    val currentIndex = lyrics.indexAt(positionMs)
    val listState = rememberLazyListState()

    // Center the active line. `scrollToItem` with a scroll offset places the item
    // mid-viewport instead of at the top, which is what makes the fixed reading
    // position work.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val centeringPx = with(density) { INITIAL_CENTERING_DP.dp.roundToPx() }
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0) {
            // scrollOffset is in pixels and scrolls *past* the item, so a
            // negative value centres the line.
            runCatching {
                listState.animateScrollToItem(
                    index = currentIndex,
                    scrollOffset = -centeringPx,
                )
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 26.dp, vertical = 120.dp), // Dp, not px
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(lyrics.lines) { index, line ->
            val isCurrent = index == currentIndex
            val isPast = index < currentIndex
            val color by animateColorAsState(
                targetValue = when {
                    isCurrent -> palette.accent
                    isPast -> palette.textTertiary.copy(alpha = 0.55f)
                    else -> palette.textSecondary
                },
                animationSpec = tween(durationMillis = 260),
                label = "lyricColor",
            )
            Text(
                text = line.text.ifBlank { "♪" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = color,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onSeekToLine != null) {
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        } else {
                            Modifier
                        },
                    ),
            )

            if (isCurrent) {
                Spacer(Modifier.height(2.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    contentAlignment = Alignment.Center,
                ) {}
            }
        }
    }
}

@Composable
private fun EmptyLyrics(modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.Lyrics,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "No lyrics for this track",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Add a .lrc file with the same name as the track to see " +
                    "synchronized lyrics here.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Offset that puts the active line in the middle of the viewport.
 *
 * `animateScrollToItem(index, scrollOffset)` scrolls *past* the item by
 * `scrollOffset` pixels, so centering needs a negative value roughly half the
 * viewport. This constant is a heuristic — the exact height is unknown here — and
 * 180 dp reads correctly on a 6.6" phone and acceptably on a tablet.
 */
private const val INITIAL_CENTERING_DP = 180
