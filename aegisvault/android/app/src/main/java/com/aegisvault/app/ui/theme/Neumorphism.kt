package com.aegisvault.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The three neomorphic states a surface can be in.
 *
 * - [Raised]  extruded out of the page: highlight top-left, shadow bottom-right.
 * - [Pressed] extruded but pushed slightly in; used for buttons while tapped.
 * - [Inset]   carved into the page: the shadow falls *inside* the top-left edge
 *             and the highlight inside the bottom-right one. This is what makes
 *             search bars and pills read as recessed.
 */
enum class NeumState { Raised, Pressed, Inset }

/**
 * The neomorphism engine.
 *
 * Real neomorphism needs two blurred offset shadows per shape plus, for inset
 * surfaces, a clipped inner gradient. Compose has no blur primitive, so the
 * shadows are drawn as soft elliptical gradients behind the shape:
 *
 * ```
 *  Raised                          Inset
 *  ┌────────────────┐              ┌────────────────┐
 *  │ ░ highlight    │              │ ▓ shadow       │
 *  │              ▓ │              │                │
 *  └────────────────┘              └────────────────┘
 * ```
 *
 * For [Raised]/[Pressed] the gradient is painted *behind* the content, so the
 * card's own background covers the middle and only the fringes show.
 * For [Inset] the content is clipped and the gradient painted *on top*, which
 * produces the recessed look with no layout changes.
 *
 * @param state which of the three looks to draw.
 * @param palette the active palette (supplies highlight/shadow/base).
 * @param shape outline of the surface; corners are respected.
 * @param elevation how far the light/shadow are pushed. 6.dp reads as subtle,
 *        12.dp as clearly raised. Keeping the two offsets equal is what keeps
 *        neomorphism looking like *one* light source rather than a drop shadow.
 * @param blur softness multiplier applied to [elevation] for the falloff.
 * @param spread additional outward extension of the shadow gradients, harmless
 *        bleed used to avoid hard edges at large corner radii.
 * @param backgroundColor the colour the shape is filled with. Defaults to the
 *        palette surface; pass [Color.Transparent] to leave it unfilled (useful
 *        when the caller paints its own gradient inside).
 */
fun Modifier.neumorphic(
    state: NeumState = NeumState.Raised,
    palette: NeumPalette,
    shape: Shape = RoundedCornerShape(20.dp),
    elevation: Dp = 8.dp,
    blur: Float = 1.6f,
    spread: Dp = 1.dp,
    backgroundColor: Color = palette.surface,
): Modifier = composedNeumorphism(
    state = state,
    palette = palette,
    shape = shape,
    elevation = elevation,
    blur = blur,
    spread = spread,
    backgroundColor = backgroundColor,
)

/**
 * Explicit overload that also takes the accent glow. Kept separate so the
 * common case stays a readable `Modifier.neumorphic(palette = ...)`.
 */
fun Modifier.neumorphicAccent(
    palette: NeumPalette,
    state: NeumState = NeumState.Raised,
    shape: Shape = RoundedCornerShape(20.dp),
    elevation: Dp = 10.dp,
    glowRadius: Dp = 18.dp,
    backgroundColor: Color = palette.surface,
): Modifier = this
    .then(
        Modifier.drawBehind {
            val radius = shape.cornerRadiusPx(size, this)
            drawAccentGlow(palette.accentGlow, glowRadius.toPx(), radius)
        },
    )
    .neumorphic(
        state = state,
        palette = palette,
        shape = shape,
        elevation = elevation,
        backgroundColor = backgroundColor,
    )

private fun Modifier.composedNeumorphism(
    state: NeumState,
    palette: NeumPalette,
    shape: Shape,
    elevation: Dp,
    blur: Float,
    spread: Dp,
    backgroundColor: Color,
): Modifier =
    if (state == NeumState.Inset) {
        this
            .drawBehind {
                // The recessed well is opaque: without this the inset shadows
                // would composite over whatever is behind the composable (usually
                // a sibling card), which looks like a smudge rather than a groove.
                drawShapeFill(shape, backgroundColor)
            }
            .drawWithContent {
                drawContent()
                drawInset(palette, shape, elevation.toPx(), blur, spread.toPx())
            }
    } else {
        val depth = if (state == NeumState.Pressed) elevation * 0.55f else elevation
        this
            .drawBehind {
                drawRaised(palette, shape, depth.toPx(), blur, spread.toPx())
                drawShapeFill(shape, backgroundColor)
            }
    }

// ---------------------------------------------------------------------
// Raised / pressed
// ---------------------------------------------------------------------

