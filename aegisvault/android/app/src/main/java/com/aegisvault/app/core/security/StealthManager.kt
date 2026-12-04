package com.aegisvault.app.core.security

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Turns the calculator disguise on and off.
 *
 * ## What "on" means
 *
 * Three components change state together, and they have to:
 *
 *  1. the **normal launcher alias** is disabled, so the phone's app drawer shows
 *     a Calculator icon with no trace of AegisVault
 *  2. the **calculator alias** (same activity, different label) is enabled
 *  3. the **DocumentsProvider and picker activity** are disabled
 *
 * Step 3 is the part that is easy to miss. A `DocumentsProvider` is visible to
 * every app on the device through the system picker. If it stays enabled while
 * the disguise is on, "AegisVault Virtual Drive" sits in Files by Google next to
 * a Calculator icon, and the cover is gone. The same is true of the picker
 * activity, which responds to `ACTION_GET_CONTENT` and would appear in other
 * apps' file dialogs under its own name.
 *
 * ## Why component enable/disable rather than separate APKs
 *
 * `setComponentEnabledSetting` is the supported mechanism, needs no second
 * install, and takes effect immediately for launchers and the system picker.
 * The APK still contains the AegisVault label in its resources, so someone
 * determined enough to inspect the installed package list can find it — this
 * conceals the app from *casual* observation, which is what an "is this phone
 * boring?" glance is.
 */
class StealthManager(private val context: Context) {

    /**
     * Applies the requested mode.
     *
     * @param enabled true = show the Calculator launcher and hide everything else
     */
    fun setStealth(enabled: Boolean) {
        val pm = context.packageManager

        setComponent(
            pm,
            // The launcher is an activity-alias, not MainActivity itself;
            // disabling MainActivity would also disable the share and VIEW
            // filters that let a locked app receive a file.
            ComponentName(context, "$PACKAGE.VaultLauncher"),
            enabled = !enabled,
        )
        setComponent(
            pm,
            ComponentName(context, "$PACKAGE.CalculatorAlias"),
            enabled = enabled,
        )

        // The drive and the picker must disappear with the vault.
        setComponent(
            pm,
            ComponentName(context, "$PACKAGE.drive.AegisDocumentsProvider"),
            enabled = !enabled,
        )
        setComponent(
            pm,
            ComponentName(context, "$PACKAGE.drive.VaultPickerActivity"),
            enabled = !enabled,
        )

        Log.i(TAG, "stealth mode ${if (enabled) "ON" else "OFF"}")
    }

    /**
     * True when the calculator alias is currently the live entry point.
     *
     * Read from the component state rather than a preference, because the state
     * is what actually decides which icon exists; a preference can drift if the
     * app was killed mid-transition.
     */
    fun isStealthActive(): Boolean = runCatching {
        val component = ComponentName(context, "$PACKAGE.CalculatorAlias")
        context.packageManager.getComponentEnabledSetting(component) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    /** True when the virtual drive is exposed to other apps. */
    fun isDriveExposed(): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(
            ComponentName(context, "$PACKAGE.drive.AegisDocumentsProvider"),
        ) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }.getOrDefault(true)

    private fun setComponent(pm: PackageManager, component: ComponentName, enabled: Boolean) {
        runCatching {
            pm.setComponentEnabledSetting(
                component,
                if (enabled) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                },
                // DONT_KILL_APP: the activity being toggled is the one calling
                // this. Killing would drop the user out mid-transition.
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure { Log.w(TAG, "could not toggle $component", it) }
    }

    private companion object {
        const val TAG = "StealthManager"

        /**
         * Must match `applicationId`. Hard-coded rather than read from
         * `BuildConfig` because the component names above are string-built and
         * a mismatch fails silently at runtime.
         */
        const val PACKAGE = "com.aegisvault.app"
    }
}
