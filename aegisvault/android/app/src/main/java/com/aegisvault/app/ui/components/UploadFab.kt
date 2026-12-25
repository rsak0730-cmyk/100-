package com.aegisvault.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The one way to add files, always on screen: a standard Material 3
 * [ExtendedFloatingActionButton].
 *
 * It lives in the same stack as the player and the tab bar so nothing can cover
 * it, and while files are going up it says so.
 */
@Composable
fun UploadFab(
    activeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        icon = {
            Icon(
                imageVector = Icons.Outlined.CloudUpload,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
        },
        text = {
            Row {
                Text(text = if (activeCount > 0) "Uploading $activeCount" else "Upload")
                if (activeCount > 0) {
                    LoadingDots(dotSize = 5.dp)
                }
            }
        },
    )
}
