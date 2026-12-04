package com.aegisvault.app

import android.app.Application
import com.aegisvault.app.di.AppContainer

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
    }
}
