package com.aegisvault.app.ui.screens.unlock

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.KeyframesSpec
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegisvault.app.ui.components.BiometricRing
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.components.VaultDial
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.launch

/**
 * First-run setup and unlock.
 *
 * One screen handles both states because the only difference is copy and which
 * action the primary button calls — and keeping it as one composable means the
 * dial, the PIN field and the biometric ring animate identically during the
 * transition from "create" to "unlock".
 *
 * The PIN field is a real `BasicTextField`-based inset well rather than a
 * row of dots: it gets the platform's PIN keyboard, supports paste, and remains
 * accessible to screen readers.
 */
@Composable
fun UnlockScreen(
    state: UnlockViewModel.UiState,
    onSubmitPin: (String) -> Unit,
    onConfirmSetup: (String, String) -> Unit,
    onBiometric: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val scope = rememberCoroutineScope()

    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }

    // One Float drives the whole wobble. The keyframes below specify absolute
    // offsets at absolute times, so `animateTo(0f)` traverses the wobble and lands
    // back on rest — no reset step, and a second failure re-runs it identically.
    val shakeOffset = remember { Animatable(0f) }
    val shakeSpec = remember { shakeKeyframes() }

    val settingUp = state.needsSetup
    val busy = state.isBusy

    // Shake on error: a short, decaying horizontal wobble reads as "rejected"
    // without a dialog the user has to dismiss.
    LaunchedEffect(state.error) {
        if (state.error != null) {
            shakeOffset.animateTo(targetValue = 0f, animationSpec = shakeSpec)
        }
    }

    fun submit() {
        if (settingUp) {
            when {
                pin.length < 6 -> return
                pin != confirmPin -> {
                    scope.launch {
                        shakeOffset.animateTo(targetValue = 0f, animationSpec = shakeSpec)
                    }
                    return
                }

                else -> {
                    onConfirmSetup(pin, confirmPin)
                    pin = ""
                    confirmPin = ""
                }
            }
        } else {
            if (pin.length < 4) return
            onSubmitPin(pin)
            // Keep the PIN if wrong so the user can correct one digit; the
            // ViewModel reports the error and the shake fires from the effect.
            if (state.error == null) pin = ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(34.dp))

        Text(
            text = "AEGIS VAULT",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textTertiary,
        )

        Spacer(Modifier.height(10.dp))

        ShimmerText(
            text = if (settingUp) "Create your vault" else "Welcome back",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = if (settingUp) {
                "Choose a PIN. It wraps a 256-bit key that never leaves this phone."
            } else {
                "Enter your PIN to decrypt the vault."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, start = 8.dp, end = 8.dp),
        )

        Spacer(Modifier.height(26.dp))

        // The sculpted dial: fills as the PIN approaches its minimum length.
        VaultDial(
            progress = (pin.length / 6f).coerceIn(0f, 1f),
            busy = busy,
            diameter = 158.dp,
            modifier = Modifier,
        )

        Spacer(Modifier.height(24.dp))

        // --- PIN well ----------------------------------------------------
        NeumInset(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = shakeOffset.value },
            shape = RoundedCornerShape(18.dp),
            elevation = 8.dp,
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = pin,
                onValueChange = { input ->
                    if (input.length <= MAX_PIN && input.all(Char::isDigit)) pin = input
                },
                singleLine = true,
                enabled = !busy,
                textStyle = MaterialTheme.typography.headlineMedium.copy(
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                    letterSpacing = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                visualTransformation = PasswordVisualTransformation(maskCharacter = '●'),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.Center) {
                        if (pin.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null,
                                    tint = palette.textTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (settingUp) "Choose a 6+ digit PIN" else "Enter PIN",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textTertiary,
                                )
                            }
                        }
                        inner()
                    }
                },
            )
        }

        if (settingUp) {
            Spacer(Modifier.height(12.dp))
            NeumInset(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                elevation = 8.dp,
            ) {
                androidx.compose.foundation.text.BasicTextField(
                    value = confirmPin,
                    onValueChange = { input ->
                        if (input.length <= MAX_PIN && input.all(Char::isDigit)) confirmPin = input
                    },
                    singleLine = true,
                    enabled = !busy,
                    textStyle = MaterialTheme.typography.headlineMedium.copy(
                        color = palette.textPrimary,
                        textAlign = TextAlign.Center,
                        letterSpacing = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    visualTransformation = PasswordVisualTransformation(maskCharacter = '●'),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.Center) {
                            if (confirmPin.isEmpty()) {
                                Text(
                                    text = "Repeat the PIN",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textTertiary,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
        }

        // --- error --------------------------------------------------------
        val error = state.error
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = palette.danger,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(20.dp))

        NeumButton(
            text = if (settingUp) "Create vault" else "Unlock",
            loading = busy,
            enabled = if (settingUp) {
                pin.length >= 6 && confirmPin.length >= 6
            } else {
                pin.length >= 4
            },
            onClick = ::submit,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(22.dp))

        // --- biometrics ---------------------------------------------------
        if (!settingUp && state.biometricAvailable && state.biometricEnrolled) {
            BiometricRing(
                enabled = !busy,
                onClick = onBiometric,
                pulsing = busy,
                diameter = 68.dp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Use fingerprint",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }

        Spacer(Modifier.height(20.dp))

        // --- key facts ----------------------------------------------------
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 6.dp,
            backgroundColor = palette.base,
        ) {
            Column(Modifier.padding(14.dp)) {
                KeyFact("Payload", "AES-256-CTR")
                Spacer(Modifier.height(6.dp))
                KeyFact("Key wrap", "PBKDF2 · 210k rounds")
                Spacer(Modifier.height(6.dp))
                KeyFact("Recovery", "None — PIN is the only key")
            }
        }

        Spacer(Modifier.height(36.dp))
    }
}

@Composable
private fun KeyFact(label: String, value: String) {
    val palette = NeumTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textSecondary,
        )
    }
}

private const val MAX_PIN = 12

/**
 * The rejection wobble: an asymmetric, decaying horizontal offset.
 *
 * Deliberately not a sine wave — real objects lose amplitude on each swing, and
 * the alternating magnitudes here (22, 18, 12, 8, 4) make that read instantly.
 * Specifying the values in `keyframes` (rather than animating a `sin()` of a
 * single float) keeps the motion reproducible frame for frame on any device,
 * which matters because this is the app's only error feedback.
 */
private fun shakeKeyframes(): KeyframesSpec<Float> =
    keyframes {
        durationMillis = 380
        0f at 0
        -22f at 55
        18f at 120
        -12f at 190
        8f at 260
        -4f at 320
        0f at 380
    }
