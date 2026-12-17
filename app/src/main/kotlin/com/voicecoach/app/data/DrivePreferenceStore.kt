package com.voicecoach.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistence contract for adaptive Drive Mode check-in state (`lastVoiceFeel`)
 * prior to Room database integration in Phase 3b.
 */
interface DrivePreferenceStore {
    fun readLastVoiceFeelKey(): String?
    fun writeLastVoiceFeelKey(key: String)
    fun clear() = Unit
}

/**
 * [SharedPreferences]-backed store for `lastVoiceFeel`, failing closed on corruption.
 */
class SharedPreferencesDrivePreferenceStore(
    private val appContext: Context,
    private val prefsName: String = PREFS_NAME,
) : DrivePreferenceStore {
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override fun readLastVoiceFeelKey(): String? {
        return runCatching {
            prefs.getString(KEY_LAST_VOICE_FEEL, null)
        }.getOrNull()
    }

    override fun writeLastVoiceFeelKey(key: String) {
        runCatching {
            prefs.edit().putString(KEY_LAST_VOICE_FEEL, key).apply()
        }
    }

    override fun clear() {
        runCatching {
            prefs.edit().remove(KEY_LAST_VOICE_FEEL).apply()
        }
    }

    companion object {
        const val PREFS_NAME: String = "voicecoach_drive_prefs"
        const val KEY_LAST_VOICE_FEEL: String = "last_voice_feel"
    }
}

class InMemoryDrivePreferenceStore(
    @Volatile private var lastFeelKey: String? = null,
) : DrivePreferenceStore {
    override fun readLastVoiceFeelKey(): String? = lastFeelKey

    override fun writeLastVoiceFeelKey(key: String) {
        lastFeelKey = key
    }

    override fun clear() {
        lastFeelKey = null
    }
}
