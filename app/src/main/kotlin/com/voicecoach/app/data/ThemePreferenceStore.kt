package com.voicecoach.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Persistence contract for the shell theme preference key.
 */
interface ThemePreferenceStore {
    fun readThemeKey(): String?
    fun writeThemeKey(key: String)
}

/**
 * [SharedPreferences]-backed theme store. Lazy prefs lookup avoids main-thread disk I/O
 * at object creation time and fails closed if preferences are corrupted or unreadable.
 */
class SharedPreferencesThemePreferenceStore(
    private val appContext: Context,
    private val prefsName: String = PREFS_NAME,
) : ThemePreferenceStore {
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override fun readThemeKey(): String? {
        return runCatching {
            prefs.getString(KEY_THEME_MODE, null)
        }.getOrNull()
    }

    override fun writeThemeKey(key: String) {
        runCatching {
            prefs.edit().putString(KEY_THEME_MODE, key).apply()
        }
    }

    companion object {
        const val PREFS_NAME: String = "voicecoach_shell_prefs"
        const val KEY_THEME_MODE: String = "theme_mode"
    }
}

/**
 * Minimal dependency container for the `:app` shell, allowing deterministic dispatcher/store injection in tests.
 */
class AppContainer(
    val themeStore: ThemePreferenceStore,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
)
