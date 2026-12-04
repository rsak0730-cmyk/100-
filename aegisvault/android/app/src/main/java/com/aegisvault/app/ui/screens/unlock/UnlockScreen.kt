package com.aegisvault.app.ui.screens.unlock

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.ui.components.AmbientGlow
import com.aegisvault.app.ui.components.BiometricRing
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.components.NeonButton
import com.aegisvault.app.ui.theme.AegisColors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Frosted full-screen unlock / first-run setup.
 *
 * The PIN is entered on a custom keypad instead of a text field: no keyboard
 * IME buffer, no autofill, and no text-selection surface that an overlay could
 * read.
 */
@Composable
fun UnlockScreen(
    viewModel: UnlockViewModel,
    onUnlocked: () -> Unit,
    onBiometricRequested: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    val shake = remember { Animatable(0f) }

    LaunchedEffect(state.unlocked) {
        if (state.unlocked) onUnlocked()
    }

    LaunchedEffect(state.error) {
        if (state.error != null) {
            shake.animateTo(1f, tween(60))
            shake.animateTo(-1f, tween(60))
            shake.animateTo(0f, tween(60))
            pin = ""
            confirmPin = ""
            confirming = false
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.biometricAvailable, state.biometricEnrolled, state.needsSetup) {
        if (!state.needsSetup && state.biometricAvailable && state.biometricEnrolled && !state.isBusy) {
            onBiometricRequested()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(AegisColors.Abyss, Color(0xFF07101F), AegisColors.Abyss),
                ),
            ),
    ) {
        AmbientGlow(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(420.dp),
            color = AegisColors.Cyan,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(64.dp))

            Text(
                text = "AEGISVAULT",
                style = MaterialTheme.typography.labelMedium,
                color = AegisColors.Cyan.copy(alpha = 0.85f),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (state.needsSetup) "Create your key" else "Welcome back",
                style = MaterialTheme.typography.headlineLarge,
                color = AegisColors.TextPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (state.needsSetup) {
                    "Your PIN wraps a random 256-bit vault key. It never leaves this device."
                } else {
                    "Unlock to decrypt your library."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = AegisColors.TextSecondary,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(26.dp))

            if (!state.needsSetup) {
                BiometricRing(active = !state.isBusy)
            } else {
                GlassSurface(
                    modifier = Modifier.size(124.dp),
                    shape = RoundedCornerShape(36.dp),
                    accent = AegisColors.Violet,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = AegisColors.Violet,
                            modifier = Modifier.size(44.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(26.dp))

            PinDots(
                count = if (confirming) confirmPin.length else pin.length,
                max = MAX_PIN_LENGTH,
                accent = if (confirming) AegisColors.Violet else AegisColors.Cyan,
                modifier = Modifier.graphicsLayer { translationX = shake.value * 10f },
            )

            Spacer(Modifier.height(8.dp))

            AnimatedVisibility(
                visible = state.needsSetup && confirming,
                enter = fadeIn() + slideInVertically(),
                exit = fadeOut(),
            ) {
                Text(
                    text = "Confirm your PIN",
                    style = MaterialTheme.typography.labelMedium,
                    color = AegisColors.Violet,
                )
            }

            AnimatedVisibility(visible = state.error != null) {
                Text(
                    text = state.error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = AegisColors.Danger,
                )
            }

            Spacer(Modifier.weight(1f))

            NumberPad(
                enabled = !state.isBusy,
                onDigit = { digit ->
                    if (confirming) {
                        if (confirmPin.length < MAX_PIN_LENGTH) confirmPin += digit
                    } else if (pin.length < MAX_PIN_LENGTH) {
                        pin += digit
                    }
                },
                onBackspace = {
                    if (confirming) {
                        if (confirmPin.isNotEmpty()) confirmPin = confirmPin.dropLast(1)
                        else if (pin.isNotEmpty()) pin = pin.dropLast(1)
                    } else if (pin.isNotEmpty()) {
                        pin = pin.dropLast(1)
                    }
                },
            )

            Spacer(Modifier.height(14.dp))

            NeonButton(
                text = when {
                    state.isBusy -> "Working…"
                    state.needsSetup && !confirming -> "Continue"
                    state.needsSetup && confirming -> "Create vault"
                    else -> "Unlock"
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = when {
                    state.isBusy -> false
                    state.needsSetup && !confirming -> pin.length >= 6
                    state.needsSetup && confirming -> confirmPin.length >= 6
                    else -> pin.length >= 6
                },
                loading = state.isBusy,
                onClick = {
                    if (!state.needsSetup) {
                        viewModel.unlockWithPin(pin)
                        return@NeonButton
                    }
                    if (!confirming) {
                        confirming = true
                    } else if (pin == confirmPin) {
                        viewModel.createVault(pin)
                    } else {
                        viewModel.showError("PINs do not match")
                    }
                },
            )

            if (!state.needsSetup && state.biometricAvailable) {
                Spacer(Modifier.height(10.dp))
                GlassSurface(
                    shape = RoundedCornerShape(50),
                    accent = AegisColors.Violet,
                    onClick = { if (!state.isBusy) onBiometricRequested() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fingerprint,
                            contentDescription = null,
                            tint = AegisColors.Violet,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Use biometrics",
                            style = MaterialTheme.typography.labelLarge,
                            color = AegisColors.TextPrimary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PinDots(
    count: Int,
    max: Int,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        repeat(max) { index ->
            val filled = index < count
            Box(
                modifier = Modifier
                    .size(if (filled) 13.dp else 11.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (filled) accent else AegisColors.GlassFillStrong),
            )
        }
    }
}

@Composable
private fun NumberPad(
    enabled: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
) {
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf("", "0", "\u232B"),
    )
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        for (row in rows) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                for (key in row) {
                    if (key.isEmpty()) {
                        Spacer(Modifier.weight(1f))
                        continue
                    }
                    val isBackspace = key == "\u232B"
                    GlassSurface(
                        modifier = Modifier
                            .weight(1f)
                            .height(58.dp),
                        shape = RoundedCornerShape(18.dp),
                        accent = if (isBackspace) AegisColors.Violet else AegisColors.Cyan,
                        onClick = {
                            if (!enabled) return@GlassSurface
                            if (isBackspace) onBackspace() else onDigit(key)
                        },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (isBackspace) {
                                Icon(
                                    imageVector = Icons.Outlined.Backspace,
                                    contentDescription = "Delete",
                                    tint = AegisColors.TextSecondary,
                                    modifier = Modifier.size(22.dp),
                                )
                            } else {
                                Text(
                                    text = key,
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = AegisColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_PIN_LENGTH = 8
