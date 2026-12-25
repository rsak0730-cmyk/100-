package com.aegisvault.app.ui.screens.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.core.upload.UploadEntry
import com.aegisvault.app.core.upload.UploadStage
import com.aegisvault.app.core.upload.formatEta
import com.aegisvault.app.core.upload.formatTransferRate
import com.aegisvault.app.core.upload.UploadStep
import com.aegisvault.app.core.upload.UploadTracker
import com.aegisvault.app.ui.navigation.PickKind
import com.aegisvault.app.ui.components.LoadingDots
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumChip
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Every file the app has been asked to upload, newest first, as a live timeline.
 *
 * Each row has a node on a rail and a card. The node reflects the stage (a pulsing
 * ring while sending, a pop-in check when stored, a shake when it failed); the card
 * shows the progress and, for the file in motion or a failed one, the step-by-step
 * history with timestamps, so "what happened to my file" always has an answer.
 */
@Composable
fun UploadTimelineScreen(
    tracker: UploadTracker,
    onPickFiles: () -> Unit,
    onPickKind: (PickKind) -> Unit = {},
    onPause: (Long) -> Unit = {},
    onResume: (Long) -> Unit = {},
    onCancel: (Long) -> Unit = {},
    onRetry: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val entries by tracker.entries.collectAsStateWithLifecycle()
    val active = entries.count { it.isActive }
    val paused = entries.count { it.stage == UploadStage.PAUSED }
    val stored = entries.count { it.stage == UploadStage.DONE }
    val failed = entries.count { it.stage == UploadStage.FAILED }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.base)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Uploads",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = when {
                        entries.isEmpty() -> "Nothing sent yet"
                        paused > 0 && paused == active -> "$paused paused"
                        active > 0 -> "$active in progress"
                        else -> "All finished"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
            }
            if (entries.any { !it.isActive }) {
                NeumChip(label = "Clear", selected = false, onClick = { tracker.clearFinished() })
            }
        }

        if (entries.isNotEmpty()) {
            SummaryRow(active = active, stored = stored, failed = failed)
        }

        val activeEntries = entries.filter { it.isActive }
        if (activeEntries.isNotEmpty()) {
            OverallUploadProgress(activeEntries)
        }

        PickerKindRow(onPickKind = onPickKind)

        if (entries.isEmpty()) {
            EmptyTimeline(onPickFiles = onPickFiles)
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 210.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    val isFirst = entry.id == entries.first().id
                    val isLast = entry.id == entries.last().id
                    TimelineRow(
                        entry = entry,
                        isFirst = isFirst,
                        isLast = isLast,
                        onPause = onPause,
                        onResume = onResume,
                        onCancel = onCancel,
                        onRetry = onRetry,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(active: Int, stored: Int, failed: Int) {
    val palette = NeumTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SummaryTile("Sending", active, palette.accent, Modifier.weight(1f))
        SummaryTile("Stored", stored, palette.success, Modifier.weight(1f))
        SummaryTile("Failed", failed, if (failed > 0) palette.danger else palette.textTertiary, Modifier.weight(1f))
    }
}

/** Typed picker entry points. The system pickers are the only file-source
 *  UI the app owns: no in-app browser, originals never touched. */
@Composable
private fun PickerKindRow(onPickKind: (PickKind) -> Unit) {
    val kinds = listOf(
        PickKind.PHOTOS to "Photos",
        PickKind.VIDEOS to "Videos",
        PickKind.AUDIO to "Audio",
        PickKind.DOCUMENTS to "Documents",
        PickKind.FOLDER to "Folder",
        PickKind.ANY to "All files",
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(kinds, key = { it.first.name }) { (kind, label) ->
            NeumChip(label = "Add $label", selected = false, onClick = { onPickKind(kind) })
        }
    }
}

@Composable
private fun OverallUploadProgress(active: List<UploadEntry>) {
    val palette = NeumTheme.colors
    val total = active.sumOf { it.totalBytes }
    val written = active.sumOf { it.bytesWritten }
    val speed = active.sumOf { it.bytesPerSecond }
    val fraction = if (total > 0) {
        (written.toFloat() / total).coerceIn(0f, 1f)
    } else {
        (active.sumOf { it.fraction.toDouble() } / active.size).toFloat()
    }
    val eta = formatEta(
        if (speed > 0 && total > written) (total - written) / speed else 0L,
    )
    val rate = formatTransferRate(speed)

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
                if (rate.isNotEmpty()) {
                    Text(
                        text = rate + if (eta.isNotEmpty()) " \u00b7 $eta" else "",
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
            ProgressBar(fraction = fraction)
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L ->
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
private fun SummaryTile(label: String, count: Int, tint: Color, modifier: Modifier) {
    val palette = NeumTheme.colors
    // The number eases to its new value instead of snapping, so a finished upload
    // is something the eye catches.
    val shown by animateFloatAsState(
        targetValue = count.toFloat(),
        animationSpec = tween(durationMillis = 450),
        label = "count-$label",
    )
    NeumSurface(modifier = modifier, shape = RoundedCornerShape(16.dp), elevation = 6.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = shown.roundToInt().toString(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = tint,
            )
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
    }
}

@Composable
private fun TimelineRow(
    entry: UploadEntry,
    isFirst: Boolean,
    isLast: Boolean,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
) {
    val palette = NeumTheme.colors

    // Each row slides up and fades in the first time it appears.
    val appear = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = appear,
        enter = fadeIn(tween(350)) + slideInVertically(
            animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
            initialOffsetY = { it / 3 },
        ),
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Rail(entry = entry, isFirst = isFirst, isLast = isLast)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f).padding(bottom = 14.dp)) {
                EntryCard(entry, onPause, onResume, onCancel, onRetry)
            }
        }
    }
}

