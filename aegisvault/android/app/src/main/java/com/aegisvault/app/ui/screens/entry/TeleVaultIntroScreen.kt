package com.aegisvault.app.ui.screens.entry

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegisvault.app.R
import com.aegisvault.app.ui.screens.auth.GlassSecondaryButton
import com.aegisvault.app.ui.screens.auth.OrbitalRings
import com.aegisvault.app.ui.screens.auth.PrimaryActionButton
import com.aegisvault.app.ui.screens.auth.TeleVaultArtwork
import com.aegisvault.app.ui.screens.auth.TeleVaultBackdrop
import com.aegisvault.app.ui.screens.auth.TeleVaultDarkSystemBars
import com.aegisvault.app.ui.screens.auth.TeleVaultEmblem
import com.aegisvault.app.ui.screens.auth.rememberTeleVaultReducedMotion
import com.aegisvault.app.ui.theme.TeleVaultColors
import com.aegisvault.app.ui.theme.TeleVaultType
import kotlinx.coroutines.launch

/**
 * First-launch intro: cinematic welcome, then a four-page onboarding tour,
 * then the normal entry flow (login when the auth gate is on, PIN unlock
 * otherwise). Shown only when `decideIntro` says so — established installs
 * never reach this host. Finishing (or skipping) persists via the caller's
 * `onFinished`; replaying from Settings lands here with [isReplay] so Back
 * can cancel out to where the user was.
 */
@Composable
fun TeleVaultIntroHost(
    isReplay: Boolean,
    onFinished: () -> Unit,
    onCancelReplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberTeleVaultReducedMotion()
    val context = LocalContext.current
    TeleVaultDarkSystemBars()
    var onboarding by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = !onboarding) {
        if (isReplay) onCancelReplay()
        else (context as? Activity)?.moveTaskToBack(true)
    }

    TeleVaultBackdrop(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = onboarding,
            transitionSpec = {
                val duration = if (reducedMotion) 0 else 340
                (fadeIn(animationSpec = tween(duration)) togetherWith
                    fadeOut(animationSpec = tween(duration)))
            },
            label = "intro-step",
            modifier = Modifier.fillMaxSize(),
        ) { showOnboarding ->
            if (showOnboarding) {
                OnboardingPager(
                    reducedMotion = reducedMotion,
                    onFinished = onFinished,
                    onExitToWelcome = { onboarding = false },
                )
            } else {
                WelcomeContent(
                    onGetStarted = { onboarding = true },
                    onAlreadyHaveAccount = onFinished,
                )
            }
        }
    }
}

/** Accent-coloured substring helper for editorial headlines. */
private fun accented(full: String, accent: String): AnnotatedString {
    val at = full.indexOf(accent)
    if (at < 0) return AnnotatedString(full)
    return buildAnnotatedString {
        append(full.substring(0, at))
        withStyle(SpanStyle(color = TeleVaultColors.cyan)) { append(accent) }
        append(full.substring(at + accent.length))
    }
}

