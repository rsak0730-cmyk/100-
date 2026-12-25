package com.aegisvault.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aegisvault.app.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Persists the selected neomorphic theme.
 *
 * DataStore (not `SharedPreferences`) because the theme is read on every cold
 * start from a coroutine and written rarely; DataStore gives us a `Flow` and
 * transactional writes without a listener dance. The stored value is the
 * [ThemeMode.storageKey] string, so renaming an enum constant cannot corrupt
 * an existing install.
 */
class ThemePreferences(private val context: Context) {

    private val store: DataStore<Preferences> get() = context.appPrefsStore

    /** Emits the persisted theme, defaulting to Neon Sky. */
    val themeMode: Flow<ThemeMode> =
        store.data.map { prefs -> ThemeMode.fromStorage(prefs[KEY_THEME_MODE]) }

    suspend fun setThemeMode(mode: ThemeMode) {
        store.edit { prefs -> prefs[KEY_THEME_MODE] = mode.storageKey }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
    }
}

private const val STORE_NAME = "aegisvault_prefs"

/**
 * One store per process. Creating the delegate at file scope guarantees the
 * single-instance requirement DataStore enforces.
 */
private val Context.appPrefsStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)
