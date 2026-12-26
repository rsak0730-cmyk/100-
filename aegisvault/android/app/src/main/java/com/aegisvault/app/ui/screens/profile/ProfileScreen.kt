package com.aegisvault.app.ui.screens.profile

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.aegisvault.app.auth.AuthUser
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.screens.auth.PasswordVisibilityState
import com.aegisvault.app.ui.screens.profile.ProfileAnalytics.AnalyticsRange
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.ui.screens.applock.AppLockSetupDialog
import com.aegisvault.app.ui.theme.NeumPalette
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.ThemeMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Profile & Account Analytics dashboard.
 *
 * Identity comes from the shared AuthViewModel state; storage/transfer
 * statistics are the measured local aggregates from [ProfileAnalytics];
 * device sessions and quota come from the bridge account endpoints.
 * Everything here is account-scoped and secret-free: no token, key, or
 * credential is ever rendered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    container: AppContainer,
    viewModel: ProfileViewModel,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    onReplayOnboarding: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = NeumTheme.colors

    var showNameDialog by remember { mutableStateOf(false) }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var showCustomRange by remember { mutableStateOf(false) }
    var showRevokeOthersConfirm by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.base),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = palette.textPrimary,
                )
            }
            Text(
                text = "Profile",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::refresh) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = "Refresh profile and analytics",
                    tint = palette.textPrimary,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { FeedbackBanners(state, palette, viewModel) }
            item {
                AccountHeaderCard(
                    state = state,
                    palette = palette,
                    onEditName = { showNameDialog = true },
                    onChangePassword = { showPasswordDialog = true },
                )
            }
            item {
                StorageCard(state = state, palette = palette)
            }
            item {
                TransfersCard(
                    state = state,
                    palette = palette,
                    onSelectRange = { range ->
                        if (range == AnalyticsRange.CUSTOM) showCustomRange = true
                        else viewModel.setRange(range)
                    },
                    onClearHistory = { showClearHistoryConfirm = true },
                )
            }
            item {
                SecurityCard(
                    state = state,
                    palette = palette,
                    viewModel = viewModel,
                    onChangePassword = { showPasswordDialog = true },
                    onRevokeOthers = { showRevokeOthersConfirm = true },
                )
            }
            item {
                PersonalizationCard(
                    state = state,
                    palette = palette,
                    themeMode = themeMode,
                    onSelectTheme = onSelectTheme,
                    onEditName = { showNameDialog = true },
                    onReplayOnboarding = onReplayOnboarding,
                    onSelectAccent = viewModel::setAccentColor,
                )
            }
            item {
                Text(
                    text = "Your analytics stay on this device and your TELEVAULT " +
                        "account. No trackers, no ads, no third-party sharing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }

    state.appLockDialogMode?.let { mode ->
        AppLockSetupDialog(
            container = container,
            mode = mode,
            onDismiss = viewModel::dismissAppLockDialog,
            onConfigured = viewModel::dismissAppLockDialog,
        )
    }

    if (showNameDialog) {
        EditNameDialog(
            initial = state.user?.displayName.orEmpty(),
            busy = state.nameBusy,
            onDismiss = { showNameDialog = false },
            onConfirm = { name ->
                viewModel.updateDisplayName(name)
                showNameDialog = false
            },
        )
    }
    if (showPasswordDialog) {
        ChangePasswordDialog(
            busy = state.passwordBusy,
            onDismiss = { showPasswordDialog = false },
            onConfirm = { current, new ->
                viewModel.changePassword(current, new)
                showPasswordDialog = false
            },
        )
    }
    if (showCustomRange) {
        CustomRangeDialog(
            onDismiss = { showCustomRange = false },
            onConfirm = { startMs, endMs ->
                viewModel.setRange(AnalyticsRange.CUSTOM, startMs, endMs)
                showCustomRange = false
            },
        )
    }
    if (showRevokeOthersConfirm) {
        ConfirmDialog(
            title = "Sign out other devices?",
            body = "Every other signed-in device will be signed out. This device stays signed in.",
            confirmLabel = "Sign out others",
            danger = true,
            onDismiss = { showRevokeOthersConfirm = false },
            onConfirm = {
                viewModel.revokeOtherDevices()
                showRevokeOthersConfirm = false
            },
        )
    }
    if (showClearHistoryConfirm) {
        ConfirmDialog(
            title = "Clear transfer history?",
            body = "Measured upload/download history on this device will be deleted. Your files are not affected.",
            confirmLabel = "Clear history",
            danger = true,
            onDismiss = { showClearHistoryConfirm = false },
            onConfirm = {
                viewModel.clearTransferHistory()
                showClearHistoryConfirm = false
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------

@Composable
private fun FeedbackBanners(
    state: ProfileViewModel.UiState,
    palette: NeumPalette,
    viewModel: ProfileViewModel,
) {
    state.actionError?.let { message ->
        BannerRow(
            text = message,
            container = palette.danger.copy(alpha = 0.14f),
            content = palette.danger,
            palette = palette,
            onDismiss = viewModel::dismissActionFeedback,
        )
    }
    state.actionMessage?.let { message ->
        BannerRow(
            text = message,
            container = palette.success.copy(alpha = 0.14f),
            content = palette.success,
            palette = palette,
            onDismiss = viewModel::dismissActionFeedback,
        )
    }
    state.analyticsError?.let { message ->
        BannerRow(
            text = message,
            container = palette.warning.copy(alpha = 0.16f),
            content = palette.warning,
            palette = palette,
            onDismiss = null,
        )
    }
}

@Composable
private fun BannerRow(
    text: String,
    container: Color,
    content: Color,
    palette: NeumPalette,
    onDismiss: (() -> Unit)?,
) {
    Surface(
        color = container,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = content,
                modifier = Modifier.weight(1f),
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "Dismiss",
                        tint = content,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    palette: NeumPalette,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, palette: NeumPalette) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun Pill(text: String, container: Color, content: Color) {
    Surface(color = container, shape = RoundedCornerShape(50)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun StatTile(value: String, label: String, palette: NeumPalette, modifier: Modifier = Modifier) {
    Surface(color = palette.base, shape = RoundedCornerShape(14.dp), modifier = modifier) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
                maxLines = 1,
            )
        }
    }
}

/** Circular avatar: provider photo when available, initials otherwise. */
@Composable
private fun ProfileAvatar(user: AuthUser?, palette: NeumPalette, size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.accentSoft)
            .semantics { contentDescription = "Profile picture" },
        contentAlignment = Alignment.Center,
    ) {
        val photo = user?.photoUrl?.takeIf { it.isNotBlank() }
        if (photo != null) {
            AsyncImage(
                model = photo,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                text = profileInitials(user),
                style = MaterialTheme.typography.titleLarge,
                color = palette.accent,
            )
        }
    }
}

/** Two-letter monogram from display name, else email local part, else "T". */
internal fun profileInitials(user: AuthUser?): String {
    val source = user?.displayName?.trim().takeIf { !it.isNullOrEmpty() }
        ?: user?.email?.substringBefore('@')?.trim().takeIf { !it.isNullOrEmpty() }
        ?: return "T"
    val parts = source.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "T"
    val initials = if (parts.size >= 2) {
        "${parts[0].first()}${parts[1].first()}"
    } else {
        parts[0].take(2)
    }
    return initials.uppercase()
}

private fun providerLabel(id: String): String = when (id) {
    "google.com" -> "Google"
    "password" -> "Email"
    else -> id
}

private fun categoryIcon(category: VaultCategory): ImageVector = when (category) {
    VaultCategory.PHOTOS -> Icons.Outlined.Image
    VaultCategory.VIDEOS -> Icons.Outlined.Movie
    VaultCategory.MUSIC -> Icons.Outlined.MusicNote
    VaultCategory.DOCS -> Icons.Outlined.Description
    VaultCategory.APKS -> Icons.Outlined.Android
    VaultCategory.OTHER -> Icons.Outlined.InsertDriveFile
}

private fun categoryColor(index: Int, palette: NeumPalette): Color = listOf(
    palette.accent,
    palette.success,
    palette.warning,
    Color(0xFF8B5CF6),
    Color(0xFF06B6D4),
    palette.danger,
)[index % 6]

private val dateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val dateTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun fmtDate(ms: Long?): String =
    ms?.let { dateFormatter.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
        ?: "Not available"

private fun fmtDateTime(ms: Long?): String =
    ms?.let { dateTimeFormatter.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
        ?: "Not available"

private fun relativeTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val diff = (now - ms).coerceAtLeast(0)
    return when {
        diff < 60_000L -> "just now"
        diff < 3_600_000L -> "${diff / 60_000L} min ago"
        diff < 86_400_000L -> "${diff / 3_600_000L} h ago"
        diff < 7L * 86_400_000L -> "${diff / 86_400_000L} d ago"
        else -> fmtDate(ms)
    }
}

private fun formatSpeed(bps: Long?): String =
    bps?.let { "${formatBytes(it)}/s" } ?: "—"

// ---------------------------------------------------------------------------
// Account header
// ---------------------------------------------------------------------------

@Composable
private fun AccountHeaderCard(
    state: ProfileViewModel.UiState,
    palette: NeumPalette,
    onEditName: () -> Unit,
    onChangePassword: () -> Unit,
) {
    val user = state.user
    val displayName = user?.displayName?.takeIf { it.isNotBlank() }
        ?: user?.email?.substringBefore('@')?.takeIf { it.isNotBlank() }
        ?: "TELEVAULT user"
    val hasPasswordProvider = user?.providers?.contains("password") == true

    SectionCard(title = "Account", palette = palette) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(user = user, palette = palette, size = 72.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = user?.email ?: "Not signed in",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    user?.providers?.forEach { provider ->
                        Pill(providerLabel(provider), palette.accentSoft, palette.accent)
                    }
                    if (user?.emailVerified == true) {
                        Pill("Verified", palette.success.copy(alpha = 0.16f), palette.success)
                    } else if (user != null) {
                        Pill("Unverified", palette.warning.copy(alpha = 0.18f), palette.warning)
                    }
                    if (state.isMock) {
                        Pill("Demo mode", palette.warning.copy(alpha = 0.18f), palette.warning)
                    }
                }
            }
        }
        if (user != null && !user.emailVerified) {
            Text(
                text = "Verify your email from the sign-in flow to protect this account.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.warning,
            )
        }
        InfoRow(
            label = "Account created",
            value = fmtDate(user?.createdAtMs ?: state.backendProfile?.createdAtMs),
            palette = palette,
        )
        InfoRow(
            label = "Last sign-in",
            value = fmtDateTime(user?.lastSignInMs ?: state.backendProfile?.lastLoginAtMs),
            palette = palette,
        )
        InfoRow(
            label = "Account status",
            value = state.backendProfile?.status?.replaceFirstChar { it.uppercase() }
                ?: if (state.isMock) "Demo account" else "Signed in on this device",
            palette = palette,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onEditName, enabled = user != null) {
                Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Edit name")
            }
            if (hasPasswordProvider) {
                OutlinedButton(onClick = onChangePassword) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Change password")
                }
            }
        }
        if (user != null && !hasPasswordProvider && !state.isMock) {
            Text(
                text = "This account signs in with Google — its password is managed by Google.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Storage
// ---------------------------------------------------------------------------

@Composable
private fun StorageCard(state: ProfileViewModel.UiState, palette: NeumPalette) {
    SectionCard(title = "Storage", palette = palette) {
        val storage = state.storage
        if (storage == null) {
            if (state.loadingAnalytics) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Calculating storage…", color = palette.textSecondary)
                }
            }
            return@SectionCard
        }

        if (storage.logicalFileCount == 0 && storage.trashFileCount == 0) {
            Text(
                text = "Your vault is empty. Uploaded files will appear here.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
            return@SectionCard
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("${storage.logicalFileCount}", "Files", palette, Modifier.weight(1f))
            StatTile(formatBytes(storage.originalBytes), "Original size", palette, Modifier.weight(1f))
            StatTile(formatBytes(storage.encryptedBytes), "Encrypted", palette, Modifier.weight(1f))
        }

        // Quota (bridge-configured; absent = no quota set for this account).
        val quota = state.backendProfile?.quotaBytes
        if (quota != null && quota > 0) {
            val fraction = (storage.encryptedBytes.toFloat() / quota.toFloat()).coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = "Encrypted usage",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${formatBytes(storage.encryptedBytes)} of ${formatBytes(quota)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                    )
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (fraction > 0.9f) palette.danger else palette.accent,
                    trackColor = palette.textTertiary.copy(alpha = 0.25f),
                )
            }
        } else if (!state.isMock && state.backendProfile != null) {
            Text(
                text = "No storage quota is set for this account.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }

        if (storage.byCategory.isNotEmpty()) {
            val chartDescription = storage.byCategory.joinToString("; ") { stat ->
                "${stat.category.label}: ${formatBytes(stat.encryptedBytes)} encrypted, " +
                    "${stat.fileCount} files"
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .semantics { contentDescription = "Storage by category. $chartDescription" },
            ) {
                val total = storage.byCategory.sumOf { it.encryptedBytes }.toFloat()
                if (total <= 0f) {
                    drawRect(color = palette.textTertiary.copy(alpha = 0.2f))
                } else {
                    var x = 0f
                    storage.byCategory.forEachIndexed { index, stat ->
                        val w = size.width * (stat.encryptedBytes.toFloat() / total)
                        drawRect(
                            color = categoryColor(index, palette),
                            topLeft = Offset(x, 0f),
                            size = Size(w, size.height),
                        )
                        x += w
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                storage.byCategory.forEachIndexed { index, stat ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(categoryColor(index, palette)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stat.category.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${stat.fileCount} · ${formatBytes(stat.originalBytes)} orig · " +
                                formatBytes(stat.encryptedBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }

        if (storage.byFolder.isNotEmpty()) {
            Text(
                text = "By folder",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            storage.byFolder.take(5).forEach { folder ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = folder.folderName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${folder.fileCount} · ${formatBytes(folder.encryptedBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
            if (storage.byFolder.size > 5) {
                Text(
                    text = "+ ${storage.byFolder.size - 5} more folders",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textTertiary,
                )
            }
        }

        if (storage.trashFileCount > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Trash",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${storage.trashFileCount} · ${formatBytes(storage.trashOriginalBytes)} orig · " +
                        formatBytes(storage.trashEncryptedBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Text(
                text = "Trash auto-purges after 30 days.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }

        FileListBlock(title = "Largest files", files = storage.largest, palette = palette)
        FileListBlock(title = "Recently uploaded", files = storage.recentUploaded, palette = palette)
        FileListBlock(title = "Recently modified", files = storage.recentModified, palette = palette)

        Text(
            text = "Original size is the whole-file plaintext. Encrypted size is the " +
                "stored ciphertext in Telegram (thumbnails excluded).",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary,
        )
    }
}

@Composable
private fun FileListBlock(
    title: String,
    files: List<ProfileAnalytics.FileStat>,
    palette: NeumPalette,
) {
    if (files.isEmpty()) return
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = palette.textPrimary,
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { file ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    categoryIcon(file.category),
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = file.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${file.category.label} · ${fmtDate(file.atMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textTertiary,
                    )
                }
                Text(
                    text = formatBytes(file.originalBytes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Transfers
// ---------------------------------------------------------------------------

private fun rangeLabel(range: AnalyticsRange): String = when (range) {
    AnalyticsRange.DAY -> "Day"
    AnalyticsRange.WEEK -> "Week"
    AnalyticsRange.MONTH -> "Month"
    AnalyticsRange.YEAR -> "Year"
    AnalyticsRange.CUSTOM -> "Custom"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransfersCard(
    state: ProfileViewModel.UiState,
    palette: NeumPalette,
    onSelectRange: (AnalyticsRange) -> Unit,
    onClearHistory: () -> Unit,
) {
    SectionCard(title = "Transfer activity", palette = palette) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnalyticsRange.entries.forEach { range ->
                FilterChip(
                    selected = state.range == range,
                    onClick = { onSelectRange(range) },
                    label = { Text(rangeLabel(range)) },
                )
            }
        }

        val transfers = state.transfers
        if (transfers == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text("Loading transfer history…", color = palette.textSecondary)
            }
            return@SectionCard
        }

        if (!transfers.hasData) {
            Text(
                text = "No data available for this period.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
            Text(
                text = "Speeds and outcomes are recorded on this device as transfers run.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(formatBytes(transfers.uploadedBytes), "Uploaded", palette, Modifier.weight(1f))
                StatTile(formatBytes(transfers.downloadedBytes), "Downloaded", palette, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(
                    transfers.successRate?.let { "${(it * 100).toInt()}%" } ?: "—",
                    "Success rate",
                    palette,
                    Modifier.weight(1f),
                )
                StatTile(
                    "${transfers.succeeded + transfers.failed + transfers.duplicates + transfers.cancelled}",
                    "Finished transfers",
                    palette,
                    Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(formatSpeed(transfers.avgSpeedBps), "Average speed", palette, Modifier.weight(1f))
                StatTile(formatSpeed(transfers.peakSpeedBps), "Peak speed", palette, Modifier.weight(1f))
            }

            val chartDescription = "Uploaded ${formatBytes(transfers.uploadedBytes)}, " +
                "downloaded ${formatBytes(transfers.downloadedBytes)} across " +
                "${transfers.buckets.size} periods."
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
                    .semantics { contentDescription = chartDescription },
            ) {
                val maxBytes = transfers.buckets.maxOfOrNull {
                    maxOf(it.uploadedBytes, it.downloadedBytes)
                } ?: 0L
                drawLine(
                    color = palette.textTertiary.copy(alpha = 0.5f),
                    start = Offset(0f, size.height - 1f),
                    end = Offset(size.width, size.height - 1f),
                    strokeWidth = 1.dp.toPx(),
                )
                if (maxBytes > 0L && transfers.buckets.isNotEmpty()) {
                    val groupW = size.width / transfers.buckets.size
                    val barW = (groupW * 0.3f).coerceAtLeast(2.dp.toPx())
                    val gap = 1.5.dp.toPx()
                    val downloadColor = Color(0xFF06B6D4)
                    transfers.buckets.forEachIndexed { index, bucket ->
                        val centerX = groupW * index + groupW / 2f
                        val upH = size.height * (bucket.uploadedBytes.toFloat() / maxBytes.toFloat())
                        val downH = size.height * (bucket.downloadedBytes.toFloat() / maxBytes.toFloat())
                        if (upH > 0f) {
                            drawRect(
                                color = palette.accent,
                                topLeft = Offset(centerX - barW - gap, size.height - upH),
                                size = Size(barW, upH),
                            )
                        }
                        if (downH > 0f) {
                            drawRect(
                                color = downloadColor,
                                topLeft = Offset(centerX + gap, size.height - downH),
                                size = Size(barW, downH),
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = transfers.buckets.firstOrNull()?.label.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(palette.accent))
                    Spacer(Modifier.width(4.dp))
                    Text("Up", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF06B6D4)))
                    Spacer(Modifier.width(4.dp))
                    Text("Down", style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                }
                Text(
                    text = transfers.buckets.lastOrNull()?.label.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "Succeeded ${transfers.succeeded} · Failed ${transfers.failed} · " +
                    "Duplicates ${transfers.duplicates} · Cancelled ${transfers.cancelled}",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }

        Text(
            text = "Queued now: ${transfers.queuedUploads} upload(s), " +
                "${transfers.queuedDownloads} download(s)" +
                if (transfers.queuedWithResumeData > 0) {
                    " · ${transfers.queuedWithResumeData} resumable"
                } else {
                    ""
                },
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
        )

        if (transfers.hasData && transfers.byCategory.isNotEmpty()) {
            Text(
                text = "By file type (this device)",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                transfers.byCategory.forEach { stat ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stat.category?.label ?: "Unknown",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${stat.uploads} up · ${stat.downloads} down · " +
                                formatBytes(stat.uploadedBytes + stat.downloadedBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }

        TextButton(onClick = onClearHistory) {
            Icon(
                Icons.Outlined.DeleteOutline,
                contentDescription = null,
                tint = palette.danger,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("Clear transfer history on this device", color = palette.danger)
        }
    }
}

// ---------------------------------------------------------------------------
// Security & devices
// ---------------------------------------------------------------------------

@Composable
private fun SecurityCard(
    state: ProfileViewModel.UiState,
    palette: NeumPalette,
    viewModel: ProfileViewModel,
    onChangePassword: () -> Unit,
    onRevokeOthers: () -> Unit,
) {
    val user = state.user
    val hasPasswordProvider = user?.providers?.contains("password") == true

    SectionCard(title = "Security & devices", palette = palette) {
        // --- App Lock ---------------------------------------------------
        Text(
            text = "App Lock",
            style = MaterialTheme.typography.titleSmall,
            color = palette.textPrimary,
        )
        if (state.appLockReminderVisible) {
            Surface(
                color = palette.accentSoft,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Protect your private space.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Set an app password and enable supported biometrics to protect your vault.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::openAppLockSetup) {
                            Text("Set up App Lock")
                        }
                        TextButton(onClick = viewModel::dismissAppLockReminder) {
                            Text("Not now", color = palette.textSecondary)
                        }
                    }
                }
            }
        }
        Surface(
            color = palette.base,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "App Lock",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (state.appLockConfigured) {
                            val bios = buildList {
                                if (state.appLockBiometricFingerprint) add("fingerprint")
                                if (state.appLockBiometricFace) add("face")
                            }
                            if (bios.isEmpty()) {
                                "On · PIN only"
                            } else {
                                "On · PIN + ${bios.joinToString(" + ")}"
                            }
                        } else {
                            "Off · optional extra lock before your vault PIN"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textTertiary,
                    )
                }
                TextButton(
                    onClick = {
                        if (state.appLockConfigured) viewModel.openAppLockManage()
                        else viewModel.openAppLockSetup()
                    },
                ) {
                    Text(if (state.appLockConfigured) "Manage" else "Set up")
                }
            }
        }

        Text(
            text = "Active sessions",
            style = MaterialTheme.typography.titleSmall,
            color = palette.textPrimary,
        )
        when (val sessions = state.sessions) {
            is ProfileViewModel.SessionsUiState.Loading -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Loading sessions…", color = palette.textSecondary)
                }
            }
            is ProfileViewModel.SessionsUiState.Failed -> {
                Text(sessions.message, color = palette.danger, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = viewModel::refreshSessions) {
                    Text("Retry")
                }
            }
            is ProfileViewModel.SessionsUiState.Unavailable -> {
                Text(
                    sessions.message,
                    color = palette.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            is ProfileViewModel.SessionsUiState.Loaded -> {
                if (sessions.devices.isEmpty()) {
                    Text(
                        "No active sessions.",
                        color = palette.textSecondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                sessions.devices.forEach { device ->
                    Surface(
                        color = palette.base,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.Devices,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = device.deviceLabel?.takeIf { it.isNotBlank() }
                                            ?: "Unknown device",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textPrimary,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (device.current) {
                                        Spacer(Modifier.width(8.dp))
                                        Pill("This device", palette.accentSoft, palette.accent)
                                    }
                                }
                                Text(
                                    text = "Last active ${relativeTime(device.lastUsedAtMs)} · " +
                                        "signed in ${fmtDate(device.createdAtMs)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textTertiary,
                                )
                            }
                            if (!device.current) {
                                TextButton(
                                    onClick = { viewModel.revokeDevice(device.id) },
                                    enabled = !state.sessionsBusy,
                                ) {
                                    Text("Revoke", color = palette.danger)
                                }
                            }
                        }
                    }
                }
                if (sessions.devices.size > 1) {
                    OutlinedButton(onClick = onRevokeOthers, enabled = !state.sessionsBusy) {
                        Text("Sign out other devices", color = palette.danger)
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (user?.emailVerified == true) Icons.Outlined.CheckCircle else Icons.Outlined.Warning,
                contentDescription = null,
                tint = if (user?.emailVerified == true) palette.success else palette.warning,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Email verification",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    if (user?.emailVerified == true) {
                        "Your email address is verified."
                    } else {
                        "Not verified yet — verification is required for account access."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Fingerprint,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Biometric unlock",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    "Fingerprint or face at vault unlock, when the device supports it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Switch(
                checked = state.biometricEnabled,
                onCheckedChange = viewModel::setBiometric,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Key,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Master-key recovery",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    state.recoveryStatus ?: "Checking…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Password",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    if (hasPasswordProvider) {
                        "Change the password for this account."
                    } else {
                        "Managed by Google for this account."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            if (hasPasswordProvider) {
                TextButton(onClick = onChangePassword) { Text("Change") }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Personalization
// ---------------------------------------------------------------------------

private val ACCENT_CHOICES: List<Pair<String, Int>> = listOf(
    "Default" to 0,
    "Electric blue" to 0xFF2E7CF6.toInt(),
    "Cyan" to 0xFF06B6D4.toInt(),
    "Violet" to 0xFF8B5CF6.toInt(),
    "Emerald" to 0xFF10B981.toInt(),
    "Amber" to 0xFFF59E0B.toInt(),
    "Rose" to 0xFFF43F5E.toInt(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonalizationCard(
    state: ProfileViewModel.UiState,
    palette: NeumPalette,
    themeMode: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onEditName: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onSelectAccent: (Int) -> Unit,
) {
    val context = LocalContext.current
    val notificationsEnabled = remember {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    SectionCard(title = "Personalization", palette = palette) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onEditName() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Person, contentDescription = null, tint = palette.textSecondary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Display name",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    state.user?.displayName?.takeIf { it.isNotBlank() } ?: "Not set",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Icon(Icons.Outlined.Edit, contentDescription = "Edit display name", tint = palette.textTertiary)
        }

        Text(
            text = "Accent color",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ACCENT_CHOICES.forEach { (name, argb) ->
                val selected = state.accentColorArgb == argb
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (argb == 0) palette.surface else Color(argb))
                        .border(
                            width = if (selected) 2.dp else 0.dp,
                            color = if (selected) palette.textPrimary else Color.Transparent,
                            shape = CircleShape,
                        )
                        .clickable { onSelectAccent(argb) }
                        .semantics { contentDescription = "Accent $name" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (argb == 0) {
                        Text(
                            text = "A",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }

        Text(
            text = "Theme",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.values().forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onSelectTheme(mode) },
                    label = { Text(mode.label) },
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Notifications,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Notifications",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    if (notificationsEnabled) "Enabled for TELEVAULT" else "Off — transfer alerts are silent",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            TextButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    runCatching { context.startActivity(intent) }
                },
            ) {
                Text("Open settings")
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Storage,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Analytics default range",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    "Transfer analytics open on: ${rangeLabel(state.range)}. Picking a range above updates this default.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onReplayOnboarding() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Replay, contentDescription = null, tint = palette.textSecondary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Replay welcome tour",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    "See the introduction again",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Email,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "Account email: ${state.user?.email ?: "—"}",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Dialogs
// ---------------------------------------------------------------------------

@Composable
private fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    danger: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = NeumTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = if (danger) palette.danger else palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EditNameDialog(
    initial: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Display name") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name shown on your profile") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank() && !busy,
            ) {
                Text(if (busy) "Saving…" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
private fun ChangePasswordDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (current: String, new: String) -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val currentVisibility = remember { PasswordVisibilityState() }
    val newVisibility = remember { PasswordVisibilityState() }
    val confirmVisibility = remember { PasswordVisibilityState() }
    val mismatch = confirm.isNotEmpty() && confirm != newPassword
    val valid = current.isNotEmpty() && newPassword.length >= 6 && !mismatch && confirm == newPassword

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PasswordField(
                    value = current,
                    onValueChange = { current = it },
                    label = "Current password",
                    visibility = currentVisibility,
                    enabled = !busy,
                )
                PasswordField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    label = "New password (6+ characters)",
                    visibility = newVisibility,
                    enabled = !busy,
                )
                PasswordField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = "Confirm new password",
                    visibility = confirmVisibility,
                    enabled = !busy,
                    isError = mismatch,
                    supportingText = if (mismatch) "Passwords don't match." else null,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(current, newPassword) },
                enabled = valid && !busy,
            ) {
                Text(if (busy) "Changing…" else "Change password")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visibility: PasswordVisibilityState,
    enabled: Boolean,
    isError: Boolean = false,
    supportingText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        visualTransformation = if (visibility.obscured) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        trailingIcon = {
            IconButton(onClick = visibility::toggle) {
                Icon(
                    if (visibility.visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = visibility.toggleContentDescription(),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomRangeDialog(
    onDismiss: () -> Unit,
    onConfirm: (startMs: Long, endMs: Long) -> Unit,
) {
    val today = remember {
        java.time.LocalDate.now().atStartOfDay(ZoneId.systemDefault())
            .toInstant().toEpochMilli()
    }
    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = today - 6L * 86_400_000L,
        initialSelectedEndDateMillis = today,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom range") },
        text = { DateRangePicker(state = pickerState) },
        confirmButton = {
            TextButton(
                onClick = {
                    val start = pickerState.selectedStartDateMillis
                    val end = pickerState.selectedEndDateMillis ?: start
                    if (start != null && end != null) onConfirm(start, end)
                },
                enabled = pickerState.selectedStartDateMillis != null,
            ) {
                Text("Apply range")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
