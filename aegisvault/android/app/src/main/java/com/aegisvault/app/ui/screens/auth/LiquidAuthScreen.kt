package com.aegisvault.app.ui.screens.auth

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.R
import com.aegisvault.app.auth.AuthViewModel
import com.aegisvault.app.ui.theme.TeleVaultColors
import com.aegisvault.app.ui.theme.TeleVaultType
import kotlinx.coroutines.delay

/**
 * TELEVAULT sign-in flow host.
 *
 * Renders inside [TeleVaultBackdrop] over the app's existing navigation: when
 * the auth gate is active and the user is not authenticated, this replaces
 * the nav host entirely; once authenticated, the normal PIN unlock → vault
 * flow takes over unchanged. All authentication itself stays in
 * [AuthViewModel] / `FirebaseAuthProvider` — this file is presentation only.
 *
 * The bare `WELCOME` state (fresh gate entry, or the state after sign-out)
 * lands on the same premium login as `LOGIN`: first-launch users arrive here
 * after the intro tour, returning users skip the tour entirely.
 */
@Composable
fun LiquidAuthHost(
    viewModel: AuthViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val reducedMotion = rememberTeleVaultReducedMotion()
    TeleVaultDarkSystemBars()

    TeleVaultBackdrop(modifier = modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = state.screen,
                transitionSpec = {
                    val duration = if (reducedMotion) 0 else 320
                    (fadeIn(animationSpec = tween(duration)) +
                        slideInHorizontally(animationSpec = tween(duration)) { it / 3 }) togetherWith
                        (fadeOut(animationSpec = tween(duration)) +
                            slideOutHorizontally(animationSpec = tween(duration)) { -it / 3 })
                },
                label = "auth-screen",
                modifier = Modifier.fillMaxSize(),
            ) { screen ->
                when (screen) {
                    AuthViewModel.Screen.WELCOME,
                    AuthViewModel.Screen.LOGIN -> TeleVaultLoginScreen(state, viewModel)

                    AuthViewModel.Screen.CREATE_ACCOUNT -> TeleVaultRegisterScreen(state, viewModel)
                    AuthViewModel.Screen.FORGOT_PASSWORD -> TeleVaultForgotPasswordScreen(state, viewModel)
                    AuthViewModel.Screen.VERIFY_EMAIL -> TeleVaultVerifyScreen(state, viewModel)
                }
            }
            if (state.showSuccess) {
                VaultOpeningOverlay(Modifier.fillMaxSize())
            }
        }
    }
}

/** Accent-coloured substring helper for editorial headlines. */
private fun accented(full: String, accent: String?): AnnotatedString {
    if (accent.isNullOrEmpty()) return AnnotatedString(full)
    val at = full.indexOf(accent)
    if (at < 0) return AnnotatedString(full)
    return buildAnnotatedString {
        append(full.substring(0, at))
        withStyle(SpanStyle(color = TeleVaultColors.cyan)) { append(accent) }
        append(full.substring(at + accent.length))
    }
}

/**
 * Shared entry scaffold: rendered emblem, eyebrow, editorial title and
 * subtitle over a scrollable, width-capped column, with the privacy line
 * pinned to the bottom above the system bars / keyboard.
 */
@Composable
private fun TeleVaultAuthScaffold(
    eyebrow: String,
    title: String,
    accentWord: String? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(6.dp))
            TeleVaultArtwork(
                resId = R.drawable.tele_vault_emblem,
                contentDescription = "TELEVAULT emblem",
                modifier = Modifier.size(78.dp),
                corner = 24.dp,
            )
            Text(
                text = eyebrow,
                style = TeleVaultType.eyebrow,
                color = TeleVaultColors.cyan,
                textAlign = TextAlign.Center,
            )
            Text(
                text = accented(title, accentWord),
                style = TeleVaultType.screenTitle,
                color = TeleVaultColors.textPrimary,
                textAlign = TextAlign.Center,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = TeleVaultType.bodyMedium,
                    color = TeleVaultColors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 380.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            content()
        }
        PrivacyLine(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 24.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PrivacyLine(modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Outlined.Lock,
            contentDescription = null,
            tint = TeleVaultColors.textMuted,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "End-to-end encrypted. Your vault keys never leave this device.",
            style = TeleVaultType.caption,
            color = TeleVaultColors.textMuted,
            textAlign = TextAlign.Center,
        )
    }
}

