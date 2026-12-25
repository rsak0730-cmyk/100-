package com.aegisvault.app.ui.picker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aegisvault.app.core.media.FileSignatureAnalyzer.SmartFolder
import com.aegisvault.app.data.local.VaultItemEntity
import com.aegisvault.app.ui.components.NeumButton
import com.aegisvault.app.ui.components.NeumDivider
import com.aegisvault.app.ui.components.NeumGhostButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.formatBytes
import com.aegisvault.app.ui.theme.NeumTheme

/** What the picker is doing right now. */
sealed interface PickerState {
    data object Loading : PickerState

    /** The vault is still locked; the Activity handles unlocking. */
    data object Locked : PickerState

    data class Ready(val items: List<VaultItemEntity>) : PickerState

    /** Decrypting the chosen items for the caller. */
    data object Decrypting : PickerState

    data class Error(val message: String) : PickerState
}

/**
 * Gallery-style chooser over the vault.
 *
 * Deliberately *not* the full vault screen: a picker is a modal interruption in
 * another app's flow, so it offers one thing — a grid of what matches the caller's
 * MIME type, filtered by smart folder — and a confirm button. Tags, folders,
 * playback and settings would all be noise here.
 */
@Composable
fun VaultPickerScreen(
    state: PickerState,
    folder: SmartFolder,
    allowMultiple: Boolean,
    selected: Set<String>,
    onFolderChange: (SmartFolder) -> Unit,
    onToggle: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    /** Called with the PIN when the vault is locked. */
    onUnlock: (String) -> Unit = {},
    /** True while the PIN is being derived. */
    unlocking: Boolean = false,
) {
    val palette = NeumTheme.colors

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.base)
            .statusBarsPadding(),
    ) {
        // --- header -------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Choose from AegisVault",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                Text(
                    text = if (allowMultiple) "Select one or more files" else "Select a file",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            NeumGhostButton(text = "Cancel", onClick = onCancel)
        }

        // --- folder filter ------------------------------------------------
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(SmartFolder.entries) { entry ->
                FolderChip(
                    label = entry.displayName,
                    selected = entry == folder,
                    onClick = { onFolderChange(entry) },
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // --- body ---------------------------------------------------------
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when (state) {
                PickerState.Loading -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
                }

                // `Locked` used to share the spinner, which meant a picker opened
                // before the vault was unlocked appeared to hang. It needs an
                // input, so it gets one.
                PickerState.Locked -> UnlockPrompt(
                    onSubmit = onUnlock,
                    isBusy = unlocking,
                )

                is PickerState.Decrypting -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "Decrypting securely for share…",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }

                is PickerState.Error -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger,
                    )
                }

                is PickerState.Ready -> {
                    if (state.items.isEmpty()) {
                        EmptyFolder(folder)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(state.items, key = { it.id }) { entity ->
                                PickerTile(
                                    entity = entity,
                                    selected = entity.id in selected,
                                    onClick = { onToggle(entity.id) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // --- confirm ------------------------------------------------------
        if (state is PickerState.Ready && state.items.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                NeumButton(
                    text = when (selected.size) {
                        0 -> "Select a file"
                        1 -> "Share 1 file"
                        else -> "Share ${selected.size} files"
                    },
                    enabled = selected.isNotEmpty(),
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun FolderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier,
        shape = RoundedCornerShape(18.dp),
        elevation = if (selected) 3.dp else 6.dp,
        backgroundColor = if (selected) palette.accentSoft else palette.surface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = if (selected) palette.accent else palette.textTertiary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) palette.accent else palette.textSecondary,
            )
        }
    }
}

@Composable
private fun PickerTile(
    entity: VaultItemEntity,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = if (selected) 3.dp else 7.dp,
        backgroundColor = if (selected) palette.accentSoft else palette.surface,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Thumbnails are deliberately not decoded here: this screen is a
                // modal in another app's flow and every decrypt is a download.
                // The type label plus name is enough to choose correctly.
                NeumInset(
                    modifier = Modifier.size(46.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = entity.category.take(2),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textTertiary,
                        )
                    }
                }

                if (selected) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = "Selected",
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = entity.displayName,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formatBytes(entity.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
    }
}

@Composable
private fun EmptyFolder(folder: SmartFolder) {
    val palette = NeumTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Nothing in ${folder.displayName}",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Upload files to this folder in AegisVault and they will appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textTertiary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}


/**
 * The PIN prompt the picker shows instead of the gallery.
 *
 * Deliberately minimal: the picker is a transient surface launched by another app,
 * so it does not need the full unlock screen's setup flow, biometric path or
 * "forgot PIN" affordances. It needs a PIN, and it must not show a single filename
 * until it has one.
 */
@Composable
private fun UnlockPrompt(
    onSubmit: (String) -> Unit,
    isBusy: Boolean,
) {
    val palette = NeumTheme.colors
    var pin by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Vault locked",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Enter your PIN to choose a file",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))

        androidx.compose.foundation.text.BasicTextField(
            value = pin,
            onValueChange = { input ->
                if (input.length <= 12 && input.all(Char::isDigit)) pin = input
            },
            singleLine = true,
            // Masked: this can be opened from another app's UI and the screen may
            // be visible to whoever is holding the phone.
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            textStyle = MaterialTheme.typography.titleLarge.copy(
                color = palette.textPrimary,
                textAlign = TextAlign.Center,
            ),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = { if (pin.length >= 6) onSubmit(pin) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        NeumDivider(Modifier.padding(vertical = 14.dp))

        NeumButton(
            text = if (isBusy) "Unlocking…" else "Unlock",
            enabled = pin.length >= 6 && !isBusy,
            loading = isBusy,
            modifier = Modifier.fillMaxWidth(),
            onClick = { onSubmit(pin) },
        )
    }
}
