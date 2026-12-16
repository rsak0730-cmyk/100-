package com.aegisvault.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aegisvault.app.ui.theme.NeumTheme

/**
 * The one way to add files, always on screen.
 *
 * It used to be a bare "+" that the Vault screen drew for itself, 104 dp up from the
 * bottom. With the mini player showing it sat behind the player, the other tabs had
 * none at all, and a plus sign does not say what it does. This is a labelled pill, it
 * lives in the same stack as the player and the tab bar so nothing can cover it, and
 * while files are going up it says so.
 */
@Composable
fun UploadFab(
    activeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = modifier.heightIn(min = 52.dp),
        shape = RoundedCornerShape(26.dp),
        elevation = 12.dp,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 52.dp)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudUpload,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = if (activeCount > 0) "Uploading $activeCount" else "Upload",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
            )
            if (activeCount > 0) {
                LoadingDots(dotSize = 5.dp)
            }
        }
    }
}
