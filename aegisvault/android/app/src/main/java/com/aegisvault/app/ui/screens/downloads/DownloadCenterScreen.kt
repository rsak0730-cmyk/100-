package com.aegisvault.app.ui.screens.downloads

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.core.download.DownloadEntry
import com.aegisvault.app.core.download.DownloadStage
import com.aegisvault.app.core.upload.formatEta
import com.aegisvault.app.core.upload.formatTransferRate
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The Download tab: destination, overall progress, and every download the
 * engine knows about — active, completed and failed — with the same
 * pause/resume/cancel/retry controls as uploads. History entries restored
 * after a restart land here too, so "where did my file go" always has an
 * answer in one place.
 *
 * Destination: by default files land in `Downloads/AegisVault` (MediaStore,
 * visible `IS_PENDING`-safe). Picking a folder switches writes to that SAF
 * tree (persisted grant); the choice is read per download by the downloader.
 */
@Composable
fun DownloadCenterScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val entries by container.downloadTracker.entries.collectAsStateWithLifecycle()
    val settingsState by container.settings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val active = entries.filter { it.isActive }
    val paused = active.count { it.stage == DownloadStage.PAUSED }
    val completed = entries.filter {
        it.stage == DownloadStage.DONE || it.stage == DownloadStage.DUPLICATE
    }
    val failed = entries.filter {
        it.stage == DownloadStage.FAILED || it.stage == DownloadStage.CANCELLED
    }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            container.settings.setDownloadTreeUri(uri.toString())
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.base)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Downloads",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = when {
                        entries.isEmpty() -> "No downloads yet"
                        paused > 0 && paused == active.size -> "$paused paused"
                        active.isNotEmpty() -> "${active.size} in progress"
                        else -> "All finished"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
            }
            if (entries.any { !it.isActive }) {
                NeumChip(
                    label = "Clear",
                    selected = false,
                    onClick = { container.downloadTracker.clearFinished() },
                )
            }
        }

        // --- destination --------------------------------------------------
        NeumSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            shape = RoundedCornerShape(16.dp),
            elevation = 6.dp,
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Save to",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = destinationLabel(settingsState.downloadTreeUri),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NeumChip(
                        label = "Choose folder",
                        selected = false,
                        onClick = { folderLauncher.launch(null) },
                    )
                    if (settingsState.downloadTreeUri.isNotBlank()) {
                        NeumChip(
                            label = "Use Downloads folder",
                            selected = false,
                            onClick = { container.settings.setDownloadTreeUri("") },
                        )
                    }
                }
            }
        }

        if (active.isNotEmpty()) {
            OverallDownloadProgress(active)
        }

        if (entries.isEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        tint = palette.textTertiary,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "No downloads yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Files you download from Home appear here with progress, speed and history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 210.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (active.isNotEmpty()) {
                    item { SectionHeader("In progress") }
                    items(active, key = { "a-${it.id}" }) { entry ->
                        DownloadEntryRow(
                            entry = entry,
                            onPause = { container.downloadEngine.pause(entry.id) },
                            onResume = { container.downloadEngine.resume(entry.id) },
                            onCancel = { container.downloadEngine.cancel(entry.id) },
                            onRetry = {
                                if (container.downloadEngine.retry(entry.id)) {
                                    container.persistDownloadIntent(entry.itemId, entry.name)
                                }
                            },
                        )
                    }
                }
                if (completed.isNotEmpty()) {
                    item { SectionHeader("Completed") }
                    items(completed, key = { "c-${it.id}" }) { entry ->
                        DownloadEntryRow(entry, {}, {}, {}, {})
                    }
                }
                if (failed.isNotEmpty()) {
                    item { SectionHeader("Failed") }
                    items(failed, key = { "f-${it.id}" }) { entry ->
                        DownloadEntryRow(
                            entry = entry,
                            onPause = {},
                            onResume = {},
                            onCancel = {},
                            onRetry = {
                                if (container.downloadEngine.retry(entry.id)) {
                                    container.persistDownloadIntent(entry.itemId, entry.name)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    val palette = NeumTheme.colors
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = palette.textTertiary,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun OverallDownloadProgress(active: List<DownloadEntry>) {
    val palette = NeumTheme.colors
    val total = active.sumOf { it.totalBytes }
    val written = active.sumOf { it.bytesWritten }
    val speed = active.sumOf { it.bytesPerSecond }
    val fraction = if (total > 0) (written.toFloat() / total).coerceIn(0f, 1f) else 0f
    val eta = if (speed > 0 && total > written) (total - written) / speed else -1L

    NeumSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${(fraction * 100).toInt()}% overall",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                val rate = formatTransferRate(speed)
                val etaText = formatEta(eta)
                if (rate.isNotEmpty()) {
                    Text(
                        text = rate + if (etaText.isNotEmpty()) " · $etaText" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
            if (total > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${formatBytes(written)} of ${formatBytes(total)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = palette.accent,
                trackColor = palette.shadow,
            )
        }
    }
}

@Composable
private fun DownloadEntryRow(
    entry: DownloadEntry,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = NeumTheme.colors
    val rate = formatTransferRate(entry.bytesPerSecond)
    val eta = formatEta(entry.etaSeconds)
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = when (entry.stage) {
                    DownloadStage.DONE -> "Saved to Downloads"
                    DownloadStage.DUPLICATE -> "Already downloading"
                    DownloadStage.FAILED -> entry.error ?: "Failed"
                    DownloadStage.CANCELLED -> "Cancelled"
                    DownloadStage.PAUSED -> "Paused · ${(entry.fraction * 100).toInt()}%"
                    else -> buildString {
                        append(entry.stage.label)
                        append(" · ")
                        append((entry.fraction * 100).toInt())
                        append("%")
                        if (entry.totalBytes > 0) {
                            append(" · ")
                            append(formatBytes(entry.bytesWritten))
                            append(" of ")
                            append(formatBytes(entry.totalBytes))
                        }
                        if (rate.isNotEmpty()) {
                            append(" · ")
                            append(rate)
                        }
                        if (eta.isNotEmpty()) {
                            append(" · ")
                            append(eta)
                        }
                    }
                },
                style = MaterialTheme.typography.labelMedium,
                color = when (entry.stage) {
                    DownloadStage.FAILED -> palette.danger
                    DownloadStage.DONE -> palette.success
                    else -> palette.textSecondary
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.isActive) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { entry.fraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = if (entry.stage == DownloadStage.PAUSED) palette.warning else palette.accent,
                    trackColor = palette.shadow,
                )
            }
            val showActions = entry.isActive ||
                entry.stage == DownloadStage.FAILED ||
                entry.stage == DownloadStage.CANCELLED
            if (showActions) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entry.stage == DownloadStage.PAUSED) {
                        NeumChip(label = "Resume", selected = false, onClick = onResume)
                    } else if (entry.isActive) {
                        NeumChip(label = "Pause", selected = false, onClick = onPause)
                    }
                    if (entry.isActive) {
                        NeumChip(label = "Cancel", selected = false, onClick = onCancel)
                    }
                    if (entry.stage == DownloadStage.FAILED || entry.stage == DownloadStage.CANCELLED) {
                        NeumChip(label = "Retry", selected = false, onClick = onRetry)
                    }
                }
            }
        }
    }
}

private fun destinationLabel(treeUriString: String): String {
    if (treeUriString.isBlank()) return "Downloads/AegisVault (default)"
    return runCatching {
        val treeUri = Uri.parse(treeUriString)
        Uri.decode(DocumentsContract.getTreeDocumentId(treeUri)).substringAfterLast('/')
    }.getOrDefault(treeUriString)
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L ->
        String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
