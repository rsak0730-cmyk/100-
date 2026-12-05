package com.aegisvault.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.shimmerBrush

/**
 * The primary call to action: a raised slab that sinks when pressed and shows a
 * spinner in place of its label while busy.
 *
 * The accent is used for the label and icon rather than the fill. A solid neon
 * button on a neomorphic page breaks the illusion — the whole surface would look
 * painted on — so the "active" signal is carried by colour, and the shape stays
 * carved from the same material as everything else.
 */
@Composable
fun NeumButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    accent: Color? = null,
    height: Dp = 52.dp,
) {
    val palette = NeumTheme.colors
    val tint = accent ?: palette.accent
    val clickable = enabled && !loading

    NeumSurface(
        modifier = modifier.height(height),
        shape = RoundedCornerShape(height / 2),
        elevation = 10.dp,
        backgroundColor = palette.surface,
        onClick = if (clickable) onClick else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = tint,
                    strokeWidth = 2.dp,
                )

                icon != null -> Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (clickable) tint else palette.textTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (loading || icon != null) Spacer(Modifier.width(10.dp))

            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    !clickable -> palette.textTertiary
                    else -> tint
                },
            )
        }
    }
}

/**
 * Secondary action: same material, no accent. Used for Cancel, Back and every
 * "less important than the primary" control.
 */
@Composable
fun NeumGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(23.dp),
        elevation = 6.dp,
        backgroundColor = palette.base,
        onClick = if (enabled) onClick else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) palette.textSecondary else palette.textTertiary,
            )
        }
    }
}

/**
 * Category / filter chip. Selected chips are *inset* (pressed into the surface)
 * which is the prettiest trick in neomorphic design: selection reads as "this
 * one is pushed in", with no border or fill change needed.
 */
@Composable
fun NeumChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = null,
) {
    val palette = NeumTheme.colors
    val tint = accent ?: palette.accent
    // 38.dp tall is below the 48.dp touch minimum, and a chip row is exactly where
    // mis-taps happen: the chips sit adjacent, so an undersized target selects the
    // neighbour. The pill stays 38.dp; a transparent wrapper supplies the height.
    // Padding on the surface's own modifier would not work — `combinedClickable`
    // is applied *inside* that chain, so padding shrinks the target rather than
    // growing it.
    Box(
        modifier = modifier
            .heightIn(min = MIN_TOUCH_TARGET)
            // The wrapper supplies the height, so it must supply the tap too: a
            // click handled only by the 38 dp pill left the extra 10 dp dead.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        NeumSurface(
            modifier = Modifier.height(38.dp),
            shape = RoundedCornerShape(19.dp),
            elevation = if (selected) 4.dp else 7.dp,
            backgroundColor = if (selected) palette.base else palette.surface,
            state = if (selected) com.aegisvault.app.ui.theme.NeumState.Inset else null,
            onClick = onClick,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) tint else palette.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Small status badge, e.g. "Online" or a file type. */
@Composable
fun NeumPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = modifier.height(26.dp),
        shape = RoundedCornerShape(13.dp),
        elevation = 4.dp,
        backgroundColor = palette.base,
        sheen = false,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.Canvas(Modifier.size(6.dp)) {
                drawCircle(color = color)
            }
            Spacer(Modifier.width(7.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}

/**
 * Section header with the neon shimmer.
 *
 * The gradient is animated by shifting the brush rather than moving the text, so
 * glyphs stay pixel-aligned and there is no sub-pixel jitter.
 */
@Composable
fun ShimmerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineLarge,
) {
    val palette = NeumTheme.colors
    val transition = rememberInfiniteTransition(label = "shimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_200),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerProgress",
    )

    // Gradient text has to go through SpanStyle: Material3's Text has no brush
    // parameter, and TextStyle.copy() does not expose one either.
    Text(
        text = androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            addStyle(
                androidx.compose.ui.text.SpanStyle(brush = shimmerBrush(palette, progress)),
                start = 0,
                end = text.length,
            )
        },
        modifier = modifier,
        style = style,
    )
}
