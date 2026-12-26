package com.aegisvault.app.ui.screens.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumDivider
import com.aegisvault.app.ui.components.NeumGhostButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumPill
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.theme.MonoStyle
import com.aegisvault.app.di.ConnectionStatus
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.ThemeMode
import com.aegisvault.app.ui.theme.VaultDarkPalette
import com.aegisvault.app.ui.theme.VaultLightPalette
import androidx.compose.material.icons.outlined.AccountCircle

/**
 * Settings: connection, appearance, security and key facts.
 *
 * The theme selector lives here and writes straight through to DataStore, so the
 * toggle is genuinely live — the whole app re-themes without a restart because
 * every colour read goes through `NeumTheme.colors`.
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    keyFingerprint: String,
    onBack: () -> Unit,
    onLockNow: () -> Unit,
    onReplayOnboarding: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    var showDuressSection by remember { mutableStateOf(false) }
    var duressRealPin by remember { mutableStateOf("") }
    var duressNewPin by remember { mutableStateOf("") }
    val state by viewModel.state.collectAsStateWithLifecycle()
    // App-scoped, not screen-scoped: navigating away and back used to reset the
    // pill to "Not checked".
    val connection by viewModel.connectionStatus.collectAsStateWithLifecycle()

    var secret by remember { mutableStateOf("") }
    var revealSecret by remember { mutableStateOf(false) }
    var showPinSection by remember { mutableStateOf(false) }
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .navigationBarsPadding(),
    ) {
        // --- header -------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeumCircleButton(diameter = 40.dp, onClick = onBack) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            ShimmerText(
                text = "Settings",
                style = MaterialTheme.typography.headlineLarge,
            )
        }

        // --- appearance ---------------------------------------------------
        SectionLabel("APPEARANCE")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Palette,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Appearance",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Switches instantly across the whole app",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        ThemeSwatch(
                            mode = mode,
                            selected = mode == themeMode,
                            onClick = { onSelectTheme(mode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = palette.shadow)
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onReplayOnboarding)
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Welcome tour",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Replay the introduction",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- connection ---------------------------------------------------
        SectionLabel("CONNECTION")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                // The server is fixed at build time. The URL used to be a free
                // text field pre-filled with the `your-service.onrender.com`
                // placeholder, which is a *valid-looking* host: typing over it and
                // forgetting to save produced a DNS failure that read exactly like a
                // wrong secret. Now it is a read-only display of the deployed bridge
                // and the bearer token is the only thing to type.
                FieldLabel("Server")
                NeumInset(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 5.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudQueue,
                            contentDescription = null,
                            tint = palette.success,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            text = SettingsViewModel.DEFAULT_SERVER_URL
                                .removePrefix("https://"),
                            style = MaterialTheme.typography.bodyMedium,
                            // textPrimary, not textTertiary: the previous field's
                            // hint grey on a recessed well measured under 4.5:1 and
                            // the host was unreadable against it.
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "fixed",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                FieldLabel("Bearer token")
                NeumInset(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    elevation = 5.dp,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        singleLine = true,
                        visualTransformation = if (revealSecret) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (secret.isEmpty()) {
                                    Text(
                                        text = if (state.hasSecret) state.apiSecretMasked else "Paste the VAULT_API_SECRET",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    // Show what was actually pasted. The field hides everything, so a
                    // paste that arrived short or with stray characters could not be
                    // told apart from a correct one.
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable { revealSecret = !revealSecret },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (revealSecret) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (revealSecret) "Hide secret" else "Show secret",
                            tint = palette.textTertiary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    }
                }
                if (secret.isNotEmpty()) {
                    Text(
                        text = "${secret.trim().length} characters entered",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                }

                Spacer(Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // One button, not two. "Save" and "Test" as separate actions is
                    // what created the original bug: a token typed and not saved was
                    // silently ignored. Test saves first, so there is only ever one
                    // way to be connected and one way to find out.
                    NeumButton(
                        text = "Test connection",
                        icon = Icons.Outlined.Refresh,
                        loading = connection is ConnectionStatus.Checking,
                        onClick = { if (viewModel.testConnection(secret)) secret = "" },
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (label, pillColor) = when (val c = connection) {
                        is ConnectionStatus.Online -> "Online" to palette.success
                        ConnectionStatus.Checking -> "Checking" to palette.textTertiary
                        ConnectionStatus.Unauthorized -> "Secret rejected" to palette.danger
                        is ConnectionStatus.Broken -> "Problem" to palette.danger
                        ConnectionStatus.Unknown -> "Not tested" to palette.textTertiary
                    }
                    NeumPill(text = label, color = pillColor)
                    Spacer(Modifier.width(8.dp))
                    when (val c = connection) {
                        is ConnectionStatus.Online -> Text(
                            text = "${c.latencyMs} ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                        // The failing check name is the whole point of the probe.
                        is ConnectionStatus.Broken -> Text(
                            text = c.reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.danger,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ConnectionStatus.Unauthorized -> Text(
                            text = "Check the API secret",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.danger,
                        )
                        else -> Unit
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- security -----------------------------------------------------
        SectionLabel("SECURITY")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                ToggleRow(
                    icon = Icons.Outlined.Lock,
                    title = "Auto-lock on background",
                    subtitle = "Wipes keys 30 s after leaving the app",
                    checked = state.autoLock,
                    onCheckedChange = viewModel::setAutoLock,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.Shield,
                    title = "Biometric unlock",
                    subtitle = "Wraps the vault key for fingerprint",
                    checked = state.biometric,
                    onCheckedChange = viewModel::setBiometric,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.WaterDrop,
                    title = "Liquid sign-in preview",
                    subtitle = if (state.liquidAuthPreview) {
                        "Sign-in stands in front of vault unlock"
                    } else {
                        "Try the new sign-in flow"
                    },
                    checked = state.liquidAuthPreview,
                    onCheckedChange = viewModel::setLiquidAuthPreview,
                )
                if (state.showAccountSignOut) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenProfile() }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountCircle,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Profile & analytics",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                        )
                    }
                    NeumDivider(Modifier.padding(vertical = 12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.signOutAccount() }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Logout,
                            contentDescription = null,
                            tint = palette.danger,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Sign out of account",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.danger,
                        )
                    }
                }
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.Storage,
                    title = "Delete originals after upload",
                    subtitle = "Asks before removing the local copy",
                    checked = state.deleteOriginals,
                    onCheckedChange = viewModel::setDeleteOriginals,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.HideImage,
                    title = "Strip photo metadata",
                    subtitle = "Removes GPS, camera serials and EXIF before encrypting",
                    checked = state.stripExif,
                    onCheckedChange = viewModel::setStripExif,
                )

                Spacer(Modifier.height(14.dp))
                NeumGhostButton(
                    text = if (showPinSection) "Hide PIN change" else "Change master PIN",
                    icon = if (showPinSection) Icons.Outlined.CloudOff else Icons.Outlined.CloudQueue,
                    onClick = { showPinSection = !showPinSection },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (showPinSection) {
                    Spacer(Modifier.height(10.dp))
                    NeumInset(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        elevation = 5.dp,
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            PinField(
                                value = oldPin,
                                onValueChange = { oldPin = it },
                                placeholder = "Current PIN",
                            )
                            NeumDivider()
                            PinField(
                                value = newPin,
                                onValueChange = { newPin = it },
                                placeholder = "New PIN (6+ digits)",
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    NeumButton(
                        text = "Update PIN",
                        enabled = oldPin.length >= 4 && newPin.length >= 6,
                        loading = state.busy,
                        onClick = {
                            viewModel.changePin(oldPin, newPin)
                            oldPin = ""
                            newPin = ""
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- decoy banner --------------------------------------------------
        if (state.decoyActive) {
            // Without this the user cannot tell which vault they are editing,
            // and would set a real PIN or server URL inside the decoy.
            Text(
                text = "Decoy vault open — settings changed here do not affect your real vault.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.danger,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        // --- messages -----------------------------------------------------
        state.error?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = palette.danger,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .clickable { viewModel.clearMessages() },
            )
        }
        state.message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = palette.success,
                // Either banner is transient: tapping it dismisses both, so a
                // stale success line cannot be mistaken for the result of the
                // action the user just took.
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .clickable { viewModel.clearMessages() },
            )
        }

        // --- storage & diagnostics ---------------------------------------
        SectionLabel("STORAGE & DIAGNOSTICS")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Storage,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Offline music cache",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Encrypted tracks kept on this phone. Oldest are removed first.",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(250 to "250 MB", 500 to "500 MB", 1024 to "1 GB", 2048 to "2 GB").forEach { (mb, label) ->
                        NeumChip(
                            label = label,
                            selected = state.cacheLimitMb == mb,
                            onClick = { viewModel.setCacheLimitMb(mb) },
                        )
                    }
                }
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.BugReport,
                    title = "Connection diagnostics",
                    subtitle = "Logs request lines to help fix connection problems. Never the secret.",
                    checked = state.verboseLogging,
                    onCheckedChange = viewModel::setVerboseLogging,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                Text(
                    text = "Sends a tiny generated file through the real upload path, without the file picker. Use it to tell whether uploading or choosing a file is what fails.",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(10.dp))
                NeumButton(
                    text = "Send a test file",
                    icon = Icons.Outlined.Refresh,
                    loading = state.uploadTestBusy,
                    onClick = { viewModel.sendTestUpload() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- transfers ----------------------------------------------------
        SectionLabel("TRANSFERS")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                ToggleRow(
                    icon = Icons.Outlined.Wifi,
                    title = "Wi-Fi only transfers",
                    subtitle = "Uploads and downloads wait until Wi-Fi is connected",
                    checked = state.wifiOnlyTransfers,
                    onCheckedChange = viewModel::setWifiOnlyTransfers,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.BatteryChargingFull,
                    title = "Only while charging",
                    subtitle = "Transfers hold while the battery is not on power",
                    checked = state.chargingOnlyTransfers,
                    onCheckedChange = viewModel::setChargingOnlyTransfers,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                Text(
                    text = "Per-transfer speed limit",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                Text(
                    text = "Applies to each upload and download separately.",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to "Unlimited", 1 to "1 MB/s", 2 to "2 MB/s", 5 to "5 MB/s", 10 to "10 MB/s").forEach { (mb, label) ->
                        NeumChip(
                            label = label,
                            selected = state.transferLimitMb == mb,
                            onClick = { viewModel.setTransferLimitMb(mb) },
                        )
                    }
                }
                NeumDivider(Modifier.padding(vertical = 12.dp))
                Text(
                    text = "Simultaneous transfers",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                Text(
                    text = "Applies at once, uploads and downloads separately. Large files still go one at a time.",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(1, 2, 3, 5, 10).forEach { count ->
                        NeumChip(
                            label = count.toString(),
                            selected = state.transferConcurrency == count,
                            onClick = { viewModel.setTransferConcurrency(count) },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- stealth & access -------------------------------------------
        SectionLabel("STEALTH & ACCESS")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                ToggleRow(
                    icon = Icons.Outlined.Calculate,
                    title = "Calculator camouflage",
                    subtitle = "Launcher shows a working calculator; type PIN then = = to open",
                    checked = state.stealthMode,
                    onCheckedChange = { viewModel.setStealthMode(it) },
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.VisibilityOff,
                    title = "Intruder selfie log",
                    subtitle = "Silently photographs after 3 wrong PINs",
                    checked = state.intruderAlerts,
                    onCheckedChange = viewModel::setIntruderAlerts,
                )
                NeumDivider(Modifier.padding(vertical = 12.dp))
                ToggleRow(
                    icon = Icons.Outlined.FolderShared,
                    title = "System virtual drive",
                    subtitle = "Expose AegisVault in the Files app and other pickers",
                    checked = state.virtualDrive,
                    onCheckedChange = viewModel::setVirtualDrive,
                )

                Spacer(Modifier.height(14.dp))
                NeumGhostButton(
                    text = if (state.duressConfigured) {
                        "Duress PIN is set — tap to change"
                    } else {
                        "Set decoy duress PIN"
                    },
                    icon = Icons.Outlined.Key,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showDuressSection = !showDuressSection },
                )
                if (showDuressSection) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "A second PIN that opens an empty decoy vault instead of your real " +
                            "one. Enter your real PIN first to prove it is you.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textTertiary,
                    )
                    Spacer(Modifier.height(10.dp))
                    PinField(
                        value = duressRealPin,
                        onValueChange = { duressRealPin = it },
                        placeholder = "Current PIN",
                    )
                    Spacer(Modifier.height(8.dp))
                    PinField(
                        value = duressNewPin,
                        onValueChange = { duressNewPin = it },
                        placeholder = "New duress PIN",
                    )
                    Spacer(Modifier.height(10.dp))
                    NeumButton(
                        text = "Save duress PIN",
                        enabled = duressRealPin.length >= 6 && duressNewPin.length >= 6 &&
                            !state.duressBusy,
                        loading = state.duressBusy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            viewModel.configureDuress(duressRealPin, duressNewPin) {
                                duressRealPin = ""
                                duressNewPin = ""
                                showDuressSection = false
                            }
                        },
                    )
                }
            }
        }

        SectionLabel("BACKUP")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Folders, playlists and item keys live on this device. A backup " +
                        "stores them in Telegram encrypted with your Master PIN, so a " +
                        "lost database no longer means a lost index.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                )

                Spacer(Modifier.height(14.dp))

                NeumButton(
                    text = "Backup encrypted index to Telegram",
                    icon = Icons.Outlined.CloudUpload,
                    onClick = viewModel::backupIndex,
                    enabled = !state.backupInProgress,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(10.dp))

                NeumButton(
                    text = "Restore index from Telegram",
                    icon = Icons.Outlined.CloudDownload,
                    onClick = viewModel::restoreIndex,
                    enabled = !state.backupInProgress,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.backupInProgress) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                state.backupStatus?.let { message ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.backupFailed) palette.danger else palette.textSecondary,
                    )
                }

                state.lastBackupAt?.let { timestamp ->
                    Spacer(Modifier.height(10.dp))
                    FactRow(
                        "Last backup",
                        java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.MEDIUM,
                            java.text.DateFormat.SHORT,
                        ).format(java.util.Date(timestamp)),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionLabel("RECOVERY KEY")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "A recovery key unlocks the master-key backup without your PIN — " +
                        "the way back in after a reinstall on a new phone. It is shown " +
                        "once, never stored on this device, and replaces any previous key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                )

                Spacer(Modifier.height(14.dp))

                NeumButton(
                    text = "Create a new recovery key",
                    icon = Icons.Outlined.Key,
                    onClick = viewModel::createNewRecoveryKey,
                    enabled = !state.recoveryKeyInProgress && !state.backupInProgress,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.recoveryKeyInProgress) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                state.recoveryKeyStatus?.let { message ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.recoveryKeyFailed) palette.danger else palette.textSecondary,
                    )
                }

                state.showRecoveryKeyOnce?.let { keyText ->
                    val clipboard = LocalClipboardManager.current
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = keyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        NeumButton(
                            text = "Copy",
                            onClick = { clipboard.setText(AnnotatedString(keyText)) },
                            modifier = Modifier.weight(1f),
                        )
                        NeumButton(
                            text = "Done",
                            onClick = viewModel::dismissRecoveryKeyOnce,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // --- key facts ----------------------------------------------------
        SectionLabel("VAULT")
        NeumSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                FactRow("Master key", keyFingerprint, monospace = true)
                NeumDivider(Modifier.padding(vertical = 10.dp))
                FactRow("Payload cipher", "AES-256-CTR")
                NeumDivider(Modifier.padding(vertical = 10.dp))
                FactRow("Key derivation", "PBKDF2-HMAC-SHA256 · 210k")
                NeumDivider(Modifier.padding(vertical = 10.dp))
                FactRow("Metadata", "AES-256-GCM")
                NeumDivider(Modifier.padding(vertical = 10.dp))
                FactRow("Version", "${com.aegisvault.app.BuildConfig.VERSION_NAME} (${com.aegisvault.app.BuildConfig.VERSION_CODE})")
            }
        }

        Spacer(Modifier.height(16.dp))

        NeumButton(
            text = "Lock vault now",
            icon = Icons.Outlined.Lock,
            accent = palette.danger,
            onClick = onLockNow,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(40.dp))
    }
}

// ---------------------------------------------------------------------
// Pieces
// ---------------------------------------------------------------------

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = NeumTheme.colors.textTertiary,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 8.dp),
    )
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = NeumTheme.colors.textTertiary,
        modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
    )
}

/**
 * A miniature of each theme rendered in that theme's own colours, so the choice
 * is visible before it is applied.
 */