/** Inline error/notice stack shared by every auth screen. */
@Composable
private fun Banners(
    state: AuthViewModel.UiState,
    onErrorRetry: (() -> Unit)?,
) {
    state.error?.let { message ->
        AuthErrorBanner(
            message = message,
            onRetry = onErrorRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    state.notice?.let { message ->
        AuthNoticeBanner(message = message, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun DividerLine(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.14f)),
    )
}

@Composable
private fun TeleVaultLoginScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    val context = LocalContext.current
    // Email form starts expanded only if the user already typed an address
    // (e.g. returning from a failed attempt), so first-time visitors get the
    // one-tap Google choice first.
    var emailExpanded by rememberSaveable { mutableStateOf(state.email.isNotBlank()) }
    val passwordVisibility = remember { PasswordVisibilityState() }
    val passwordFocus = remember { FocusRequester() }
    val emailHint = TeleVaultAuthLogic.emailHint(state.email)
    val signInEnabled = !state.busy &&
        state.email.isNotBlank() &&
        state.password.isNotEmpty() &&
        emailHint == null

    TeleVaultAuthScaffold(
        eyebrow = "WELCOME BACK",
        title = "Welcome to your private space",
        accentWord = "private space",
        subtitle = "Sign in to open your vault. Your files stay encrypted on this device.",
    ) {
        Banners(state, onErrorRetry = viewModel::dismissError)
        GoogleLoginButton(
            onClick = { viewModel.signInWithGoogle(context) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
            busy = state.busy,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DividerLine(Modifier.weight(1f))
            Text(
                text = "or continue with email",
                style = TeleVaultType.caption,
                color = TeleVaultColors.textMuted,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            DividerLine(Modifier.weight(1f))
        }
        AnimatedVisibility(
            visible = emailExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuthenticationTextField(
                    value = state.email,
                    onValueChange = viewModel::onEmailChange,
                    label = "Email address",
                    modifier = Modifier.fillMaxWidth(),
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                    onKeyboardAction = { passwordFocus.requestFocus() },
                    enabled = !state.busy,
                    isError = emailHint != null,
                    supportingText = emailHint,
                )
                AuthenticationTextField(
                    value = state.password,
                    onValueChange = viewModel::onPasswordChange,
                    label = "Password",
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(passwordFocus),
                    isPassword = true,
                    passwordState = passwordVisibility,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    onKeyboardAction = { if (signInEnabled) viewModel.submitSignIn() },
                    enabled = !state.busy,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { viewModel.navigate(AuthViewModel.Screen.FORGOT_PASSWORD) },
                        enabled = !state.busy,
                    ) {
                        Text(
                            "Forgot password?",
                            color = TeleVaultColors.cyan,
                            style = TeleVaultType.link,
                        )
                    }
                }
                PrimaryActionButton(
                    text = "Sign in",
                    onClick = viewModel::submitSignIn,
                    modifier = Modifier.fillMaxWidth(),
                    busy = state.busy,
                    busyText = "Signing in…",
                    enabled = signInEnabled,
                )
            }
        }
        if (!emailExpanded) {
            GlassSecondaryButton(
                text = "Continue with email",
                onClick = { emailExpanded = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "New to TELEVAULT?",
                color = TeleVaultColors.textSecondary,
                style = TeleVaultType.bodyMedium,
            )
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.CREATE_ACCOUNT) },
                enabled = !state.busy,
            ) {
                Text(
                    "Create account",
                    color = TeleVaultColors.cyan,
                    style = TeleVaultType.link,
                )
            }
        }
        if (state.isMock) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DemoModeChip() }
        }
    }
}

/** Four-segment password-strength meter driven by [TeleVaultAuthLogic]. */
@Composable
private fun PasswordStrengthMeter(password: String, modifier: Modifier = Modifier) {
    val score = TeleVaultAuthLogic.passwordStrength(password)
    val label = TeleVaultAuthLogic.passwordStrengthLabel(password)
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(4) { index ->
                val filledColor = when {
                    score <= 1 -> Color(0xFFF87171)
                    score == 2 -> Color(0xFFFBBF24)
                    score == 3 -> TeleVaultColors.cyanDeep
                    else -> TeleVaultColors.success
                }
                val target = if (index < score) filledColor else Color.White.copy(alpha = 0.14f)
                val color by animateColorAsState(targetValue = target, label = "strength-segment")
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                        .background(color),
                )
            }
        }
        if (label != null) {
            Spacer(Modifier.width(10.dp))
            val labelColor = when (score) {
                0, 1 -> Color(0xFFF87171)
                2 -> Color(0xFFFBBF24)
                3 -> TeleVaultColors.cyanDeep
                else -> TeleVaultColors.success
            }
            Text(label, style = TeleVaultType.caption, color = labelColor)
        }
    }
}