@Composable
private fun WelcomeContent(
    onGetStarted: () -> Unit,
    onAlreadyHaveAccount: () -> Unit,
) {
    val reducedMotion = rememberTeleVaultReducedMotion()
    val entrance = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reducedMotion) entrance.animateTo(1f, animationSpec = tween(750))
    }
    val p = entrance.value
    val density = LocalDensity.current
    val risePx = with(density) { (1f - p) * 18.dp.toPx() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.graphicsLayer { alpha = p; translationY = risePx },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TeleVaultEmblem(Modifier.size(34.dp))
            Text(
                text = "TELEVAULT",
                style = TeleVaultType.title.copy(letterSpacing = 4.sp, fontSize = 22.sp),
                color = TeleVaultColors.textPrimary,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .aspectRatio(1080f / 905f)
                .graphicsLayer {
                    alpha = p
                    translationY = risePx
                    val s = 0.96f + 0.04f * p
                    scaleX = s
                    scaleY = s
                },
        ) {
            OrbitalRings(Modifier.fillMaxSize(), reducedMotion = reducedMotion)
            TeleVaultArtwork(
                resId = R.drawable.tele_vault_welcome,
                contentDescription = "Illustration of a glass cloud vault orb over glowing orbital rings",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
            )
        }
        Column(
            modifier = Modifier.graphicsLayer { alpha = p; translationY = risePx },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "PRIVATE CLOUD STORAGE",
                style = TeleVaultType.eyebrow,
                color = TeleVaultColors.cyan,
                textAlign = TextAlign.Center,
            )
            Text(
                text = accented("Your files.\nYour private space.", "private space"),
                style = TeleVaultType.display,
                color = TeleVaultColors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Store, stream and play your media from anywhere — protected by " +
                    "encryption tied to your account and vault key.",
                style = TeleVaultType.body,
                color = TeleVaultColors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 380.dp),
            )
        }
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .graphicsLayer { alpha = p; translationY = risePx },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PrimaryActionButton(
                text = "Get started",
                onClick = onGetStarted,
                modifier = Modifier.fillMaxWidth(),
            )
            GlassSecondaryButton(
                text = "I already have an account",
                onClick = onAlreadyHaveAccount,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private data class IntroPage(
    val artworkRes: Int,
    val artworkDescription: String,
    /** Artwork aspect ratio (width / height) of the source image. */
    val aspect: Float,
    val eyebrow: String,
    val headline: String,
    val accentWord: String,
    val body: String,
)

private val INTRO_PAGES: List<IntroPage> = listOf(
    IntroPage(
        artworkRes = R.drawable.tele_vault_cloud,
        artworkDescription = "Illustration of a glass cloud floating over layered folders",
        aspect = 720f / 1080f,
        eyebrow = "01 · EVERYWHERE",
        headline = "Your files. Everywhere.",
        accentWord = "Everywhere.",
        body = "Store photos, videos, music and documents in your private cloud, " +
            "organise them into folders, and open them on the devices where you're signed in.",
    ),
    IntroPage(
        artworkRes = R.drawable.tele_vault_shield,
        artworkDescription = "Illustration of a glass shield with a glowing keyhole inside an orbital ring",
        aspect = 1f,
        eyebrow = "02 · PRIVATE BY DESIGN",
        headline = "Private by design.",
        accentWord = "by design.",
        body = "Your vault is protected by encryption on this device, and your master key " +
            "is wrapped by your vault PIN — it never leaves this device unwrapped. " +
            "Your account email is verified before access is granted.",
    ),
    IntroPage(
        artworkRes = R.drawable.tele_vault_media,
        artworkDescription = "Illustration of floating glass photo, video and music cards",
        aspect = 1.5f,
        eyebrow = "03 · YOUR MEDIA",
        headline = "Take your media with you.",
        accentWord = "media",
        body = "Stream videos, play music, and view photos in their original quality — " +
            "inside the secure viewer, without exposing the underlying files.",
    ),
    IntroPage(
        artworkRes = R.drawable.tele_vault_door,
        artworkDescription = "Illustration of a glowing circular vault door with floating file cards",
        aspect = 1.5f,
        eyebrow = "04 · YOUR RULES",
        headline = "Your vault. Your rules.",
        accentWord = "Your rules.",
        body = "Upload and download, organise folders and playlists, restore from " +
            "trash within 30 days, and control encryption, sharing and backups in Settings.",
    ),
)

@Composable
private fun OnboardingPager(
    reducedMotion: Boolean,
    onFinished: () -> Unit,
    onExitToWelcome: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { INTRO_PAGES.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage

    fun goTo(target: Int) {
        scope.launch {
            if (reducedMotion) pagerState.scrollToPage(target)
            else pagerState.animateScrollToPage(target)
        }
    }

    BackHandler(enabled = true) {
        if (pagerState.currentPage > 0) goTo(pagerState.currentPage - 1)
        else onExitToWelcome()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            AnimatedVisibility(visible = currentPage < INTRO_PAGES.lastIndex) {
                TextButton(onClick = onFinished, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Skip", style = TeleVaultType.link, color = TeleVaultColors.textSecondary)
                }
            }
        }
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { page ->
            // Per-page offset in page-widths (positive = page sits to the
            // right), derived from the pager's settled page + in-flight
            // fraction; continuous across the halfway page flip.
            val pageOffset = (page - pagerState.currentPage).toFloat() -
                pagerState.currentPageOffsetFraction
            OnboardingPageContent(
                page = INTRO_PAGES[page],
                fraction = pageOffset,
                reducedMotion = reducedMotion,
            )
        }
        OnboardingControls(
            currentPage = currentPage,
            onBack = { goTo(pagerState.currentPage - 1) },
            onContinue = {
                if (pagerState.currentPage == INTRO_PAGES.lastIndex) onFinished()
                else goTo(pagerState.currentPage + 1)
            },
        )
    }
}

@Composable
private fun OnboardingControls(
    currentPage: Int,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 92.dp)) {
            if (currentPage > 0) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Back", style = TeleVaultType.link, color = TeleVaultColors.textSecondary)
                }
            }
        }
        OnboardingIndicator(
            currentPage = currentPage,
            modifier = Modifier.weight(1f),
        )
        PrimaryActionButton(
            text = if (currentPage == INTRO_PAGES.lastIndex) "Open TeleVault" else "Continue",
            onClick = onContinue,
            modifier = Modifier.widthIn(min = 136.dp),
        )
    }
}

