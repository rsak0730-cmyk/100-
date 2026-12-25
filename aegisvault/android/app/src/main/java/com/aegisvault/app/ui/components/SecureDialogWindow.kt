package com.aegisvault.app.ui.components

import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Marks the enclosing dialog window `FLAG_SECURE`.
 *
 * The activity window is secured centrally (`ScreenGuard` in MainActivity),
 * but Compose dialogs live in their own windows, which do NOT inherit the
 * activity's flags. Without this, a screenshot shows the dialog's contents
 * (file names, tags — and on the unlock screen, the recovery key itself)
 * over a black background, even though the screen behind it is protected.
 *
 * Drop `SecureDialogWindow()` as the first line inside a dialog's content.
 * No-op outside a dialog (there is no DialogWindowProvider ancestor).
 */
@Composable
fun SecureDialogWindow() {
    val view = LocalView.current
    var parent = view.parent
    while (parent != null && parent !is DialogWindowProvider) {
        parent = parent.parent
    }
    val window = (parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