@Composable
private fun TeleVaultRegisterScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    val passwordVisibility = remember { PasswordVisibilityState() }
    val confirmVisibility = remember { PasswordVisibilityState() }
    val passwordFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    val emailHint = TeleVaultAuthLogic.emailHint(state.email)
    val mismatch = TeleVaultAuthLogic.confirmMismatch(state.password, state.confirmPassword)
    val createEnabled = !state.busy &&
        emailHint == null &&
        state.email.isNotBlank() &&
        state.password.length >= 6 &&
        state.confirmPassword.isNotEmpty() &&
        !mismatch

    TeleVaultAuthScaffold(
        eyebrow = "CREATE ACCOUNT",
        title = "Your vault. Your rules.",
        accentWord = "Your rules.",
        subtitle = "Create your account — we'll email you a verification link to finish setting up.",
    ) {
        Banners(state, onErrorRetry = viewModel::dismissError)
        AuthenticationTextField(
            value = state.email,
            onValueChange = viewModel::onEmailChange,
            label = "Email address",
            modifier = Modifier.fillMaxWidth(),
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
            onKeyboardAction = { passwordFocus.requestFocus() },
            enabled = !state.busy,
            isError = emailHint != null,
            supportingText = emailHint,
        )
        AuthenticationTextField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = "Password (6+ characters)",
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(passwordFocus),
            isPassword = true,
            passwordState = passwordVisibility,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Next,
            onKeyboardAction = { confirmFocus.requestFocus() },
            enabled = !state.busy,
        )
        PasswordStrengthMeter(password = state.password)
        AuthenticationTextField(
            value = state.confirmPassword,
            onValueChange = viewModel::onConfirmPasswordChange,
            label = "Confirm password",
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(confirmFocus),
            isPassword = true,
            passwordState = confirmVisibility,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
            onKeyboardAction = { if (createEnabled) viewModel.submitCreateAccount() },
            enabled = !state.busy,
            isError = mismatch,
            supportingText = if (mismatch) "Passwords don't match." else null,
        )
        PrimaryActionButton(
            text = "Create account",
            onClick = viewModel::submitCreateAccount,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
            busyText = "Creating account…",
            enabled = createEnabled,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Already have an account?",
                color = TeleVaultColors.textSecondary,
                style = TeleVaultType.bodyMedium,
            )
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
                enabled = !state.busy,
            ) {
                Text(
                    "Sign in",
                    color = TeleVaultColors.cyan,
                    style = TeleVaultType.link,
                )
            }
        }
        if (state.isMock) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DemoModeChip() }
        }
    }
}

@Composable
private fun TeleVaultForgotPasswordScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    val resetSent = state.notice != null && state.error == null
    val emailHint = TeleVaultAuthLogic.emailHint(state.email)

    TeleVaultAuthScaffold(
        eyebrow = "PASSWORD RESET",
        title = if (resetSent) "Check your inbox" else "Forgot password?",
        accentWord = if (resetSent) "your inbox" else "password?",
        subtitle = if (resetSent) {
            null
        } else {
            "Enter your account email and we'll send you a reset link."
        },
    ) {
        Banners(state, onErrorRetry = viewModel::dismissError)
        if (resetSent) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = TeleVaultColors.cyanDeep.copy(alpha = 0.16f),
                    contentColor = TeleVaultColors.cyan,
                ) {
                    Icon(
                        Icons.Outlined.MarkEmailUnread,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(18.dp)
                            .size(34.dp),
                    )
                }
                Text(
                    text = state.notice.orEmpty(),
                    style = TeleVaultType.bodyMedium,
                    color = TeleVaultColors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                PrimaryActionButton(
                    text = "Back to sign in",
                    onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            AuthenticationTextField(
                value = state.email,
                onValueChange = viewModel::onEmailChange,
                label = "Email address",
                modifier = Modifier.fillMaxWidth(),
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done,
                onKeyboardAction = {
                    if (!state.busy && emailHint == null && state.email.isNotBlank()) {
                        viewModel.submitForgotPassword()
                    }
                },
                enabled = !state.busy,
                isError = emailHint != null,
                supportingText = emailHint,
            )
            PrimaryActionButton(
                text = "Send reset link",
                onClick = viewModel::submitForgotPassword,
                modifier = Modifier.fillMaxWidth(),
                busy = state.busy,
                busyText = "Sending…",
                enabled = !state.busy && emailHint == null && state.email.isNotBlank(),
            )
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
                enabled = !state.busy,
            ) {
                Text(
                    "Back to sign in",
                    color = TeleVaultColors.cyan,
                    style = TeleVaultType.link,
                )
            }
        }
    }
}

