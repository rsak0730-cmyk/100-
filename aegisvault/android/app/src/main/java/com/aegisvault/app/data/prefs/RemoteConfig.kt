package com.aegisvault.app.data.prefs

/**
 * Lightweight holder so ViewModels can build auth headers without depending on
 * the whole settings graph.
 */
class RemoteConfig(private val settings: SecureSettings) {

    fun bearer(): String = "Bearer ${settings.apiSecret}"

    fun isConfigured(): Boolean = settings.state.value.isConfigured

    fun baseUrl(): String = settings.normalizedBaseUrl()
}
