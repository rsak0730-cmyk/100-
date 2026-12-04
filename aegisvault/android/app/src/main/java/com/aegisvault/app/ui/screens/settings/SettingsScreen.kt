package com.aegisvault.app.ui.screens.settings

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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.BuildConfig
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.components.NeonButton
import com.aegisvault.app.ui.components.StatusPill
import com.aegisvault.app.ui.theme.AegisColors
import com.aegisvault.app.ui.theme.MonoStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Connection + security settings.
 *
 * The API secret is never displayed back in clear: the field starts empty and
 * only a masked fingerprint of the stored value is shown.
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    keyFingerprint: String,
    onBack: () -> Unit,
    onLockNow: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    var baseUrl by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    var secret by remember { mutableStateOf("") }
    var secretVisible by remember { mutableStateOf(false) }
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var showPinSection by remember { mutableStateOf(false) }

    LaunchedEffect(state.error) { if (state.error != null) Unit }
    LaunchedEffect(state.message) { if (state.message != null) Unit }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(AegisColors.Abyss, Color(0xFF070E1B))),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassSurface(
                    modifier = Modifier.size(42.dp),
                    shape = RoundedCornerShape(13.dp),
                    onClick = onBack,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = AegisColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineLarge,
                    color = AegisColors.TextPrimary,
                )
            }

            SectionLabel("CONNECTION")

            GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp)) {
                    FieldLabel("Backend base URL")
                    InputField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        placeholder = "https://your-service.onrender.com",
                        keyboardType = KeyboardType.Uri,
                    )
                    Spacer(Modifier.height(10.dp))
                    NeonButton(
                        text = "Save URL",
                        onClick = { viewModel.updateBaseUrl(baseUrl) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = baseUrl != state.baseUrl,
                    )

                    Spacer(Modifier.height(18.dp))
                    FieldLabel("Vault API secret")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            InputField(
                                value = secret,
                                onValueChange = { secret = it },
                                placeholder = if (state.hasSecret) state.apiSecretMasked else "Bearer token",
                                keyboardType = KeyboardType.Password,
                                visualTransformation = if (secretVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GlassSurface(
                            modifier = Modifier.size(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            onClick = { secretVisible = !secretVisible },
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (secretVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = "Toggle visibility",
                                    tint = AegisColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    NeonButton(
                        text = "Save secret",
                        onClick = {
                            viewModel.updateSecret(secret)
                            secret = ""
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = secret.length >= 16,
                    )

                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Server",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        when (state.serverStatus) {
                            SettingsViewModel.ServerStatus.IDLE ->
                                StatusPill("Not checked", AegisColors.TextTertiary)
                            SettingsViewModel.ServerStatus.WAKING ->
                                StatusPill("Waking", AegisColors.Warning)
                            SettingsViewModel.ServerStatus.ONLINE ->
                                StatusPill(
                                    "Online ${state.serverLatencyMs ?: 0} ms",
                                    AegisColors.Success,
                                )
                            SettingsViewModel.ServerStatus.OFFLINE ->
                                StatusPill("Unreachable", AegisColors.Danger)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    NeonButton(
                        text = "Wake server",
                        onClick = viewModel::wakeServer,
                        icon = Icons.Outlined.Bolt,
                        modifier = Modifier.fillMaxWidth(),
                        loading = state.serverStatus == SettingsViewModel.ServerStatus.WAKING,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            SectionLabel("SECURITY")

            GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp)) {
                    ToggleRow(
                        title = "Auto-lock when backgrounded",
                        subtitle = "Locks after 30 s in the background",
                        checked = state.autoLock,
                        onCheckedChange = viewModel::setAutoLock,
                    )
                    Spacer(Modifier.height(12.dp))
                    ToggleRow(
                        title = "Biometric unlock",
                        subtitle = "Requires one PIN unlock per session",
                        checked = state.biometric,
                        onCheckedChange = viewModel::setBiometric,
                    )
                    Spacer(Modifier.height(12.dp))
                    ToggleRow(
                        title = "Delete originals after upload",
                        subtitle = "Asks Android for permission, then removes local copies",
                        checked = state.deleteOriginals,
                        onCheckedChange = viewModel::setDeleteOriginals,
                    )

                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = AegisColors.Violet,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Master key",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = keyFingerprint,
                            style = MonoStyle,
                            color = AegisColors.Cyan,
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        onClick = { showPinSection = !showPinSection },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = AegisColors.Cyan,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Change master PIN",
                                style = MaterialTheme.typography.titleMedium,
                                color = AegisColors.TextPrimary,
                            )
                        }
                    }

                    if (showPinSection) {
                        Spacer(Modifier.height(10.dp))
                        InputField(
                            value = oldPin,
                            onValueChange = { oldPin = it.filter(Char::isDigit).take(12) },
                            placeholder = "Current PIN",
                            keyboardType = KeyboardType.NumberPassword,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        Spacer(Modifier.height(8.dp))
                        InputField(
                            value = newPin,
                            onValueChange = { newPin = it.filter(Char::isDigit).take(12) },
                            placeholder = "New PIN (min. 6 digits)",
                            keyboardType = KeyboardType.NumberPassword,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        Spacer(Modifier.height(10.dp))
                        NeonButton(
                            text = "Update PIN",
                            onClick = {
                                viewModel.changePin(oldPin, newPin)
                                oldPin = ""
                                newPin = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = oldPin.length >= 6 && newPin.length >= 6,
                            loading = state.busy,
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    NeonButton(
                        text = "Lock now",
                        onClick = onLockNow,
                        colors = listOf(AegisColors.Violet, AegisColors.Magenta),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            AnimatedMessage(state.error, isError = true)
            AnimatedMessage(state.message, isError = false)

            Spacer(Modifier.height(18.dp))
            SectionLabel("ABOUT")
            GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp)) {
                    InfoRow("App", "AegisVault")
                    InfoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    InfoRow("Payload cipher", "AES-256-CTR (seekable)")
                    InfoRow("Metadata cipher", "AES-256-GCM")
                    InfoRow("Key derivation", "PBKDF2-HMAC-SHA256 · 210k")
                    InfoRow("Transport", "Bearer over HTTPS")
                }
            }

            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
private fun AnimatedMessage(message: String?, isError: Boolean) {
    if (message == null) return
    Spacer(Modifier.height(10.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) AegisColors.Danger else AegisColors.Success,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = AegisColors.TextTertiary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = AegisColors.TextSecondary,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun InputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        shape = RoundedCornerShape(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AegisColors.TextTertiary,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = visualTransformation,
                textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(AegisColors.Cyan),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AegisColors.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AegisColors.TextTertiary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AegisColors.Abyss,
                checkedTrackColor = AegisColors.Cyan,
                uncheckedThumbColor = AegisColors.TextTertiary,
                uncheckedTrackColor = AegisColors.AbyssCard,
                uncheckedBorderColor = AegisColors.GlassFillStrong,
            ),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = AegisColors.TextSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MonoStyle.copy(fontSize = 11.sp),
            color = AegisColors.TextPrimary,
        )
    }
}
