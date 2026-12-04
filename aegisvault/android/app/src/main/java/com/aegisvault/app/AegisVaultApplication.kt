package com.aegisvault.app

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.drive.AegisDocumentsProvider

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
}
