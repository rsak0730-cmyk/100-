package com.aegisvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app-wide page background: a flat Material 3 `background` fill.
 *
 * The previous version layered blurred artwork, radial "reflection pools" and a
 * vertical scrim gradient over the page. That put non-token colours behind text
 * on every screen and was the single biggest source of contrast drift between
 * themes. The page is now exactly `colorScheme.background` everywhere, so the
 * contrast ratios pinned by ContrastTest are the ratios users actually get.
 *
 * [imageAlpha] and [blurRadius] are retained for call-site compatibility and are
 * ignored.
 */
@Composable
fun HeroBackdrop(
    modifier: Modifier = Modifier,
    imageAlpha: Float = 0.30f,
    blurRadius: Dp = 24.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        content = content,
    )
}
