package com.aegisvault.app.ui.screens.applock

import android.app.Activity
import android.hardware.fingerprint.FingerprintManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.core.security.AppLockVerifier
import com.aegisvault.app.core.security.BiometricGate
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.NeumPalette
import kotlinx.coroutines.delay

/**
 * App Lock entry points: the one-time invitation sheet, the setup/manage
 * wizard, and the PIN gate shown at launch once configured.
 *
 * App Lock is a separate, optional layer in front of the vault unlock. Its
 * verifier record (PBKDF2, see [AppLockVerifier]) lives in SecureSettings
 * and never wraps or derives the vault master key; forgetting the App Lock
 * PIN can therefore never require key regeneration — manage mode re-creates
 * the record after the vault is open.
 */

/** How the setup dialog opens: first-time setup, or managing an existing PIN. */
enum class AppLockDialogMode { SETUP, MANAGE }

/** Human label for a stored auto-lock timeout choice. */
internal fun appLockTimeoutLabel(seconds: Int): String = when (seconds) {
    -1 -> "Never"
    0 -> "Immediately"
    30 -> "30 seconds"
    60 -> "1 minute"
    300 -> "5 minutes"
    else -> "$seconds seconds"
}

private val TIMEOUT_OPTIONS: List<Pair<Int, String>> = listOf(
    0 to "Immediately",
    30 to "30 seconds",
    60 to "1 minute",
    300 to "5 minutes",
    -1 to "Never",
)

