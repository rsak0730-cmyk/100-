package com.aegisvault.app.core.network

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager

/**
 * The Settings transfer constraints — Wi-Fi only / charging only — evaluated
 * for [TransferGate]'s `allowed` callback.
 *
 * A transfer whose constraints stop being met *holds* (like a pause, with
 * the connection open) rather than failing: roaming off Wi-Fi at 80% should
 * wait in place, not throw the file away. The honest limit is the same one
 * pause already carries — intermediaries may drop a long-idle connection,
 * in which case the transfer fails visibly and Retry restarts it.
 */
object TransferConstraints {

    /** Pure policy: every enabled preference must be satisfied. JVM-testable. */
    fun isAllowed(
        wifiOnly: Boolean,
        chargingOnly: Boolean,
        onWifi: Boolean,
        charging: Boolean,
    ): Boolean = (!wifiOnly || onWifi) && (!chargingOnly || charging)

    /** Live check against the device right now. Short-circuits when nothing is required. */
    fun constraintsMet(context: Context, wifiOnly: Boolean, chargingOnly: Boolean): Boolean {
        if (!wifiOnly && !chargingOnly) return true
        return isAllowed(
            wifiOnly = wifiOnly,
            chargingOnly = chargingOnly,
            onWifi = !wifiOnly || isOnWifi(context),
            charging = !chargingOnly || isCharging(context),
        )
    }

    fun isOnWifi(context: Context): Boolean = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = connectivity.activeNetwork ?: return false
        connectivity.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(false)

    fun isCharging(context: Context): Boolean = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return false
        intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }.getOrDefault(false)
}
