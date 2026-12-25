package com.aegisvault.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumState

/**
 * The workhorse surface of the app: a flat Material 3 card.
 *
 * This kept its name and signature from the neomorphic design so call sites did
 * not churn, but the rendering is now standard: a solid [MaterialTheme.colorScheme]
 * fill clipped to [shape], with at most a small flat shadow when [elevation] is
 * positive. The `state` and `sheen` parameters are retained for compatibility and
 * ignored — there is no pressed/raised shadow swap and no press scaling any more;
 * interactive surfaces get the framework ripple and a [Role.Button] semantic
 * (the old custom clickable exposed no button role to accessibility services).
 *
 * @param onClick when non-null the surface is interactive.
 * @param onLongClick enables long-press; used by item grids for action sheets.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NeumSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    elevation: Dp = 8.dp,
    backgroundColor: Color = Color.Unspecified,
    state: NeumState? = null,
    sheen: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val fill = if (backgroundColor == Color.Unspecified) {
        MaterialTheme.colorScheme.surface
    } else {
        backgroundColor
    }
    val interactive = onClick != null || onLongClick != null
    // Flat design: call sites pass historical elevation values (6–14dp) that were
    // tuned for offset-shadow fringes. Honour the intent ("slightly lifted") with
    // a small standard shadow instead of the literal depth.
    val shadowElevation = if (elevation > 0.dp) minOf(elevation, 3.dp) else 0.dp

    Box(
        modifier = modifier
            .shadow(shadowElevation, shape, clip = false)
            .clip(shape)
            .background(fill)
            .then(
                if (interactive) {
                    Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(),
                        role = if (onClick != null) Role.Button else null,
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                },
            ),
        content = content,
    )
}

/**
 * A recessed container: search fields, pill rows and progress tracks.
 *
 * Flat equivalent of the old pressed-in well: the highest surface container tone
 * against the page, no inner shadow painting.
 */
@Composable
fun NeumInset(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    elevation: Dp = 6.dp,
    backgroundColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (backgroundColor == Color.Unspecified) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    backgroundColor
                },
            ),
        content = content,
    )
}

/**
 * A circular control: transport buttons, dial keys, header icons.
 *
 * The visual disc may be smaller than 48dp, so a transparent hit box of at least
 * [MIN_TOUCH_TARGET] owns the click as well; taps on the margin fire the same
 * action as taps on the disc.
 */
@Composable
fun NeumCircleButton(
    modifier: Modifier = Modifier,
    diameter: Dp = 48.dp,
    state: NeumState? = null,
    background: Color = Color.Unspecified,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val target = maxOf(diameter, MIN_TOUCH_TARGET)
    Box(
        modifier = modifier
            .size(target)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false),
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        NeumSurface(
            modifier = Modifier.size(diameter),
            shape = androidx.compose.foundation.shape.CircleShape,
            elevation = diameter / 8,
            backgroundColor = background,
            state = state,
            onClick = onClick,
            content = content,
        )
    }
}

/**
 * Android's minimum recommended touch target (48dp). Icons and small controls
 * below this are hard to hit reliably, especially one-handed.
 */
val MIN_TOUCH_TARGET: Dp = 48.dp