// ---------------------------------------------------------------------------
// Invitation sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockInviteSheet(
    onSetup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = NeumTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                color = palette.accentSoft,
                shape = CircleShape,
                modifier = Modifier.size(64.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Text(
                text = "Protect your private space.",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Set an app password and enable supported biometrics to protect your vault.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 340.dp),
            )
            Button(
                onClick = onSetup,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Set up App Lock")
            }
            TextButton(onClick = onDismiss) {
                Text("Maybe later", color = palette.textSecondary)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// PIN attempt with shared rate limiting (gate + manage-mode verification)
// ---------------------------------------------------------------------------

private sealed interface PinAttempt {
    data object Success : PinAttempt
    data class Wrong(val lockedForMs: Long) : PinAttempt
    data class Locked(val remainingMs: Long) : PinAttempt
}

private fun attemptPin(container: AppContainer, pin: String, nowMs: Long = System.currentTimeMillis()): PinAttempt {
    val settings = container.settings
    val snapshot = settings.state.value
    val lockedUntil = snapshot.appLockLockedUntilMs
    if (nowMs < lockedUntil) return PinAttempt.Locked(lockedUntil - nowMs)
    val record = snapshot.appLockPinRecord
    if (record.isBlank()) return PinAttempt.Wrong(0L)
    return if (AppLockVerifier.verify(pin, record)) {
        settings.setAppLockFailureState(0, 0L)
        PinAttempt.Success
    } else {
        val count = snapshot.appLockFailCount + 1
        val backoff = AppLockVerifier.backoffMs(count)
        settings.setAppLockFailureState(count, if (backoff > 0L) nowMs + backoff else 0L)
        PinAttempt.Wrong(backoff)
    }
}

private fun lockoutMessage(remainingMs: Long): String {
    val seconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
    return "Too many incorrect attempts. Try again in ${seconds}s."
}

// ---------------------------------------------------------------------------
// Gate screen (shown at launch when App Lock is configured)
// ---------------------------------------------------------------------------

@Composable
fun AppLockGateScreen(
    container: AppContainer,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val context = LocalContext.current
    val settingsState by container.settings.state.collectAsStateWithLifecycle()
    val activity = context as? FragmentActivity
    val biometricGate = remember(activity) { activity?.let { BiometricGate(it) } }

    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowTick = System.currentTimeMillis()
        }
    }
    val lockedRemainingMs = (settingsState.appLockLockedUntilMs - nowTick).coerceAtLeast(0L)
    val biometricOffered = settingsState.appLockBiometricFingerprint || settingsState.appLockBiometricFace
    val canBiometric = biometricOffered && biometricGate?.canAuthenticate() == true

    fun submit() {
        when (val result = attemptPin(container, pin)) {
            PinAttempt.Success -> onUnlocked()
            is PinAttempt.Wrong -> {
                pin = ""
                error = if (result.lockedForMs > 0L) {
                    "Incorrect PIN. " + lockoutMessage(result.lockedForMs)
                } else {
                    "Incorrect PIN. Try again."
                }
            }
            is PinAttempt.Locked -> {
                pin = ""
                error = lockoutMessage(result.remainingMs)
            }
        }
    }

    BackHandler(enabled = true) {
        (context as? Activity)?.moveTaskToBack(true)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.base),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                color = palette.accentSoft,
                shape = CircleShape,
                modifier = Modifier.size(72.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
            Text(
                text = "App Lock",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary,
            )
            Text(
                text = "Enter your App Lock PIN to continue.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
            PinField(
                value = pin,
                onValueChange = { pin = it },
                label = "App Lock PIN",
                enabled = lockedRemainingMs <= 0L,
                onDone = { submit() },
            )
            if (lockedRemainingMs > 0L) {
                Text(
                    text = lockoutMessage(lockedRemainingMs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.danger,
                    textAlign = TextAlign.Center,
                )
            } else if (error != null) {
                Text(
                    text = error.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.danger,
                    textAlign = TextAlign.Center,
                )
            }
            Button(
                onClick = { submit() },
                enabled = pin.length >= AppLockVerifier.MIN_PIN_LENGTH && lockedRemainingMs <= 0L,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Unlock")
            }
            if (canBiometric && biometricGate != null) {
                OutlinedButton(
                    onClick = {
                        biometricGate.authenticate("Unlock App Lock", "Confirm it's you") { result ->
                            when (result) {
                                BiometricGate.Result.Success -> {
                                    container.settings.setAppLockFailureState(0, 0L)
                                    onUnlocked()
                                }
                                is BiometricGate.Result.Failed ->
                                    error = "Biometric unlock failed. Enter your PIN instead."
                                BiometricGate.Result.Cancelled,
                                BiometricGate.Result.Unavailable -> Unit
                            }
                        }
                    },
                    enabled = lockedRemainingMs <= 0L,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Outlined.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Use biometrics")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Setup / manage wizard
// ---------------------------------------------------------------------------

private enum class SetupStep { Manage, VerifyCurrent, CreatePin, ConfirmPin, Biometrics, Timeout, Done }
private enum class VerifyPurpose { ChangePin, Remove }

private enum class BiometricOffer { Fingerprint, FaceStrong }

private fun supportedBiometrics(context: Context): Set<BiometricOffer> {
    val offers = mutableSetOf<BiometricOffer>()
    // FingerprintManager is deprecated, but it is still the only API that
    // distinguishes a fingerprint sensor from other biometrics —
    // canAuthenticate() deliberately reports every strong biometric the
    // same way. Enrollment is reflected by canAuthenticate at the gate
    // itself; here we only decide which offers the wizard may show.
    val fingerprintHardware = runCatching {
        val manager = context.getSystemService(FingerprintManager::class.java)
        manager?.isHardwareDetected == true
    }.getOrDefault(false)
    if (fingerprintHardware) {
        offers += BiometricOffer.Fingerprint
    } else if (
        BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    ) {
        // A strong biometric is enrolled but there is no fingerprint
        // sensor: on current hardware that is strong face recognition.
        offers += BiometricOffer.FaceStrong
    }
    return offers
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockSetupDialog(
    container: AppContainer,
    mode: AppLockDialogMode,
    onDismiss: () -> Unit,
    onConfigured: () -> Unit,
) {
    val palette = NeumTheme.colors
    val context = LocalContext.current
    val settingsState by container.settings.state.collectAsStateWithLifecycle()
    val activity = context as? FragmentActivity
    val biometricGate = remember(activity) { activity?.let { BiometricGate(it) } }
    val supported = remember(context) { supportedBiometrics(context) }

    var step by remember {
        mutableStateOf(if (mode == AppLockDialogMode.MANAGE) SetupStep.Manage else SetupStep.CreatePin)
    }
    var verifyPurpose by remember { mutableStateOf(VerifyPurpose.ChangePin) }
    var pendingPin by remember { mutableStateOf("") }
    var fingerprintOffer by remember { mutableStateOf(settingsState.appLockBiometricFingerprint) }
    var faceOffer by remember { mutableStateOf(settingsState.appLockBiometricFace) }
    var timeoutChoice by remember { mutableStateOf(settingsState.appLockTimeoutSeconds) }
    var biometricTestMessage by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = palette.surface,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (step) {
                    SetupStep.Manage -> ManageStep(
                        settingsState = settingsState,
                        palette = palette,
                        onChangePin = {
                            verifyPurpose = VerifyPurpose.ChangePin
                            step = SetupStep.VerifyCurrent
                        },
                        onRemove = {
                            verifyPurpose = VerifyPurpose.Remove
                            step = SetupStep.VerifyCurrent
                        },
                        onDismiss = onDismiss,
                    )
                    SetupStep.VerifyCurrent -> VerifyCurrentStep(
                        container = container,
                        purpose = verifyPurpose,
                        palette = palette,
                        onVerified = {
                            if (verifyPurpose == VerifyPurpose.Remove) {
                                container.settings.clearAppLock()
                                onDismiss()
                            } else {
                                step = SetupStep.CreatePin
                            }
                        },
                        onCancel = onDismiss,
                    )
                    SetupStep.CreatePin -> CreatePinStep(
                        palette = palette,
                        onContinue = { pin ->
                            pendingPin = pin
                            step = SetupStep.ConfirmPin
                        },
                        onCancel = onDismiss,
                    )
                    SetupStep.ConfirmPin -> ConfirmPinStep(
                        expectedPin = pendingPin,
                        palette = palette,
                        onContinue = { step = SetupStep.Biometrics },
                        onCancel = onDismiss,
                    )
                    SetupStep.Biometrics -> BiometricsStep(
                        supported = supported,
                        fingerprintOffer = fingerprintOffer,
                        faceOffer = faceOffer,
                        onFingerprintChange = { fingerprintOffer = it },
                        onFaceChange = { faceOffer = it },
                        testMessage = biometricTestMessage,
                        onTest = {
                            val gate = biometricGate
                            if (gate == null) {
                                biometricTestMessage = "Biometric prompt unavailable here."
                            } else {
                                gate.authenticate("Test App Lock biometrics", "Confirm it's you") { result ->
                                    biometricTestMessage = when (result) {
                                        BiometricGate.Result.Success ->
                                            "Biometric unlock works on this device."
                                        is BiometricGate.Result.Failed ->
                                            "Biometric check failed (${result.message}). You can still use your PIN."
                                        BiometricGate.Result.Cancelled -> "Biometric check cancelled."
                                        BiometricGate.Result.Unavailable ->
                                            "Biometrics are not available on this device."
                                    }
                                }
                            }
                        },
                        palette = palette,
                        onContinue = { step = SetupStep.Timeout },
                        onCancel = onDismiss,
                    )
                    SetupStep.Timeout -> TimeoutStep(
                        choice = timeoutChoice,
                        onChoiceChange = { timeoutChoice = it },
                        palette = palette,
                        onCancel = onDismiss,
                        onApply = {
                            container.settings.setAppLockPinRecord(
                                AppLockVerifier.newRecord(pendingPin),
                            )
                            container.settings.setAppLockBiometrics(fingerprintOffer, faceOffer)
                            container.settings.setAppLockTimeoutSeconds(timeoutChoice)
                            container.settings.setAppLockFailureState(0, 0L)
                            pendingPin = ""
                            step = SetupStep.Done
                        },
                    )
                    SetupStep.Done -> DoneStep(
                        fingerprint = fingerprintOffer,
                        face = faceOffer,
                        timeoutSeconds = timeoutChoice,
                        palette = palette,
                        onDone = {
                            onConfigured()
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PinField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    onDone: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { new ->
            onValueChange(new.filter { it.isDigit() }.take(AppLockVerifier.MAX_PIN_LENGTH))
        },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        visualTransformation = PasswordVisualTransformation(mask = '●'),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DialogButtons(
    confirmLabel: String,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmDanger: Boolean = false,
    palette: NeumPalette,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onCancel) { Text("Cancel", color = palette.textSecondary) }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onConfirm,
            enabled = confirmEnabled,
            colors = if (confirmDanger) {
                ButtonDefaults.buttonColors(contentColor = palette.danger)
            } else {
                ButtonDefaults.buttonColors()
            },
        ) {
            Text(confirmLabel)
        }
    }
}


@Composable
private fun ManageStep(
    settingsState: com.aegisvault.app.data.prefs.SecureSettings.State,
    palette: NeumPalette,
    onChangePin: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    Text(
        text = "App Lock",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    val biometricSummary = when {
        settingsState.appLockBiometricFingerprint && settingsState.appLockBiometricFace ->
            "Fingerprint + face"
        settingsState.appLockBiometricFingerprint -> "Fingerprint"
        settingsState.appLockBiometricFace -> "Face (strong)"
        else -> "Biometrics off"
    }
    Text(
        text = "PIN set · $biometricSummary · auto-lock ${appLockTimeoutLabel(settingsState.appLockTimeoutSeconds).lowercase()}",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textSecondary,
    )
    Text(
        text = "App Lock is a separate gate in front of your vault PIN. Changing or " +
            "removing it needs your current App Lock PIN.",
        style = MaterialTheme.typography.bodySmall,
        color = palette.textTertiary,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onChangePin, modifier = Modifier.weight(1f)) {
            Text("Change PIN")
        }
        OutlinedButton(onClick = onRemove, modifier = Modifier.weight(1f)) {
            Text("Remove App Lock", color = palette.danger)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = onDismiss) { Text("Done") }
    }
}

@Composable
private fun VerifyCurrentStep(
    container: AppContainer,
    purpose: VerifyPurpose,
    palette: NeumPalette,
    onVerified: () -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowTick = System.currentTimeMillis()
        }
    }
    val lockedRemainingMs =
        (container.settings.state.value.appLockLockedUntilMs - nowTick).coerceAtLeast(0L)

    fun submit() {
        when (val result = attemptPin(container, pin)) {
            PinAttempt.Success -> onVerified()
            is PinAttempt.Wrong -> {
                pin = ""
                error = if (result.lockedForMs > 0L) {
                    "Incorrect PIN. " + lockoutMessage(result.lockedForMs)
                } else {
                    "Incorrect PIN. Try again."
                }
            }
            is PinAttempt.Locked -> {
                pin = ""
                error = lockoutMessage(result.remainingMs)
            }
        }
    }

    Text(
        text = if (purpose == VerifyPurpose.Remove) "Remove App Lock" else "Confirm it's you",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    Text(
        text = "Enter your current App Lock PIN to continue.",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textSecondary,
    )
    PinField(
        value = pin,
        onValueChange = { pin = it },
        label = "Current App Lock PIN",
        enabled = lockedRemainingMs <= 0L,
        onDone = { submit() },
    )
    if (lockedRemainingMs > 0L) {
        Text(lockoutMessage(lockedRemainingMs), color = palette.danger, style = MaterialTheme.typography.bodyMedium)
    } else if (error != null) {
        Text(error.orEmpty(), color = palette.danger, style = MaterialTheme.typography.bodyMedium)
    }
    DialogButtons(
        confirmLabel = if (purpose == VerifyPurpose.Remove) "Remove App Lock" else "Continue",
        confirmEnabled = pin.length >= AppLockVerifier.MIN_PIN_LENGTH && lockedRemainingMs <= 0L,
        onConfirm = { submit() },
        onCancel = onCancel,
        confirmDanger = purpose == VerifyPurpose.Remove,
        palette = palette,
    )
}

@Composable
private fun CreatePinStep(
    palette: NeumPalette,
    onContinue: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val formatError = pin.isNotEmpty() && !AppLockVerifier.isValidPinFormat(pin)
    Text(
        text = "Create App Lock PIN",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    Text(
        text = "6–12 digits. This is separate from your vault PIN and your account password.",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textSecondary,
    )
    PinField(
        value = pin,
        onValueChange = { pin = it },
        label = "New App Lock PIN",
        isError = formatError,
        supportingText = if (formatError) {
            "Use ${AppLockVerifier.MIN_PIN_LENGTH}–${AppLockVerifier.MAX_PIN_LENGTH} digits."
        } else {
            null
        },
        onDone = { if (AppLockVerifier.isValidPinFormat(pin)) onContinue(pin) },
    )
    DialogButtons(
        confirmLabel = "Continue",
        confirmEnabled = AppLockVerifier.isValidPinFormat(pin),
        onConfirm = { onContinue(pin) },
        onCancel = onCancel,
        palette = palette,
    )
}

@Composable
private fun ConfirmPinStep(
    expectedPin: String,
    palette: NeumPalette,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val mismatch = pin.isNotEmpty() && pin != expectedPin
    Text(
        text = "Confirm PIN",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    Text(
        text = "Enter the same PIN again.",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textSecondary,
    )
    PinField(
        value = pin,
        onValueChange = { pin = it },
        label = "Confirm App Lock PIN",
        isError = mismatch,
        supportingText = if (mismatch) "PINs don't match." else null,
        onDone = { if (pin == expectedPin) onContinue() },
    )
    DialogButtons(
        confirmLabel = "Continue",
        confirmEnabled = pin == expectedPin,
        onConfirm = onContinue,
        onCancel = onCancel,
        palette = palette,
    )
}

@Composable
private fun BiometricsStep(
    supported: Set<BiometricOffer>,
    fingerprintOffer: Boolean,
    faceOffer: Boolean,
    onFingerprintChange: (Boolean) -> Unit,
    onFaceChange: (Boolean) -> Unit,
    testMessage: String?,
    onTest: () -> Unit,
    palette: NeumPalette,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
) {
    Text(
        text = "Biometrics",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    if (supported.isEmpty()) {
        Text(
            text = "No fingerprint or strong face unlock was detected on this device. " +
                "You can enable biometrics later from Profile after enrolling them in system settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
    } else {
        Text(
            text = "Choose which biometrics can open App Lock. Your PIN always works as a backup.",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        if (BiometricOffer.Fingerprint in supported) {
            BiometricToggleRow(
                icon = { tint ->
                    Icon(Icons.Outlined.Fingerprint, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                },
                title = "Fingerprint",
                subtitle = "Unlock with your fingerprint",
                checked = fingerprintOffer,
                onCheckedChange = onFingerprintChange,
                palette = palette,
            )
        }
        if (BiometricOffer.FaceStrong in supported) {
            BiometricToggleRow(
                icon = { tint ->
                    Icon(Icons.Outlined.Face, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                },
                title = "Face (strong)",
                subtitle = "Unlock with strong face recognition",
                checked = faceOffer,
                onCheckedChange = onFaceChange,
                palette = palette,
            )
        }
        if (fingerprintOffer || faceOffer) {
            OutlinedButton(onClick = onTest) {
                Text("Test biometric unlock")
            }
            if (testMessage != null) {
                Text(
                    text = testMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }
        Text(
            text = "Availability reflects this device's enrolled biometrics.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary,
        )
    }
    DialogButtons(
        confirmLabel = "Continue",
        confirmEnabled = true,
        onConfirm = onContinue,
        onCancel = onCancel,
        palette = palette,
    )
}

@Composable
private fun BiometricToggleRow(
    icon: @Composable (Color) -> Unit,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    palette: NeumPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon(palette.textSecondary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TimeoutStep(
    choice: Int,
    onChoiceChange: (Int) -> Unit,
    palette: NeumPalette,
    onCancel: () -> Unit,
    onApply: () -> Unit,
) {
    Text(
        text = "Auto-lock timeout",
        style = MaterialTheme.typography.titleLarge,
        color = palette.textPrimary,
    )
    Text(
        text = "Lock the vault after the app has been in the background for:",
        style = MaterialTheme.typography.bodyMedium,
        color = palette.textSecondary,
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TIMEOUT_OPTIONS.forEach { (seconds, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onChoiceChange(seconds) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = choice == seconds, onClick = { onChoiceChange(seconds) })
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.textPrimary,
                    fontWeight = if (choice == seconds) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
    DialogButtons(
        confirmLabel = "Set App Lock",
        confirmEnabled = true,
        onConfirm = onApply,
        onCancel = onCancel,
        palette = palette,
    )
}

@Composable
private fun DoneStep(
    fingerprint: Boolean,
    face: Boolean,
    timeoutSeconds: Int,
    palette: NeumPalette,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = palette.success,
            modifier = Modifier.size(52.dp),
        )
        Text(
            text = "App Lock is on",
            style = MaterialTheme.typography.titleLarge,
            color = palette.textPrimary,
        )
        val biometricSummary = when {
            fingerprint && face -> "Fingerprint and face unlock enabled"
            fingerprint -> "Fingerprint unlock enabled"
            face -> "Face unlock enabled"
            else -> "PIN only"
        }
        Text(
            text = "$biometricSummary · auto-lock ${appLockTimeoutLabel(timeoutSeconds).lowercase()} in background",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Text("Done")
        }
    }
}
