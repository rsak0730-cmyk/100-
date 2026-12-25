package com.aegisvault.app.ui.screens.auth

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.auth.AuthViewModel

/**
 * Liquid sign-in flow host.
 *
 * Renders inside [LiquidBackground] over the app's existing navigation: when
 * the auth gate is active and the user is not authenticated, this replaces
 * the nav host entirely; once authenticated, the normal unlock → vault flow
 * takes over unchanged. All five screens (Welcome, Login, Create account,
 * Forgot password, Verify email) live here; AnimatedContent gives the
 * between-screen motion, frozen when the system reduced-motion setting is on.
 */
@Composable
fun LiquidAuthHost(
    viewModel: AuthViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reducedMotion = remember(context) { animatorDurationScale(context) == 0f }

    LiquidBackground(modifier = modifier.fillMaxSize()) {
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
                    AuthViewModel.Screen.WELCOME -> WelcomeScreen(state, viewModel)
                    AuthViewModel.Screen.LOGIN -> LoginScreen(state, viewModel)
                    AuthViewModel.Screen.CREATE_ACCOUNT -> CreateAccountScreen(state, viewModel)
                    AuthViewModel.Screen.FORGOT_PASSWORD -> ForgotPasswordScreen(state, viewModel)
                    AuthViewModel.Screen.VERIFY_EMAIL -> VerifyEmailScreen(state, viewModel)
                }
            }
            if (state.showSuccess) {
                SuccessOverlay(Modifier.fillMaxSize())
            }
        }
    }
}

/** Shared scaffold: centred logo over a translucent panel, scrollable. */
@Composable
private fun AuthScaffold(
    logoSize: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CloudLockLogo(size = logoSize)
            Spacer(Modifier.height(22.dp))
            LiquidPanel(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun PanelTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun PrivacyLine(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Lock, contentDescription = null,
            tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "End-to-end encrypted. Your vault keys never leave this device.",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.55f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        modifier = modifier
            .height(52.dp)
            .clickable(enabled = enabled, onClick = onClick),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp),
        color = Color.White.copy(alpha = 0.08f),
        contentColor = Color.White,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, Color.White.copy(alpha = 0.22f),
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Inline error/notice stack shared by every auth screen. */
@Composable
private fun Banners(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    state.error?.let { message ->
        AuthErrorBanner(message = message, onRetry = viewModel::dismissError, modifier = Modifier.fillMaxWidth())
    }
    state.notice?.let { message ->
        AuthNoticeBanner(message = message, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun WelcomeScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    AuthScaffold(logoSize = 118.dp) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "TELEVAULT",
                style = MaterialTheme.typography.headlineLarge.copy(letterSpacing = 6.sp),
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = "Private cloud storage, sealed by your keys.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
            )
        }
        Banners(state, viewModel)
        GradientButton(
            text = "Create account",
            onClick = { viewModel.navigate(AuthViewModel.Screen.CREATE_ACCOUNT) },
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            text = "Sign in",
            onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.isMock) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                DemoModeChip()
            }
        }
        PrivacyLine()
    }
}

@Composable
private fun LoginScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    val context = LocalContext.current
    AuthScaffold(logoSize = 72.dp) {
        PanelTitle("Welcome back", "Sign in to continue to your vault.")
        Banners(state, viewModel)
        LiquidTextField(
            value = state.email,
            onValueChange = viewModel::onEmailChange,
            label = "Email address",
            modifier = Modifier.fillMaxWidth(),
            keyboardType = KeyboardType.Email,
            enabled = !state.busy,
        )
        LiquidTextField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = "Password",
            modifier = Modifier.fillMaxWidth(),
            isPassword = true,
            keyboardType = KeyboardType.Password,
            enabled = !state.busy,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.FORGOT_PASSWORD) },
                enabled = !state.busy,
            ) {
                Text("Forgot password?", color = Color(0xFF67E8F9))
            }
        }
        GradientButton(
            text = "Sign In",
            onClick = viewModel::submitSignIn,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
        )
        GoogleSignInButton(
            onClick = { viewModel.signInWithGoogle(context) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
            busy = state.busy,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("New here?", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.CREATE_ACCOUNT) },
                enabled = !state.busy,
            ) {
                Text("Create account", color = Color(0xFF67E8F9), fontWeight = FontWeight.SemiBold)
            }
        }
        if (state.isMock) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DemoModeChip() }
        }
        PrivacyLine()
    }
}

