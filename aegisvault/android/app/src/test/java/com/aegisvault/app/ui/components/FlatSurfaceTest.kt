package com.aegisvault.app.ui.components

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the flat Material 3 surface contract.
 *
 * The previous version of this test asserted the neomorphic paint-before-clip
 * ordering. That engine (offset shadows, sheen, wells) has been removed in the
 * flat redesign, so this test now pins the replacement invariants, decidable
 * from source without an emulator:
 *
 *  - `NeumSurface` fills from the Material 3 colour scheme (never a palette
 *    shadow colour), clips its children to the shape, and uses the framework
 *    ripple for press feedback;
 *  - the old shadow-painting engine is actually gone from Neumorphism.kt, so
 *    it cannot creep back in behind a call site.
 *
 * This does not prove pixels on a device — only that the rendering path is the
 * flat one. Visual verification still needs a device/emulator run.
 */
class FlatSurfaceTest {

    private fun sourceFile(relative: String): File {
        val candidates = listOf(
            // Gradle runs unit tests with the module as the working directory.
            "src/main/java/com/aegisvault/app/$relative",
            // Fallback for running from the repo root.
            "aegisvault/android/app/src/main/java/com/aegisvault/app/$relative",
        )
        val file = candidates.map(::File).firstOrNull { it.exists() }
        assertTrue(
            "$relative not found; looked in ${candidates.joinToString()} from " +
                File(".").absolutePath,
            file != null,
        )
        return file!!
    }

    @Test
    fun `NeumSurface fills from the Material colour scheme`() {
        val text = sourceFile("ui/components/NeumSurface.kt").readText()
        assertTrue(
            "NeumSurface must fill from MaterialTheme.colorScheme",
            text.contains("MaterialTheme.colorScheme.surface"),
        )
        assertFalse(
            "NeumSurface must not use the removed neumorphic shadow engine",
            text.contains(".neumorphic("),
        )
    }

    @Test
    fun `NeumSurface clips children and uses the framework ripple`() {
        val text = sourceFile("ui/components/NeumSurface.kt").readText()
        assertTrue("surface must clip children to its shape", text.contains(".clip(shape)"))
        assertTrue(
            "press feedback must be the standard ripple, not a scale/shadow swap",
            text.contains("ripple()"),
        )
        assertFalse(
            "press-scale animation must stay removed",
            text.contains("Motion.PRESS_SCALE"),
        )
    }

    @Test
    fun `the neumorphic shadow engine is gone`() {
        val text = sourceFile("ui/theme/Neumorphism.kt").readText()
        assertFalse("drawBehind shadow painting must not return", text.contains("drawBehind"))
        assertFalse("the neumorphic modifier must stay deleted", text.contains("fun Modifier.neumorphic"))
        assertFalse("gradient brushes must stay out of the theme layer", text.contains("Brush."))
    }
}
