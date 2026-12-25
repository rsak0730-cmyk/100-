package com.aegisvault.app.data.remote.dto

/**
 * Result of POST /items/reconcile: how many items were checked against Telegram and
 * which rows the bridge deleted because their message no longer exists in the channel.
 */
data class ReconcileResponse(
    val checked: Int = 0,
    val removed: Int = 0,
    val ids: List<String> = emptyList(),
)
