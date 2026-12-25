package com.aegisvault.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * A problem with the connection, said once and with the way out attached.
 *
 * Connection failures used to surface as a one-line red caption or a toast that
 * disappeared before it could be read, with no action. This stays on screen
 * until the problem is gone, names the cause in plain words, and offers the two
 * things a person can actually do: try again, or fix the setting.
 *
 * Both actions are 48 dp tall so they can be hit one-handed, and the container
 * is a polite live region so a screen reader announces the problem when it
 * appears.
 */
@Composable
fun ConnectionBanner(
    title: String,
    detail: String,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    retrying: Boolean = false,
) {
    val palette = NeumTheme.colors
    NeumInset(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = 5.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = palette.danger,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BannerAction(label = "Settings", enabled = true, onClick = onOpenSettings)
                BannerAction(
                    label = if (retrying) "Checking…" else "Retry",
                    enabled = !retrying,
                    onClick = onRetry,
                )
            }
        }
    }
}

@Composable
private fun BannerAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = NeumTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) palette.accent else palette.textTertiary,
        )
    }
}
