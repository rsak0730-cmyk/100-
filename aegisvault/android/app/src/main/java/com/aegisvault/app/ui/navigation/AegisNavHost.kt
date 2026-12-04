package com.aegisvault.app.ui.navigation

import androidx.compose.runtime.Composable
import android.util.Log
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import com.aegisvault.app.ui.screens.folders.FoldersScreen
import com.aegisvault.app.ui.screens.settings.SettingsScreen
import com.aegisvault.app.ui.screens.settings.SettingsViewModel
import com.aegisvault.app.ui.screens.unlock.UnlockScreen
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.screens.vault.VaultScreen
import com.aegisvault.app.ui.screens.vault.VaultViewModel
import com.aegisvault.app.ui.screens.viewer.MediaViewerScreen
import com.aegisvault.app.ui.screens.viewer.ViewerViewModel
import androidx.compose.runtime.getValue

/**
 * Single-activity navigation graph.
 *
 * `unlock` is the start destination; going to the vault happens only after the
 * ViewModel has handed the derived keys to [com.aegisvault.app.core.security.VaultSession].
 */
@Composable
fun AegisNavHost(
    container: AppContainer,
    unlockViewModel: UnlockViewModel,
    onBiometricRequest: () -> Unit,
    onRequestPickFiles: () -> Unit,
    sharedUris: List<String>,
    onConsumeSharedUris: () -> Unit,
) {
    val navController = rememberNavController()
    val unlockState by unlockViewModel.state.collectAsStateWithLifecycle()

    NavHost(navController = navController, startDestination = Routes.UNLOCK) {
        composable(Routes.UNLOCK) {
            UnlockScreen(
                viewModel = unlockViewModel,
                onUnlocked = {
                    navController.navigate(Routes.VAULT) {
                        popUpTo(Routes.UNLOCK) { inclusive = true }
                    }
                },
                onBiometricRequested = onBiometricRequest,
            )
        }

        composable(Routes.VAULT) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<VaultViewModel>(
                factory = VaultViewModel.Factory(container),
            )
            LaunchedEffect(sharedUris) {
                if (sharedUris.isEmpty() || !unlockState.unlocked) return@LaunchedEffect
                Log.i("AegisNavHost", "queueing ${sharedUris.size} shared file(s)")
                viewModel.uploadUris(sharedUris.map(android.net.Uri::parse))
                onConsumeSharedUris()
            }
            VaultScreen(
                viewModel = viewModel,
                onOpenItem = { item -> navController.navigate(Routes.viewer(item.id)) },
                onPickFiles = onRequestPickFiles,
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onLock = {
                    unlockViewModel.lock()
                    navController.navigate(Routes.UNLOCK) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onManageFolders = { navController.navigate(Routes.FOLDERS) },
            )
        }

        composable(
            route = Routes.VIEWER,
            arguments = listOf(navArgument("itemId") { type = NavType.StringType }),
        ) { entry ->
            val itemId = entry.arguments?.getString("itemId").orEmpty()
            // The viewer needs the full item; the vault list is the source.
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<ViewerViewModel>(
                factory = viewerFactory(container),
            )
            val item = rememberItem(container, itemId)
            if (item == null) {
                navController.popBackStack()
            } else {
                MediaViewerScreen(
                    item = item,
                    container = container,
                    viewModel = viewModel,
                    onClose = { navController.popBackStack() },
                )
            }
        }

        composable(Routes.SETTINGS) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<SettingsViewModel>(
                factory = settingsFactory(container),
            )
            SettingsScreen(
                viewModel = viewModel,
                keyFingerprint = SettingsViewModel.fingerprint(container.session.keysOrNull()?.vaultKey),
                onBack = { navController.popBackStack() },
                onLockNow = {
                    unlockViewModel.lock()
                    navController.navigate(Routes.UNLOCK) {
                        popUpTo(0) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.FOLDERS) {
            FoldersScreen(
                container = container,
                onBack = { navController.popBackStack() },
            )
        }
    }
}

private fun settingsFactory(container: AppContainer) = object : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        SettingsViewModel(container) as T
}

private fun viewerFactory(container: AppContainer) = object : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        ViewerViewModel(container) as T
}

@Composable
private fun rememberItem(container: AppContainer, itemId: String): VaultItem? {
    val items by container.repository.items.collectAsStateWithLifecycle(initialValue = emptyList())
    return items.firstOrNull { it.id == itemId }
}

object Routes {
    const val UNLOCK = "unlock"
    const val VAULT = "vault"
    const val SETTINGS = "settings"
    const val FOLDERS = "folders"
    const val VIEWER = "viewer/{itemId}"

    fun viewer(itemId: String) = "viewer/$itemId"
}
