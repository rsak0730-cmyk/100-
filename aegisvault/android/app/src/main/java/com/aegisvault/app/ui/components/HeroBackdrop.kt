package com.aegisvault.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aegisvault.app.R
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The app-wide atmospheric backdrop.
 *
 * ## Why a backdrop and not a wallpaper
 *
 * Every screen sits on a dark, low-contrast page colour so neomorphic shadows have
 * room to read. Dropping a photograph behind the content would destroy that: the
 * image's own edges compete with the card fringes and text loses its ground. So the
 * art is drawn at 30% over the page colour, blurred, and then *scrimmed* — a vertical
 * gradient pulls the middle and the bottom back toward the page colour, which is
 * where the content actually sits.
 *
 * The result is a hint of neon and web lattice in the corners while the surface the
 * text sits on stays exactly the luminance it was designed for. That is the only
 * way to have artwork and 4.5:1 contrast at the same time.
 */
@Composable
fun HeroBackdrop(
    modifier: Modifier = Modifier,
    /** Opacity of the artwork before the scrim. */
    imageAlpha: Float = 0.30f,
    /**
     * Blur radius in dp. 24.dp is enough to dissolve the lattice into light without
     * the cost of the high-radius gaussian — this is drawn on every screen.
     */
    blurRadius: Dp = 24.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = NeumTheme.colors

    Box(modifier.fillMaxSize()) {
        // The art. `alpha` rather than a colour filter keeps the neon hues; a
        // darkened copy would read as a grey smudge.
        Image(
            painter = painterResource(R.drawable.bg_hero_webslinger),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .matchParentSize()
                .alpha(imageAlpha)
                .blur(blurRadius),
        )

        // Specular "light reflections": two very soft pools of colour that read as
        // light bouncing off the wet asphalt in the artwork. Drawn as radial
        // gradients rather than more image layers, so they cost one shader per frame
        // and scale to any screen without another asset.
        Canvas(Modifier.matchParentSize()) {
            drawReflectionPool(
                centre = Offset(size.width * 0.18f, size.height * 0.12f),
                radius = size.minDimension * 0.55f,
                colour = palette.accent.copy(alpha = 0.11f),
            )
            drawReflectionPool(
                centre = Offset(size.width * 0.92f, size.height * 0.38f),
                radius = size.minDimension * 0.45f,
                colour = Color(0xFFE0224B).copy(alpha = 0.09f),
            )
        }

        // The scrim. Opaque at the centre band and the bottom, transparent at the
        // top corners where the artwork is allowed to show. Without this the art at
        // 30% still costs roughly 1.5:1 of contrast on the text ramp.
        Box(
            Modifier
                .matchParentSize()
                .alpha(1f)
                .then(Modifier.fillMaxSize()),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to palette.base.copy(alpha = 0.55f),
                        0.28f to palette.base.copy(alpha = 0.80f),
                        0.62f to palette.base.copy(alpha = 0.92f),
                        1.00f to palette.base.copy(alpha = 0.96f),
                    ),
                )
            }
        }

        content()
    }
}

/** One soft radial pool of light. */
private fun DrawScope.drawReflectionPool(centre: Offset, radius: Float, colour: Color) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(colour, Color.Transparent),
            center = centre,
            radius = radius,
        ),
        radius = radius,
        center = centre,
    )
}