@Composable
private fun CreateAccountScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    AuthScaffold(logoSize = 72.dp) {
        PanelTitle("Create your account", "We'll email you a verification link to finish setting up.")
        Banners(state, viewModel)
        LiquidTextField(
            value = state.email, onValueChange = viewModel::onEmailChange,
            label = "Email address", modifier = Modifier.fillMaxWidth(),
            keyboardType = KeyboardType.Email, enabled = !state.busy,
        )
        LiquidTextField(
            value = state.password, onValueChange = viewModel::onPasswordChange,
            label = "Password (6+ characters)", modifier = Modifier.fillMaxWidth(),
            isPassword = true, keyboardType = KeyboardType.Password, enabled = !state.busy,
        )
        LiquidTextField(
            value = state.confirmPassword, onValueChange = viewModel::onConfirmPasswordChange,
            label = "Confirm password", modifier = Modifier.fillMaxWidth(),
            isPassword = true, keyboardType = KeyboardType.Password, enabled = !state.busy,
        )
        GradientButton(
            text = "Create account",
            onClick = viewModel::submitCreateAccount,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Already have an account?", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
                enabled = !state.busy,
            ) {
                Text("Sign in", color = Color(0xFF67E8F9), fontWeight = FontWeight.SemiBold)
            }
        }
        if (state.isMock) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DemoModeChip() }
        }
        PrivacyLine()
    }
}

@Composable
private fun ForgotPasswordScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    AuthScaffold(logoSize = 72.dp) {
        PanelTitle("Forgot password?", "Enter your account email and we'll send a reset link.")
        Banners(state, viewModel)
        LiquidTextField(
            value = state.email, onValueChange = viewModel::onEmailChange,
            label = "Email address", modifier = Modifier.fillMaxWidth(),
            keyboardType = KeyboardType.Email, enabled = !state.busy,
        )
        GradientButton(
            text = "Send reset link",
            onClick = viewModel::submitForgotPassword,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
        )
        TextButton(
            onClick = { viewModel.navigate(AuthViewModel.Screen.LOGIN) },
            modifier = Modifier.align(Alignment.CenterHorizontally),
            enabled = !state.busy,
        ) {
            Text("Back to sign in", color = Color(0xFF67E8F9))
        }
        PrivacyLine()
    }
}

@Composable
private fun VerifyEmailScreen(state: AuthViewModel.UiState, viewModel: AuthViewModel) {
    AuthScaffold(logoSize = 72.dp) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xFF22D3EE).copy(alpha = 0.16f),
                contentColor = Color(0xFF67E8F9),
            ) {
                Icon(
                    Icons.Outlined.MarkEmailUnread, contentDescription = null,
                    modifier = Modifier.padding(18.dp).size(34.dp),
                )
            }
            PanelTitle("Verify your email")
            Text(
                text = "We sent a verification link to ${state.user?.email ?: state.email}. " +
                    "Open it on this device, then continue.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
            )
        }
        Banners(state, viewModel)
        GradientButton(
            text = "I've verified — continue",
            onClick = viewModel::iHaveVerified,
            modifier = Modifier.fillMaxWidth(),
            busy = state.busy,
        )
        SecondaryButton(
            text = "Resend verification email",
            onClick = viewModel::resendVerification,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
        )
        TextButton(
            onClick = viewModel::signOut,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            enabled = !state.busy,
        ) {
            Text("Use a different account", color = Color.White.copy(alpha = 0.75f))
        }
    }
}

/** Brief animated confirmation shown before the auth gate lifts. */
@Composable
private fun SuccessOverlay(modifier: Modifier = Modifier) {
    val scale = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
    }
    Box(
        modifier = modifier.background(LiquidDeepNavy.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(
                shape = CircleShape,
                color = Color.Transparent,
                modifier = Modifier.size((96 * scale.value).dp),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF22D3EE), Color(0xFF8B5CF6)),
                            ),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Check, contentDescription = null,
                        tint = Color.White, modifier = Modifier.size(48.dp),
                    )
                }
            }
            Text(
                text = "Welcome back",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}
