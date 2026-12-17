package com.voicecoach.app.data

import android.content.Context
import android.content.SharedPreferences
import com.voicecoach.app.audio.AudioTrackPcmPlayer
import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.audio.ClipPlaybackState
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveAudioFocusListener
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.audio.VoiceTimeMachinePlayer
import com.voicecoach.app.data.db.InMemoryVoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachRepository
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.core.pitch.PitchFrameResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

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

class InMemoryThemePreferenceStore(
    initialKey: String? = null,
) : ThemePreferenceStore {
    @Volatile
    private var storedKey: String? = initialKey

    override fun readThemeKey(): String? = storedKey

    override fun writeThemeKey(key: String) {
        storedKey = key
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

private class NoOpMicPitchSource : MicPitchSource {
    override val sampleRateHz: Int = 44_100
    override fun pitchFrames(): Flow<PitchFrameResult> = emptyFlow()
    override fun stop() = Unit
}

private class NoOpVoiceClipRecorder : VoiceClipRecorder {
    override suspend fun startRecording(clipId: String): Boolean = false
    override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Failed("No recorder")
    override suspend fun cancelAndDelete() = Unit
}

private class NoOpVoiceTimeMachinePlayer : VoiceTimeMachinePlayer {
    override val state: StateFlow<ClipPlaybackState> = MutableStateFlow(ClipPlaybackState())
    override suspend fun playClip(slot: ClipPlaybackSlot, relativePath: String?): Boolean = false
    override suspend fun stop() = Unit
    override fun stopImmediateNonBlocking() = Unit
    override fun release() = Unit
}

/**
 * Dependency container for the `:app` shell, allowing deterministic dispatcher/store/audio/mic/DB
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
    val vocalProfileStore: VocalProfilePreferenceStore = InMemoryVocalProfilePreferenceStore(),
    val micPitchSourceFactory: () -> MicPitchSource = { NoOpMicPitchSource() },
    val voiceClipRecorderFactory: () -> VoiceClipRecorder = { NoOpVoiceClipRecorder() },
    private val voiceCoachRepositoryOverride: VoiceCoachRepository? = null,
    val voiceTimeMachinePlayerFactory: () -> VoiceTimeMachinePlayer = { NoOpVoiceTimeMachinePlayer() },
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

    val voiceCoachRepository: VoiceCoachRepository by lazy {
        voiceCoachRepositoryOverride ?: InMemoryVoiceCoachRepository(
            themeStore = themeStore,
            driveStore = driveStore,
            vocalProfileStore = vocalProfileStore,
            ioDispatcher = ioDispatcher,
        )
    }

    val voiceTimeMachinePlayer: VoiceTimeMachinePlayer by lazy {
        voiceTimeMachinePlayerFactory()
    }
}
