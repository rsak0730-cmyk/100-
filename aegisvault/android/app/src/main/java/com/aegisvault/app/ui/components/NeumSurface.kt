package com.aegisvault.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.Motion
import com.aegisvault.app.ui.theme.NeumState
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.neumorphic
import com.aegisvault.app.ui.theme.neumorphicSheen

/**
 * The workhorse surface of the app.
 *
 * A neomorphic card is a filled shape plus two offset shadows, so this composable
 * owns three things the raw [neumorphic] modifier cannot:
 *  - press feedback: it shrinks slightly and switches to the Pressed shadow,
 *  - clipping: children cannot paint over the shadow fringes,
 *  - an optional interior sheen for large panels.
 *
 * @param state forces a visual state; null means "derive it from press".
 * @param onClick when non-null the surface becomes a button and animates.
 * @param onLongClick enables long-press; used by item grids for action sheets.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NeumSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    elevation: Dp = 8.dp,
    backgroundColor: Color = Color.Unspecified,
    state: NeumState? = null,
    sheen: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = NeumTheme.colors
    val fill = if (backgroundColor == Color.Unspecified) palette.surface else backgroundColor

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Spring, not tween. A tween's duration is measured in milliseconds, so the same
    // 110 ms press shows 7 frames on a 60 Hz panel and 18 on a 165 Hz one and the
    // motion visibly differs between devices. A spring integrates against elapsed
    // time, so the motion is identical and only the sampling gets finer.
    val animatedScale by animateFloatAsState(
        targetValue = if (pressed) Motion.PRESS_SCALE else 1f,
        animationSpec = Motion.standard(),
        label = "neumPress",
    )

    val effectiveState = state ?: if (pressed) NeumState.Pressed else NeumState.Raised
    val interactive = onClick != null || onLongClick != null

    Box(
        modifier = modifier
            .scale(animatedScale)
            .neumorphic(
                state = effectiveState,
                palette = palette,
                shape = shape,
                elevation = elevation,
                backgroundColor = fill,
            )
            // Clip *after* the shadows, not before.
            //
            // `neumorphic` paints its two offset shadows with `drawBehind`, and they
            // deliberately extend past the node's bounds — that fringe is the entire
            // depth cue. Clipping first cut them off, so every card lost its shadow
            // while the recessed wells kept theirs, and a card next to an inset no
            // longer looked like the same family. The clip still exists, so children
            // cannot paint over the fringes.
            .clip(shape)
            .then(if (sheen) Modifier.neumorphicSheen(palette) else Modifier)
            .then(
                if (interactive) {
                    Modifier.combinedClickable(
                        interactionSource = interaction,
                        indication = null,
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
 * A recessed container: search fields, pill rows, progress tracks and the
 * category tabs all sit *inside* the page rather than on top of it.
 */
@Composable
fun NeumInset(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    elevation: Dp = 6.dp,
    backgroundColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = NeumTheme.colors
    Box(
        modifier = modifier.neumorphic(
            state = NeumState.Inset,
            palette = palette,
            shape = shape,
            elevation = elevation,
            backgroundColor = if (backgroundColor == Color.Unspecified) palette.base else backgroundColor,
        ),
        content = content,
    )
}

/**
 * A raised circular control: transport buttons, dial keys, header icons.
 *
 * ## Touch target
 *
 * The visual diameter is often 28–42.dp — a 48.dp circle next to a row of text
 * looks like a button drawn by someone who had not seen the row. `combinedClickable`
 * inside [NeumSurface] sizes its hit area to the node, so those controls used to
 * have exactly that smaller area to hit: 30.dp is 62% of the 48.dp Android
 * minimum, and at 26.dp most of a thumb press missed.
 *
 * The fix is a transparent hit box of at least [MIN_TOUCH_TARGET], with the
 * circle centred inside it, so the artwork is unchanged but the target is the
 * size a fingertip actually occupies.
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
    // The outer box owns the click as well. Previously only the drawn circle was
    // clickable, so a 34 dp button still had a 34 dp target and the 48 dp box
    // around it was decoration. A tap on the margin now fires the same action;
    // taps on the circle itself are still handled by the surface (press feedback).
    Box(
        modifier = modifier
            .size(target)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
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