private fun DrawScope.drawRaised(
    palette: NeumPalette,
    shape: Shape,
    depth: Float,
    blur: Float,
    spread: Float,
) {
    val radius = shape.cornerRadiusPx(size, this)
    val reach = blur * depth

    // Bottom-right shadow: the classic dark extrusion.
    drawSoftShadow(
        color = palette.shadow,
        bounds = Rect(
            left = depth + spread,
            top = depth + spread,
            right = size.width + depth + reach + spread,
            bottom = size.height + depth + reach + spread,
        ),
        radius = radius,
        featheredge = reach,
    )

    // Top-left light: warm highlight, slightly weaker than the shadow so the
    // surface looks lit rather than outlined.
    drawSoftShadow(
        color = palette.highlight.copy(alpha = highlightAlpha(palette)),
        bounds = Rect(
            left = -depth - spread,
            top = -depth - spread,
            right = size.width - depth + reach + spread,
            bottom = size.height - depth + reach + spread,
        ),
        radius = radius,
        featheredge = reach,
    )
}

// ---------------------------------------------------------------------
// Inset
// ---------------------------------------------------------------------

private fun DrawScope.drawInset(
    palette: NeumPalette,
    shape: Shape,
    depth: Float,
    blur: Float,
    spread: Float,
) {
    val path = shape.toPath(size, this)
    val reach = blur * depth

    clipPath(path) {
        // Inner shadow from the top-left. The rectangle starts well outside the
        // top-left corner and *ends* `depth` inside the bottom-right one, so the
        // only part of it inside the well is a band along the top and left edges.
        // Getting this offset direction wrong is the classic neomorphism bug: the
        // shadow then covers the whole well and the surface reads as a grey box.
        drawSoftShadow(
            color = palette.shadow,
            bounds = Rect(
                left = -depth - reach * 2f,
                top = -depth - reach * 2f,
                right = size.width + depth,
                bottom = size.height + depth,
            ),
            radius = 0f,
            featheredge = reach,
        )
        // Light spilling in from the bottom-right rim: the mirror image.
        drawSoftShadow(
            color = palette.highlight.copy(alpha = highlightAlpha(palette)),
            bounds = Rect(
                left = depth,
                top = depth,
                right = size.width + depth + reach * 2f,
                bottom = size.height + depth + reach * 2f,
            ),
            radius = 0f,
            featheredge = reach,
        )
    }

    // A hairline rim makes the recess unambiguous on low-DPI screens.
    drawPath(
        path = path,
        color = palette.shadow.copy(alpha = 0.45f),
        style = Stroke(width = 1f),
    )
}

// ---------------------------------------------------------------------
// Primitives
// ---------------------------------------------------------------------

/**
 * Paints one blurred, rounded-rect shadow by stacking a few concentric
 * round rects with falling alpha. Cheaper and more predictable than a real
 * blur, and it scales with the available size.
 */
private fun DrawScope.drawSoftShadow(
    color: Color,
    bounds: Rect,
    radius: Float,
    featheredge: Float,
) {
    if (featheredge <= 0f) {
        drawRoundRect(
            color = color,
            topLeft = bounds.topLeft,
            size = bounds.size,
            cornerRadius = CornerRadius(radius, radius),
        )
        return
    }

    val steps = 7
    for (i in steps downTo 1) {
        val t = i / steps.toFloat()
        // Outer steps are larger and fainter: an exponential falloff reads as blur.
        val expand = featheredge * t
        val alpha = (1f - t) * 0.30f + 0.045f
        drawRoundRect(
            color = color.copy(alpha = color.alpha * alpha),
            topLeft = Offset(bounds.left - expand, bounds.top - expand),
            size = Size(bounds.width + expand * 2f, bounds.height + expand * 2f),
            cornerRadius = CornerRadius(radius + expand, radius + expand),
        )
    }
}

private fun DrawScope.drawShapeFill(shape: Shape, color: Color) {
    if (color == Color.Transparent) return
    val path = shape.toPath(size, this)
    drawPath(path = path, color = color)
}

private fun DrawScope.drawAccentGlow(color: Color, radius: Float, corner: Float) {
    if (radius <= 0f || color.alpha == 0f) return
    drawRoundRect(
        brush = Brush.radialGradient(
            colors = listOf(color, Color.Transparent),
            center = Offset(size.width * 0.72f, size.height * 0.28f),
            radius = maxOf(size.width, size.height) * 0.85f + radius,
        ),
        topLeft = Offset(-radius, -radius),
        size = Size(size.width + radius * 2f, size.height + radius * 2f),
        cornerRadius = CornerRadius(corner + radius, corner + radius),
    )
}

