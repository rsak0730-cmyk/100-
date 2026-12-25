package com.aegisvault.app.core.widget

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.MainActivity
import com.aegisvault.app.R

/**
 * Quick Settings tile: a status glance plus a shortcut into the vault.
 *
 * It deliberately cannot unlock anything. The tile only reports whether the
 * vault session is currently unlocked (active) or locked (inactive), and a
 * tap always routes through MainActivity's normal unlock flow — the tile
 * never touches keys, the session, or any credential. Placing it is opt-in
 * (QS edit), so its presence in the shade is the user's choice.
 */
class VaultTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
        runCatching { refresh() }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val unlocked = isVaultUnlocked()
        tile.state = if (unlocked) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_vault)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (unlocked) "Unlocked" else "Locked"
        }
        if (Build.VERSION.SDK_INT >= 31) {
            tile.contentDescription =
                if (unlocked) "TELEVAULT, unlocked. Tap to open." else "TELEVAULT, locked. Tap to unlock."
        }
        tile.updateTile()
    }

    private fun isVaultUnlocked(): Boolean = runCatching {
        (applicationContext as AegisVaultApplication).container.session.isUnlocked
    }.getOrDefault(false)
}
