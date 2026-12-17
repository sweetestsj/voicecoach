package com.voicecoach.app

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.room.Room
import com.voicecoach.app.audio.AndroidCoachTtsSpeaker
import com.voicecoach.app.audio.AndroidDriveAudioFocusController
import com.voicecoach.app.audio.AudioTrackPcmPlayer
import com.voicecoach.app.audio.MediaPlayerVoiceTimeMachinePlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.SharedPreferencesDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore
import com.voicecoach.app.data.db.RoomVoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachDatabase
import com.voicecoach.app.mic.AudioRecordMicPitchSource
import com.voicecoach.app.mic.MediaRecorderClipRecorder
import kotlinx.coroutines.Dispatchers

class VoiceCoachApplication : Application() {
    @Volatile
    private var overrideContainer: AppContainer? = null

    private val database: VoiceCoachDatabase by lazy {
        Room.databaseBuilder(
            applicationContext,
            VoiceCoachDatabase::class.java,
            VoiceCoachDatabase.DB_NAME,
        ).build()
    }

    private val defaultContainer: AppContainer by lazy {
        val themeStore = SharedPreferencesThemePreferenceStore(applicationContext)
        val driveStore = SharedPreferencesDrivePreferenceStore(applicationContext)
        val vocalProfileStore = SharedPreferencesVocalProfilePreferenceStore(applicationContext)
        AppContainer(
            themeStore = themeStore,
            ioDispatcher = Dispatchers.IO,
            driveStore = driveStore,
            synthDispatcher = Dispatchers.Default,
            pcmPlayerFactory = { AudioTrackPcmPlayer(ioDispatcher = Dispatchers.IO) },
            ttsSpeakerFactory = { AndroidCoachTtsSpeaker(applicationContext) },
            focusControllerFactory = { listener ->
                AndroidDriveAudioFocusController(applicationContext, listener)
            },
            vocalProfileStore = vocalProfileStore,
            micPitchSourceFactory = {
                AudioRecordMicPitchSource(
                    appContext = applicationContext,
                    ioDispatcher = Dispatchers.IO,
                )
            },
            voiceClipRecorderFactory = {
                MediaRecorderClipRecorder(
                    appContext = applicationContext,
                    ioDispatcher = Dispatchers.IO,
                )
            },
            voiceCoachRepositoryOverride = RoomVoiceCoachRepository(
                dao = database.voiceCoachDao(),
                themeStore = themeStore,
                driveStore = driveStore,
                vocalProfileStore = vocalProfileStore,
                filesDir = applicationContext.filesDir,
                ioDispatcher = Dispatchers.IO,
            ),
            voiceTimeMachinePlayerFactory = {
                MediaPlayerVoiceTimeMachinePlayer(
                    appContext = applicationContext,
                    ioDispatcher = Dispatchers.IO,
                )
            },
        )
    }

    val container: AppContainer
        get() = overrideContainer ?: defaultContainer

    @VisibleForTesting
    fun setContainerForTesting(testContainer: AppContainer?) {
        overrideContainer = testContainer
    }
}
