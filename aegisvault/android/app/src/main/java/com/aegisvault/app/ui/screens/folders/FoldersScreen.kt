package com.aegisvault.app.ui.screens.folders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultFolder
import com.aegisvault.app.ui.components.GlassSurface
import com.aegisvault.app.ui.components.NeonButton
import com.aegisvault.app.ui.theme.AegisColors
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Dedicated folder manager: create, rename, delete.
 *
 * Folder names never leave the device: only the opaque `folder_id` is sent to
 * the bridge when an item is moved.
 */
@Composable
fun FoldersScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val viewModel: FoldersViewModel = viewModel(
        factory = remember(container) { FoldersViewModel.factory(container) },
    )
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<VaultFolder?>(null) }
    var renameText by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(AegisColors.Abyss, Color(0xFF070E1B)))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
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
                    text = "Folders",
                    style = MaterialTheme.typography.headlineLarge,
                    color = AegisColors.TextPrimary,
                )
            }

            GlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (newName.isEmpty()) {
                            Text(
                                text = "New folder name",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AegisColors.TextTertiary,
                            )
                        }
                        BasicTextField(
                            value = newName,
                            onValueChange = { newName = it.take(40) },
                            singleLine = true,
                            textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(AegisColors.Cyan),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassSurface(
                        modifier = Modifier.size(34.dp),
                        shape = RoundedCornerShape(10.dp),
                        accent = AegisColors.Cyan,
                        onClick = {
                            if (newName.isNotBlank()) {
                                viewModel.create(newName.trim())
                                newName = ""
                            }
                        },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "Create folder",
                                tint = AegisColors.Cyan,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (folders.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = AegisColors.TextTertiary,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "No folders yet",
                        style = MaterialTheme.typography.titleLarge,
                        color = AegisColors.TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(folders, key = { it.id }) { folder ->
                        FolderManagerRow(
                            folder = folder,
                            renaming = renaming?.id == folder.id,
                            renameText = renameText,
                            onRenameTextChange = { renameText = it },
                            onStartRename = {
                                renaming = folder
                                renameText = folder.name
                            },
                            onCommitRename = {
                                viewModel.rename(folder.id, renameText.trim())
                                renaming = null
                            },
                            onDelete = { viewModel.delete(folder) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderManagerRow(
    folder: VaultFolder,
    renaming: Boolean,
    renameText: String,
    onRenameTextChange: (String) -> Unit,
    onStartRename: () -> Unit,
    onCommitRename: () -> Unit,
    onDelete: () -> Unit,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        accent = AegisColors.Violet,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = AegisColors.Violet,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            if (renaming) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(
                        value = renameText,
                        onValueChange = onRenameTextChange,
                        singleLine = true,
                        textStyle = TextStyle(color = AegisColors.TextPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(AegisColors.Cyan),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                NeonButton(
                    text = "Save",
                    onClick = onCommitRename,
                    modifier = Modifier.width(84.dp),
                )
            } else {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "Rename",
                    tint = AegisColors.TextSecondary,
                    modifier = Modifier
                        .size(30.dp)
                        .clickable(onClick = onStartRename)
                        .padding(6.dp),
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Delete folder",
                    tint = AegisColors.Danger.copy(alpha = 0.85f),
                    modifier = Modifier
                        .size(30.dp)
                        .clickable(onClick = onDelete)
                        .padding(6.dp),
                )
            }
        }
    }
}

class FoldersViewModel(container: AppContainer) : ViewModel() {

    private val repository = container.repository

    val folders: StateFlow<List<VaultFolder>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun create(name: String) {
        viewModelScope.launch { repository.createFolder(name) }
    }

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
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
