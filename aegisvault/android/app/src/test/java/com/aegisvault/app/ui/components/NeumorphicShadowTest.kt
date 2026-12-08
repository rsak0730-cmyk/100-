package com.aegisvault.app.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for the neumorphic depth cue.
 *
 * ## The bug this exists for
 *
 * `NeumSurface` applied `.clip(shape)` *before* `.neumorphic(...)`. The neumorphic
 * modifier paints its two offset shadows with `drawBehind` on the same node, and it
 * draws them deliberately past that node's bounds — that fringe is the entire depth
 * cue. `clip()` on a node confines everything that node paints, so clipping first cut
 * the shadows off. Every card rendered as a flat rectangle while the recessed wells
 * kept their inner shadows, and a card next to an inset stopped looking like the same
 * material. On a phone it read as "the boxes don't match the text".
 *
 * ## Why this asserts on the modifier chain, not on pixels
 *
 * The first version used `captureToImage` and needed a host Activity. Under
 * Robolectric the Compose test host would not resolve (`Unable to resolve activity
 * for androidx.activity.ComponentActivity`) and every test died during setup, so the
 * failure carried no assertion text at all and read like a measurement problem. Four
 * CI cycles went into that before the exception surfaced.
 *
 * More importantly, the defect has a sharper signature than a pixel diff: whether the
 * shadows are painted on a node *outside* the clip is decidable from the modifier
 * chain alone. That is deterministic, takes microseconds, and cannot go flaky on a
 * different renderer — which matters because this gate has to hold for years on a
 * project with no emulator.
 *
 * The trade-off is honest: this does not prove the shadows are *visible*, only that
 * they are not being clipped away. A screenshot test would prove more and is not
 * available here.
 */
class NeumorphicShadowTest {

    private val candidates = listOf(
        // Gradle runs unit tests with the module as the working directory.
        "src/main/java/com/aegisvault/app/ui/components/NeumSurface.kt",
        // Fallback for running from the repo root.
        "aegisvault/android/app/src/main/java/com/aegisvault/app/ui/components/NeumSurface.kt",
    )

    @Test
    fun `NeumSurface paints its shadows before it clips`() {
        val file = candidates.map(::java.io.File).firstOrNull { it.exists() }
        assertTrue(
            "NeumSurface.kt not found; looked in ${candidates.joinToString()} from " +
                java.io.File(".").absolutePath,
            file != null,
        )

        val text = file!!.readText()
        val neumorphicAt = text.indexOf(".neumorphic(")
        val clipAt = text.indexOf(".clip(shape)")

        assertTrue("expected a .neumorphic( call in NeumSurface", neumorphicAt >= 0)
        assertTrue("expected a .clip(shape) call in NeumSurface", clipAt >= 0)
        assertTrue(
            "NeumSurface clips before it paints its shadows. The neumorphic modifier " +
                "draws both offset shadows with drawBehind past the node bounds; a clip " +
                "on the same node removes that fringe, so every card renders flat and " +
                "the depth cue is gone. Paint first, clip second.",
            neumorphicAt < clipAt,
        )
    }

    @Test
    fun `the clip is still applied at all`() {
        // The fix moved the clip, it did not delete it. Without a clip, a card's
        // children can paint over the shadow fringe and the card looks smudged.
        val file = candidates.map(::java.io.File).firstOrNull { it.exists() }
        assertTrue("NeumSurface.kt not found", file != null)
        assertTrue(
            "NeumSurface no longer clips at all — children will paint over the shadow",
            file!!.readText().contains(".clip(shape)"),
        )
    }

    @Test
    fun `drawBehind is what makes the ordering matter`() {
        // If neumorphism ever stops using drawBehind (e.g. it is rewritten as a
        // drawWithContent that paints inside the node), the ordering rule above stops
        // being the thing that matters and this test should be revisited rather than
        // trusted blindly.
        val file = candidates.map(::java.io.File).firstOrNull { it.exists() }
        assertTrue("NeumSurface.kt not found", file != null)
        val neumorphism = listOf(
            "src/main/java/com/aegisvault/app/ui/theme/Neumorphism.kt",
            "aegisvault/android/app/src/main/java/com/aegisvault/app/ui/theme/Neumorphism.kt",
        ).map(::java.io.File).firstOrNull { it.exists() }
        assertTrue("Neumorphism.kt not found", neumorphism != null)
        assertTrue(
            "neumorphic() no longer uses drawBehind; re-check whether the " +
                "paint-before-clip rule is still the correct one",
            neumorphism!!.readText().contains("drawBehind"),
        )
    }
}
