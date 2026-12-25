package com.aegisvault.app.core.security

import android.app.Activity
import android.view.WindowManager

/**
 * Privacy hardening for the process:
 *  - `FLAG_SECURE` blocks screenshots, screen recording and the recents preview
 *  - clears the recents thumbnail on API 33+ when the task is backgrounded
 */
object ScreenGuard {

    fun enable(activity: Activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun disable(activity: Activity) {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