/**
 * Light themes need a punchier highlight to read; dark themes need restraint or
 * the surface looks like it is glowing.
 */
private fun highlightAlpha(palette: NeumPalette): Float = if (palette.isLight) 0.95f else 0.62f

/**
 * Converts an arbitrary [Shape] outline into a [Path] for the given size.
 *
 * `createOutline` and `addOutline` both need a [Density]; inside `DrawScope`
 * there is one in scope, so callers pass `this` rather than this function
 * reaching for an ambient value it does not have.
 */
fun Shape.toPath(size: Size, density: Density): Path {
    val outline = createOutline(size, androidx.compose.ui.unit.LayoutDirection.Ltr, density)
    return Path().apply { addOutline(outline) }
}

/**
 * Reads the corner radius back out of the shape's outline.
 *
 * `RoundedCornerShape` does not expose its radius (the fields are internal), so
 * the only reliable way is to build the outline and inspect it. A `RoundRect`
 * gives us the radius directly; anything else falls back to a pill radius,
 * which is the safe choice for circles and custom shapes.
 */
private fun Shape.cornerRadiusPx(size: Size, density: Density): Float {
    val outline = createOutline(size, androidx.compose.ui.unit.LayoutDirection.Ltr, density)
    return when (outline) {
        is androidx.compose.ui.graphics.Outline.Rounded ->
            // Top-left is the corner the highlight sits on; use its radius.
            (outline.roundRect.topLeftCornerRadius.x +
                (outline.roundRect.bottomRightCornerRadius.x)).coerceAtLeast(0f) / 2f

        is androidx.compose.ui.graphics.Outline.Generic -> minOf(size.width, size.height) * 0.5f
        else -> 0f
    }
}

/**
 * A subtle vertical light gradient for the interior of large raised panels.
 * Neomorphic cards usually look flat when their fill is a single colour; this
 * adds the "porcelain" sheen without a third shadow.
 */
fun Modifier.neumorphicSheen(palette: NeumPalette, strength: Float = 0.10f): Modifier =
    this.drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    palette.highlight.copy(alpha = strength),
                    Color.Transparent,
                ),
            ),
        )
    }

/**
 * Very soft ambient occlusion used at the edges of the screen so the whole page
 * feels carved rather than pasted. Deliberately cheap: one gradient per call.
 */
fun Modifier.neumorphicWell(palette: NeumPalette, radius: Dp = 28.dp): Modifier =
    this.drawBehind {
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    palette.shadow.copy(alpha = 0.55f),
                    palette.base,
                    palette.highlight.copy(alpha = 0.35f),
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
            cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
        )
    }

/**
 * Draws a ring with an inner shadow: used by the vault dial and the biometric
 * ring, where a plain circular border would look flat.
 */
fun DrawScope.drawNeumorphicRing(
    palette: NeumPalette,
    center: Offset,
    radius: Float,
    strokeWidth: Float,
    progress: Float,
    glow: Boolean = true,
) {
    drawCircle(
        color = palette.shadow.copy(alpha = 0.7f),
        radius = radius,
        center = center + Offset(strokeWidth * 0.35f, strokeWidth * 0.35f),
        style = Stroke(width = strokeWidth),
    )
    drawCircle(
        color = palette.highlight.copy(alpha = highlightAlpha(palette)),
        radius = radius,
        center = center - Offset(strokeWidth * 0.35f, strokeWidth * 0.35f),
        style = Stroke(width = strokeWidth),
    )
    if (progress > 0f) {
        drawArc(
            brush = Brush.sweepGradient(
                listOf(
                    palette.accent.copy(alpha = 0.15f),
                    palette.accent,
                    palette.neonCyan,
                    palette.accent,
                ),
            ),
            startAngle = -90f,
            sweepAngle = 360f * progress.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = strokeWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        if (glow) {
            drawCircle(
                color = palette.accentGlow,
                radius = radius,
                center = center,
                style = Stroke(width = strokeWidth * 2.4f),
            )
        }
    }
}

/** Blend helper used by the shimmering header text. */
internal fun shimmerBrush(palette: NeumPalette, progress: Float): Brush {
    val shift = progress * 2f - 1f
    return Brush.linearGradient(
        colors = palette.shimmer,
        start = Offset(-400f + shift * 900f, 0f),
        end = Offset(400f + shift * 900f, 300f),
    )
}