@Composable
private fun OnboardingIndicator(currentPage: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.semantics {
            contentDescription = "Onboarding page ${currentPage + 1} of ${INTRO_PAGES.size}"
        },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        INTRO_PAGES.forEachIndexed { index, _ ->
            val selected = index == currentPage
            val width by animateDpAsState(
                targetValue = if (selected) 26.dp else 8.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "indicator-pill",
            )
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .width(width)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        if (selected) TeleVaultColors.cyan
                        else Color.White.copy(alpha = 0.25f),
                    ),
            )
        }
    }
}

@Composable
private fun OnboardingPageContent(page: IntroPage, fraction: Float, reducedMotion: Boolean) {
    val entrance = remember(page.artworkRes) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(page.artworkRes) {
        if (!reducedMotion) entrance.animateTo(1f, animationSpec = tween(500))
    }
    val p = entrance.value

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        val landscape = maxWidth > maxHeight
        // Artwork size from the page aspect, capped so text always fits:
        // landscape gets 82% of the height; portrait 48% (or width-bound).
        val artHeight: Dp = if (landscape) {
            maxHeight * 0.82f
        } else {
            minOf(maxWidth / page.aspect, maxHeight * 0.48f)
        }
        val artWidth = artHeight * page.aspect

        if (landscape) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    PageArtwork(page, fraction, reducedMotion, p, artWidth, artHeight)
                }
                PageText(
                    page = page,
                    progress = p,
                    startAligned = true,
                    modifier = Modifier.weight(1.15f),
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                PageArtwork(page, fraction, reducedMotion, p, artWidth, artHeight)
                Spacer(Modifier.height(24.dp))
                PageText(
                    page = page,
                    progress = p,
                    startAligned = false,
                    modifier = Modifier.widthIn(max = 430.dp),
                )
            }
        }
    }
}

@Composable
private fun PageArtwork(
    page: IntroPage,
    fraction: Float,
    reducedMotion: Boolean,
    progress: Float,
    width: Dp,
    height: Dp,
) {
    val density = LocalDensity.current
    val maxShiftPx = with(density) { 36.dp.toPx() }
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .graphicsLayer {
                if (!reducedMotion) {
                    // Parallax: artwork drifts against the swipe, bounded so it
                    // never uncovers the frame edges noticeably.
                    translationX = (-fraction * maxShiftPx).coerceIn(-maxShiftPx, maxShiftPx)
                    val scaleDown = 1f - minOf(kotlin.math.abs(fraction), 1f) * 0.04f
                    scaleX = scaleDown
                    scaleY = scaleDown
                }
                alpha = progress
            },
    ) {
        TeleVaultArtwork(
            resId = page.artworkRes,
            contentDescription = page.artworkDescription,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun PageText(
    page: IntroPage,
    progress: Float,
    startAligned: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val risePx = with(density) { (1f - progress) * 14.dp.toPx() }
    val alignment = if (startAligned) Alignment.Start else Alignment.CenterHorizontally
    val textAlign = if (startAligned) TextAlign.Start else TextAlign.Center
    Column(
        modifier = modifier.graphicsLayer {
            alpha = progress
            translationY = risePx
        },
        horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = page.eyebrow,
            style = TeleVaultType.eyebrow,
            color = TeleVaultColors.cyan,
            textAlign = textAlign,
        )
        Text(
            text = accented(page.headline, page.accentWord),
            style = TeleVaultType.headline,
            color = TeleVaultColors.textPrimary,
            textAlign = textAlign,
        )
        Text(
            text = page.body,
            style = TeleVaultType.body,
            color = TeleVaultColors.textSecondary,
            textAlign = textAlign,
        )
    }
}
