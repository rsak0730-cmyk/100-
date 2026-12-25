package com.aegisvault.app.core.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.MainActivity
import com.aegisvault.app.R

/**
 * Home-screen widget: lock state at a glance, tap to open the vault.
 *
 * Shows no file names, counts, or metadata — only whether the vault is
 * currently unlocked, so the widget page is safe to glance at. A tap opens
 * MainActivity, whose unlock flow is the only way in; the widget itself
 * holds no keys and performs no unlock. The title follows stealth mode
 * ("Calculator" camouflage) like the launcher entries do.
 *
 * Updates are pushed by the app whenever the session lock state changes
 * (see AppContainer's session collector); there is no periodic polling.
 */
class VaultWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val views = buildViews(context)
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    companion object {
        /** Re-renders every placed widget with the current lock state. */
        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(
                ComponentName(context, VaultWidgetProvider::class.java),
            )
            if (ids.isEmpty()) return
            val views = buildViews(context)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_vault)
            val unlocked = runCatching {
                (context.applicationContext as AegisVaultApplication)
                    .container.session.isUnlocked
            }.getOrDefault(false)
            val stealth = runCatching {
                (context.applicationContext as AegisVaultApplication)
                    .container.settings.stealthMode
            }.getOrDefault(false)
            views.setTextViewText(
                R.id.widget_title,
                if (stealth) "Calculator" else context.getString(R.string.app_name),
            )
            views.setTextViewText(
                R.id.widget_status,
                if (unlocked) "Unlocked - tap to open" else "Locked - tap to unlock",
            )
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pending = PendingIntent.getActivity(
                context, 7, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            return views
        }
    }
}