/** The vertical line with a node on it. */
@Composable
private fun Rail(entry: UploadEntry, isFirst: Boolean, isLast: Boolean) {
    val palette = NeumTheme.colors
    val tint = when (entry.stage) {
        UploadStage.DONE -> palette.success
        UploadStage.FAILED -> palette.danger
        UploadStage.DUPLICATE -> palette.warning
        UploadStage.PAUSED -> palette.warning
        UploadStage.CANCELLED -> palette.textTertiary
        else -> palette.accent
    }
    val lineColor = palette.accentSoft

    Box(
        modifier = Modifier
            .width(34.dp)
            .fillMaxHeight(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val x = size.width / 2f
            val nodeY = 22.dp.toPx()
            if (!isFirst) {
                drawLine(lineColor, Offset(x, 0f), Offset(x, nodeY - 14.dp.toPx()), strokeWidth = 2.dp.toPx())
            }
            if (!isLast) {
                drawLine(lineColor, Offset(x, nodeY + 14.dp.toPx()), Offset(x, size.height), strokeWidth = 2.dp.toPx())
            }
        }
        Node(entry = entry, tint = tint, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Node(entry: UploadEntry, tint: Color, modifier: Modifier = Modifier) {
    val palette = NeumTheme.colors
    val transition = rememberInfiniteTransition(label = "node")
    val pulse by transition.animateFloat(
        initialValue = 0.8f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )

    // A check pops in with a spring the moment the file is stored.
    val popped = entry.stage == UploadStage.DONE || entry.stage == UploadStage.DUPLICATE
    val pop by animateFloatAsState(
        targetValue = if (popped) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "pop",
    )

    // A failed node shakes once so the eye is drawn to it.
    val shake = remember { Animatable(0f) }
    LaunchedEffect(entry.stage) {
        if (entry.stage == UploadStage.FAILED) {
            repeat(3) {
                shake.animateTo(7f, tween(45))
                shake.animateTo(-7f, tween(45))
            }
            shake.animateTo(0f, tween(45))
        }
    }

    Box(
        modifier = modifier
            .size(28.dp)
            .offset { IntOffset(shake.value.roundToInt(), 0) },
        contentAlignment = Alignment.Center,
    ) {
        // A paused transfer is alive but still: no pulse.
        if (entry.isActive && entry.stage != UploadStage.PAUSED) {
            Box(
                Modifier
                    .size(28.dp)
                    .scale(pulse)
                    .alpha((1.5f - pulse).coerceIn(0f, 0.6f))
                    .clip(CircleShape)
                    .background(tint),
            )
        }
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(palette.surface),
            contentAlignment = Alignment.Center,
        ) {
            val icon: ImageVector = when (entry.stage) {
                UploadStage.DONE -> Icons.Outlined.CheckCircle
                UploadStage.DUPLICATE -> Icons.Outlined.ContentCopy
                UploadStage.FAILED -> Icons.Outlined.ErrorOutline
                UploadStage.QUEUED -> Icons.Outlined.Schedule
                UploadStage.PAUSED -> Icons.Outlined.Schedule
                UploadStage.CANCELLED -> Icons.Outlined.Cancel
                else -> Icons.Outlined.CloudUpload
            }
            Icon(
                imageVector = icon,
                contentDescription = entry.stage.label,
                tint = tint,
                modifier = Modifier
                    .size(16.dp)
                    .scale(if (popped) 0.6f + 0.4f * pop else 1f),
            )
        }
    }
}

@Composable
private fun EntryCard(
    entry: UploadEntry,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
) {
    val palette = NeumTheme.colors
    val expanded = entry.isActive || entry.stage == UploadStage.FAILED

    // Ticks once a second while the file is in motion, so the elapsed time counts up
    // on screen instead of freezing at the moment of the last progress event.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(entry.isActive) {
        while (entry.isActive) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    NeumSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), elevation = 8.dp) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = elapsed(entry, now),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.detail?.let { "${entry.stage.label} · $it" } ?: entry.stage.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = when (entry.stage) {
                        UploadStage.FAILED -> palette.danger
                        UploadStage.DONE -> palette.success
                        else -> palette.textSecondary
                    },
                )
                if (entry.stage == UploadStage.UPLOADING || entry.stage == UploadStage.PREPARING ||
                    entry.stage == UploadStage.FINALISING
                ) {
                    Spacer(Modifier.width(8.dp))
                    LoadingDots()
                }
            }

            // Bar shows while sending and while paused (fraction is held).
            if (entry.stage == UploadStage.UPLOADING || entry.stage == UploadStage.PAUSED) {
                Spacer(Modifier.height(10.dp))
                ProgressBar(fraction = entry.fraction)
            }

            // Live speed/ETA readout (tracker-smoothed; hidden until the
            // first sample lands and while paused, when both are zeroed).
            if (entry.stage == UploadStage.UPLOADING && entry.bytesPerSecond > 0) {
                val rate = formatTransferRate(entry.bytesPerSecond)
                val eta = formatEta(entry.etaSeconds)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${(entry.fraction * 100).toInt()}% · $rate" +
                        if (eta.isNotEmpty()) " · $eta" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }

            // Engine-backed controls: pause/resume holds the transfer in
            // place, cancel ends it as CANCELLED, retry re-runs the file.
            val showActions = entry.isActive ||
                entry.stage == UploadStage.FAILED || entry.stage == UploadStage.CANCELLED
            if (showActions) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entry.stage == UploadStage.PAUSED) {
                        NeumChip(label = "Resume", selected = false, onClick = { onResume(entry.id) })
                    } else if (entry.isActive) {
                        NeumChip(label = "Pause", selected = false, onClick = { onPause(entry.id) })
                    }
                    if (entry.isActive) {
                        NeumChip(label = "Cancel", selected = false, onClick = { onCancel(entry.id) })
                    }
                    if (entry.stage == UploadStage.FAILED || entry.stage == UploadStage.CANCELLED) {
                        NeumChip(label = "Retry", selected = false, onClick = { onRetry(entry.id) })
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(300)) + fadeIn(tween(300)),
                exit = shrinkVertically(tween(250)) + fadeOut(tween(200)),
            ) {
                Column(Modifier.padding(top = 10.dp)) {
                    entry.steps.forEach { step -> StepLine(step) }
                }
            }
        }
    }
}

