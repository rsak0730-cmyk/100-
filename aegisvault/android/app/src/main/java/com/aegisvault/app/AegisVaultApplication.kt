package com.aegisvault.app

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import com.aegisvault.app.di.AppContainer
import android.util.Log
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import com.aegisvault.app.core.storage.CacheBudgets
import com.aegisvault.app.drive.AegisDocumentsProvider
import kotlinx.coroutines.launch
import java.io.File

/**
 * Process-wide container holder. Using `Application` instead of a singleton
 * object keeps the graph testable and avoids static leaks of Context.
 */
class AegisVaultApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        applyDriveVisibility()
        configureImageCache()
        sweepCaches()
    }

    /**
     * Reconciles the provider's component state with the user's preference.
     *
     * The toggle in Settings flips the component directly, but that state is lost
     * when the APK is reinstalled or updated (the system resets component states
     * that were not part of the install). Re-applying on every launch means the
     * preference — not a stale package-manager flag — decides whether the drive is
     * visible to other apps.
     *
     * Cheap: one package-manager call, and it is a no-op when the state already
     * matches.
     */
    private fun applyDriveVisibility() {
        val wantVisible = container.settings.virtualDrive
        val component = ComponentName(this, AegisDocumentsProvider::class.java)
        val current = packageManager.getComponentEnabledSetting(component)
        val isVisible = current != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (wantVisible == isVisible) return
        runCatching {
            packageManager.setComponentEnabledSetting(
                component,
                if (wantVisible) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                },
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    /**
     * Pins Coil's disk cache to the cloud-first budget. The framework default
     * is 2% of device storage (potentially gigabytes) and every AsyncImage
     * reads through Coil's singleton; setting it here, in onCreate, guarantees
     * the bounded loader exists before any composition can run.
     */
    private fun configureImageCache() {
        runCatching {
            Coil.setImageLoader(
                ImageLoader.Builder(this)
                    .diskCache(
                        DiskCache.Builder()
                            .directory(File(cacheDir, "image_cache"))
                            .maxSizeBytes(CacheBudgets.COIL_DISK_MAX_BYTES)
                            .build(),
                    )
                    .build(),
            )
        }.onFailure { Log.w(TAG, "could not configure Coil disk cache", it) }
    }

    /**
     * One background pass removing what process death stranded in cacheDir
     * (upload plaintext spools, PDF/share scratch, cache leftovers). Runs on
     * the app scope so a slow sweep never blocks the first frame.
     */
    private fun sweepCaches() {
        container.appScope.launch {
            runCatching { container.cacheSweeper.sweepStartup() }
                .onSuccess { report ->
                    if (report.filesDeleted > 0) Log.i(TAG, report.toString())
                }
                .onFailure { Log.w(TAG, "cache sweep failed", it) }
        }
    }

    private companion object {
        const val TAG = "AegisVaultApplication"
    }
}
