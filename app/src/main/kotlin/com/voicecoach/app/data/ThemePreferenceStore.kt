package com.voicecoach.app.data

import android.content.Context
import android.content.SharedPreferences
import com.voicecoach.app.audio.AudioTrackPcmPlayer
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveAudioFocusListener
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.PcmAudioPlayer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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

private class NoOpCoachTtsSpeaker : CoachTtsSpeaker {
    override fun setVolume(volume: Float) = Unit
    override suspend fun speak(text: String, fallbackDurationMs: Long) = Unit
    override fun stopImmediately() = Unit
    override fun release() = Unit
}

private class NoOpDriveAudioFocusController : DriveAudioFocusController {
    override fun requestFocus(): Boolean = true
    override fun abandonFocus() = Unit
    override fun onAudioFocusChange(focusChange: Int) = Unit
}

/**
 * Dependency container for the `:app` shell, allowing deterministic dispatcher/store/audio
 * injection in unit and Robolectric tests while preserving concise default construction.
 */
class AppContainer(
    val themeStore: ThemePreferenceStore,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val driveStore: DrivePreferenceStore = InMemoryDrivePreferenceStore(),
    val synthDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val pcmPlayerFactory: () -> PcmAudioPlayer = { AudioTrackPcmPlayer(ioDispatcher = ioDispatcher) },
    val ttsSpeakerFactory: () -> CoachTtsSpeaker = { NoOpCoachTtsSpeaker() },
    val focusControllerFactory: (DriveAudioFocusListener) -> DriveAudioFocusController = {
        NoOpDriveAudioFocusController()
    },
    private val driveCoordinatorOverride: DriveRoutinePlaybackCoordinator? = null,
) {
    val driveCoordinator: DriveRoutinePlaybackCoordinator by lazy {
        driveCoordinatorOverride ?: DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayerFactory(),
            ttsSpeaker = ttsSpeakerFactory(),
            focusControllerFactory = focusControllerFactory,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            synthDispatcher = synthDispatcher,
        )
    }
}
