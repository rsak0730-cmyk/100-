package com.aegisvault.app.ui.screens.folders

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.ui.components.NeumCircleButton
import com.aegisvault.app.ui.components.NeumInset
import com.aegisvault.app.ui.components.NeumSurface
import com.aegisvault.app.ui.components.ShimmerText
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Folder management.
 *
 * Folders are device-local: they are a personal filing system, not part of the
 * encrypted blob, so they live in Room only. Renaming is inline (tap the pencil)
 * rather than a dialog, because renaming a folder is a two-second task that does
 * not deserve a modal.
 */
@Composable
fun FoldersScreen(
    container: AppContainer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = NeumTheme.colors
    val viewModel: FoldersViewModel = viewModel(
        factory = remember(container) { FoldersViewModel.factory(container) },
    )
    val folders by viewModel.folders.collectAsStateWithLifecycle()

    var newName by remember { mutableStateOf("") }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 8.dp),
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
            ShimmerText(text = "Folders", style = MaterialTheme.typography.headlineLarge)
        }

        // --- create -------------------------------------------------------
        NeumInset(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            elevation = 7.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.text.BasicTextField(
                    value = newName,
                    onValueChange = { newName = it.take(40) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (newName.isEmpty()) {
                                Text(
                                    text = "New folder",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textTertiary,
                                )
                            }
                            inner()
                        }
                    },
                )
                NeumCircleButton(
                    diameter = 34.dp,
                    onClick = {
                        if (newName.isNotBlank()) {
                            viewModel.create(newName)
                            newName = ""
                        }
                    },
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Create",
                            tint = palette.accent,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (folders.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No folders yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textTertiary,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(folders, key = { it.id }) { folder ->
                    FolderCard(
                        folder = folder,
                        renaming = renamingId == folder.id,
                        renameText = renameText,
                        onRenameTextChange = { renameText = it },
                        onStartRename = {
                            renamingId = folder.id
                            renameText = folder.name
                        },
                        onCommitRename = {
                            if (renameText.isNotBlank()) {
                                viewModel.rename(folder.id, renameText)
                            }
                            renamingId = null
                        },
                        onDelete = { viewModel.delete(folder) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderCard(
    folder: VaultFolder,
    renaming: Boolean,
    renameText: String,
    onRenameTextChange: (String) -> Unit,
    onStartRename: () -> Unit,
    onCommitRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = NeumTheme.colors
    NeumSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        elevation = 7.dp,
    ) {
        Column(Modifier.padding(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NeumInset(
                    modifier = Modifier.size(38.dp),
                    shape = RoundedCornerShape(11.dp),
                    elevation = 4.dp,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                if (renaming) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = renameText,
                        onValueChange = onRenameTextChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                        modifier = Modifier.weight(1f),
                    )
                    NeumCircleButton(diameter = 30.dp, onClick = onCommitRename) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.DriveFileRenameOutline,
                                contentDescription = "Save name",
                                tint = palette.success,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                } else {
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    NeumCircleButton(diameter = 30.dp, onClick = onStartRename) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.DriveFileRenameOutline,
                                contentDescription = "Rename",
                                tint = palette.textTertiary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    NeumCircleButton(diameter = 30.dp, onClick = onDelete) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = "Delete",
                                tint = palette.danger,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Folder CRUD scoped to this screen.
 *
 * A ViewModel here (rather than calling the repository from the composable) keeps
 * the coroutine scope tied to the screen, so leaving the screen cancels pending
 * writes instead of leaking them into the Activity scope.
 */
class FoldersViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.repository

    val folders: StateFlow<List<VaultFolder>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun create(name: String) {
        viewModelScope.launch { repository.createFolder(name) }
    }

    fun rename(id: String, name: String) {
        viewModelScope.launch { repository.renameFolder(id, name) }
    }

    fun delete(folder: VaultFolder) {
        viewModelScope.launch { repository.deleteFolder(folder.id) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    FoldersViewModel(container) as T
            }
    }
}
