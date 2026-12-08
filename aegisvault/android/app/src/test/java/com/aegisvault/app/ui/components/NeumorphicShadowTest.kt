package com.aegisvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Text
import com.aegisvault.app.ui.theme.NeumState
import com.aegisvault.app.ui.theme.AegisVaultTheme
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.ThemeMode
import com.aegisvault.app.ui.theme.neumorphic
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for the neumorphic depth cue.
 *
 * ## The bug these exist for
 *
 * `NeumSurface` used to apply `.clip(shape)` *before* `.neumorphic(...)`. The
 * neumorphic modifier paints its two offset shadows with `drawBehind`, deliberately
 * spilling past the node's bounds — that fringe is the entire depth cue. Clipping
 * first cut it off, so every card rendered as a flat rectangle while the recessed
 * wells kept their inner shadows. On a phone it read as "the boxes don't match the
 * text" and "the text and background are mixed together", because a card with no
 * shadow has no edge to separate it from the page.
 *
 * The assertions below capture the *pixels* just outside each shape's bounds. A
 * flat card, or a card whose shadow has been clipped, leaves that ring untouched.
 * They fail on the old ordering and pass on the new one.
 */
@RunWith(RobolectricTestRunner::class)
// Compose needs a real graphics pipeline to rasterise; LEGACY mode gives Robolectric
// the native canvas it requires for `captureToImage`.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class NeumorphicShadowTest {

    @get:Rule
    val compose = createComposeRule()

    /**
     * Device pixels per dp, captured from inside composition.
     *
     * `LocalDensity` is a composition local and cannot be read from a plain method,
     * so the value is read once in the theme wrapper and stored.
     */
    private var densityFromComposition: Float = 1f

    /**
     * Captures the composed scene and returns the darkest and lightest luminance in a
     * thin ring just outside [tag]'s bounds.
     *
     * The ring, not the interior: the interior is the fill, which is identical
     * whether or not a shadow was drawn. Only the fringe outside the shape proves the
     * shadow survived.
     */
    private fun fringeRange(tag: String): IntRange {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        // `boundsInRoot` is in *dp*; `captureToImage` returns *device pixels*. At
        // xxhdpi those differ by 3x, so measuring with the raw bounds sampled a ring
        // nowhere near the card and every assertion failed for the wrong reason.
        // Scaling by the real density is what makes the ring land on the fringe.
        val density = densityFromComposition
        val bounds = node.boundsInRoot
        val image = compose.onRoot().captureToImage().toPixelMap()
        // 6 dp of fringe, in device pixels.
        val pad = (6f * density).toInt().coerceAtLeast(4)

        var min = 255
        var max = 0
        val left = (bounds.left * density - pad).toInt().coerceAtLeast(0)
        val right = (bounds.right * density + pad).toInt().coerceAtMost(image.width - 1)
        val top = (bounds.top * density - pad).toInt().coerceAtLeast(0)
        val bottom = (bounds.bottom * density + pad).toInt().coerceAtMost(image.height - 1)

        fun scan(x: Int, y: Int) {
            if (x !in 0 until image.width || y !in 0 until image.height) return
            val c = image[x, y]
            val lum = (0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue)
            val v = (lum * 255).toInt().coerceIn(0, 255)
            if (v < min) min = v
            if (v > max) max = v
        }

        for (x in left..right) {
            scan(x, top)
            scan(x, bottom)
        }
        for (y in top..bottom) {
            scan(left, y)
            scan(right, y)
        }
        return min..max
    }

    @Composable
    private fun Scene(content: @Composable () -> Unit) {
        AegisVaultTheme(mode = ThemeMode.NEON_SKY) {
            densityFromComposition = androidx.compose.ui.platform.LocalDensity.current.density
            Box(Modifier.size(320.dp).background(NeumTheme.colors.base)) {
                content()
            }
        }
    }

    @Test
    fun `a raised card paints a shadow outside its bounds`() {
        compose.setContent {
            Scene {
                Box(
                    Modifier
                        .testTag("card")
                        .size(180.dp)
                        .neumorphic(
                            state = NeumState.Raised,
                            palette = NeumTheme.colors,
                            shape = RoundedCornerShape(20.dp),
                            elevation = 14.dp,
                        ),
                )
            }
        }
        val range = fringeRange("card")
        println("PROBE card: imageW=${compose.onRoot().captureToImage().width} density=$densityFromComposition range=${range.first}..${range.last}")
        // A shadow means the ring is not uniform: the dark side is darker than the
        // page, the light side is lighter. `spread` must be comfortably wider than
        // antialiasing noise.
        assertTrue(
            "expected a shadow fringe outside the card, got luminance ${range.first}..${range.last}",
            range.last - range.first >= 6,
        )
    }

    @Test
    fun `NeumSurface keeps its shadow and is not flattened by the clip`() {
        compose.setContent {
            Scene {
                NeumSurface(
                    modifier = Modifier.testTag("surface").size(180.dp),
                    shape = RoundedCornerShape(20.dp),
                    elevation = 14.dp,
                ) {
                    Text("Vault")
                }
            }
        }
        val range = fringeRange("surface")
        println("PROBE surface: range=${range.first}..${range.last}")
        assertTrue(
            "NeumSurface lost its depth cue — clip() is probably before neumorphic() again; " +
                "luminance ${range.first}..${range.last}",
            range.last - range.first >= 6,
        )
    }

    @Test
    fun `an inset well is visibly recessed`() {
        compose.setContent {
            Scene {
                NeumInset(
                    modifier = Modifier.testTag("well").size(180.dp),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 5.dp,
                ) {
                    Box(Modifier.size(1.dp))
                }
            }
        }
        val range = fringeRange("well")
        println("PROBE well: range=${range.first}..${range.last}")
        // The inset draws its own rim inside the bounds, so the comparison that
        // matters is against a flat fill: any groove produces a range.
        assertTrue(
            "inset well has no visible rim; luminance ${range.first}..${range.last}",
            range.last - range.first >= 4,
        )
    }
}