@Composable
private fun TeleVaultVerifyScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    val email = state.user?.email ?: state.email
    // Resend cooldown: the verification email was just sent by the flow that
    // brought us here, so start the clock on entry; each resend restarts it.
    // A Firebase rate-limit error still surfaces in the banner regardless.
    var lastSentAt by rememberSaveable(email) { mutableStateOf(0L) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        if (lastSentAt == 0L) lastSentAt = System.currentTimeMillis()
    }
    val canResend = TeleVaultAuthLogic.canResendVerification(lastSentAt, nowMs)
    LaunchedEffect(canResend, lastSentAt) {
        if (!canResend) {
            while (true) {
                delay(1_000)
                nowMs = System.currentTimeMillis()
                if (TeleVaultAuthLogic.canResendVerification(lastSentAt, nowMs)) break
            }
        }
    }
    val secondsLeft = TeleVaultAuthLogic.resendRemainingSeconds(lastSentAt, nowMs)

    TeleVaultAuthScaffold(
        eyebrow = "EMAIL VERIFICATION",
        title = "Verify your email",
        accentWord = "email",
        subtitle = null,
    ) {
        Banners(state, onErrorRetry = { viewModel.iHaveVerified() })
        Text(
            text = buildAnnotatedString {
                append("We sent a verification link to ")
                withStyle(
                    SpanStyle(
                        color = TeleVaultColors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    ),
                ) { append(email) }
                append(". Open it on this device, then continue.")
            },
            style = TeleVaultType.bodyMedium,
            color = TeleVaultColors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Column(
            modifier = Modifier.widthIn(max = 340.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VerifyStep(1, "Open the verification link in your inbox")
            VerifyStep(2, "Come back to TELEVAULT")
            VerifyStep(3, "Tap \"I've verified\" below")
        }
        PrimaryActionButton(
            text = "I've verified — continue",
            onClick = viewModel::iHaveVerified,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
            busyText = "Checking…",
            enabled = !state.busy,
        )
        GlassSecondaryButton(
            text = if (canResend) "Resend verification email" else "Resend in ${secondsLeft}s",
            onClick = {
                viewModel.resendVerification()
                lastSentAt = System.currentTimeMillis()
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && canResend,
        )
        TextButton(
            onClick = viewModel::signOut,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            enabled = !state.busy,
        ) {
            Text(
                "Use a different account",
                color = TeleVaultColors.textSecondary,
                style = TeleVaultType.link,
            )
        }
    }
}

@Composable
private fun VerifyStep(number: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = number.toString(),
            style = TeleVaultType.link,
            color = TeleVaultColors.cyan,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(28.dp),
        )
        Text(text, style = TeleVaultType.bodyMedium, color = TeleVaultColors.textSecondary)
    }
}

/**
 * Brief vault-opening confirmation shown before the auth gate lifts (the
 * ViewModel owns the timing). Bounded, non-interactive, and reduced to a
 * plain fade under reduced motion.
 */
@Composable
private fun VaultOpeningOverlay(modifier: Modifier = Modifier) {
    val reducedMotion = rememberTeleVaultReducedMotion()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, animationSpec = tween(if (reducedMotion) 1 else 700))
    }
    val p = progress.value
    val badgeProgress = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)

    Box(
        modifier = modifier.background(TeleVaultColors.bg.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(190.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val ringRadius = size.minDimension * (0.30f + 0.20f * p)
                    drawCircle(
                        color = TeleVaultColors.cyan.copy(
                            alpha = (0.55f * (1f - p * 0.65f)).coerceIn(0f, 1f),
                        ),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawCircle(
                        color = TeleVaultColors.electricBlue.copy(alpha = 0.35f * (1f - p)),
                        radius = ringRadius * 0.82f,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
                TeleVaultEmblem(
                    Modifier
                        .size(118.dp)
                        .graphicsLayer {
                            val s = 0.92f + 0.08f * p
                            scaleX = s
                            scaleY = s
                            alpha = 0.6f + 0.4f * p
                        },
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    TeleVaultColors.electricBlue,
                                    TeleVaultColors.cyanDeep,
                                ),
                            ),
                            CircleShape,
                        )
                        .graphicsLayer {
                            val s = 0.5f + 0.5f * badgeProgress
                            scaleX = s
                            scaleY = s
                            alpha = badgeProgress
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Check,
                        contentDescription = "Signed in",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            val density = LocalDensity.current
            val risePx = with(density) { 10.dp.toPx() }
            Text(
                text = "Welcome to TELEVAULT",
                style = TeleVaultType.title,
                color = TeleVaultColors.textPrimary,
                modifier = Modifier.graphicsLayer {
                    alpha = p
                    translationY = (1f - p) * risePx
                },
            )
        }
    }
}