@Composable
private fun ThemeSwatch(
    mode: ThemeMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    // System has no single palette: its card previews with the currently
    // resolved scheme and a split light/dark dot.
    val preview = when (mode) {
        ThemeMode.LIGHT -> VaultLightPalette
        ThemeMode.DARK -> VaultDarkPalette
        ThemeMode.SYSTEM -> null
    }
    val ink = preview?.textPrimary ?: scheme.onBackground
    val muted = preview?.textTertiary ?: scheme.onSurfaceVariant
    val checkTint = preview?.accent ?: scheme.primary
    // `defaultMinSize`, not a fixed height: this card stacks two text lines, and
    // at a 200% font scale 84.dp cut the swatch label off mid-glyph. A minimum
    // keeps the cards visually equal in the common case while letting them grow.
    NeumSurface(
        modifier = modifier
            .heightIn(min = 84.dp)
            .semantics { contentDescription = "${mode.label} theme" },
        shape = RoundedCornerShape(14.dp),
        elevation = if (selected) 3.dp else 7.dp,
        backgroundColor = preview?.base ?: scheme.background,
        state = if (selected) com.aegisvault.app.ui.theme.NeumState.Inset else null,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(14.dp)) {
                    if (preview == null) {
                        // Split preview dot: light accent on the left, dark on the right.
                        drawArc(
                            color = VaultLightPalette.accent,
                            startAngle = 90f,
                            sweepAngle = 180f,
                            useCenter = true,
                        )
                        drawArc(
                            color = VaultDarkPalette.accent,
                            startAngle = 270f,
                            sweepAngle = 180f,
                            useCenter = true,
                        )
                    } else {
                        drawCircle(color = preview.accent)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        tint = checkTint,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Column {
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when (mode) {
                        ThemeMode.SYSTEM -> "Follow system"
                        ThemeMode.LIGHT -> "Light"
                        ThemeMode.DARK -> "Dark"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = NeumTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) palette.accent else palette.textTertiary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
        NeumSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * A standard Material 3 [Switch]. Kept under its historical name so the
 * settings rows that call it did not need to change.
 */
@Composable
private fun NeumSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(checked = checked, onCheckedChange = onCheckedChange)
}

@Composable
private fun PinField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    val palette = NeumTheme.colors
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = { input ->
            if (input.length <= 12 && input.all(Char::isDigit)) onValueChange(input)
        },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textTertiary,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun FactRow(
    label: String,
    value: String,
    /** Monospace is right for hex (fingerprints, IDs) and wrong for prose. */
    monospace: Boolean = false,
) {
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
            style = if (monospace) MonoStyle else MaterialTheme.typography.labelSmall,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}