@Composable
private fun StepLine(step: UploadStep) {
    val palette = NeumTheme.colors
    Row(
        modifier = Modifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = clock(step.atMillis),
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
            modifier = Modifier.width(58.dp),
        )
        Text(
            text = step.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (step.isError) palette.danger else palette.textSecondary,
        )
    }
}

/** A progress bar whose fill eases to the new value. Flat solid accent fill. */
@Composable
private fun ProgressBar(fraction: Float) {
    val palette = NeumTheme.colors
    val eased by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 350),
        label = "progress",
    )
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(8.dp),
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        // Visible track on the page (the old track colour was the page colour
        // itself, so an incomplete upload read as a plain accent dash).
        drawRoundRect(palette.highlight, size = size, cornerRadius = radius)
        val width = (size.width * eased).coerceAtLeast(size.height)
        drawRoundRect(
            color = palette.accentFill,
            size = Size(width, size.height),
            cornerRadius = radius,
        )
    }
}

@Composable
private fun EmptyTimeline(onPickFiles: () -> Unit) {
    val palette = NeumTheme.colors
    val transition = rememberInfiniteTransition(label = "float")
    val bob by transition.animateFloat(
        initialValue = -8f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Reverse),
        label = "bob",
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 40.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudUpload,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier
                    .size(56.dp)
                    .offset { IntOffset(0, bob.roundToInt()) },
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "No uploads yet",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Add files and watch each one travel here, step by step.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(20.dp))
            NeumButton(text = "Add files", icon = Icons.Outlined.CloudUpload, onClick = onPickFiles)
        }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

private fun clock(millis: Long): String = timeFormat.format(Date(millis))

private fun elapsed(entry: UploadEntry, now: Long): String {
    val end = entry.finishedAtMillis ?: now
    val seconds = ((end - entry.startedAtMillis) / 1000).coerceAtLeast(0)
    return when {
        seconds < 1 -> "just now"
        seconds < 60 -> "${seconds}s"
        else -> "${seconds / 60}m ${seconds % 60}s"
    }
}
