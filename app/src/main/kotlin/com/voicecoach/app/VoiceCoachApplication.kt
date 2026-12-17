package com.voicecoach.app

import android.app.Application
import androidx.annotation.VisibleForTesting
import com.voicecoach.app.audio.AndroidCoachTtsSpeaker
import com.voicecoach.app.audio.AndroidDriveAudioFocusController
import com.voicecoach.app.audio.AudioTrackPcmPlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.SharedPreferencesDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore
import com.voicecoach.app.mic.AudioRecordMicPitchSource
import com.voicecoach.app.mic.MediaRecorderClipRecorder
import kotlinx.coroutines.Dispatchers

class VoiceCoachApplication : Application() {
    @Volatile
    private var overrideContainer: AppContainer? = null

    private val defaultContainer: AppContainer by lazy {
        AppContainer(
            themeStore = SharedPreferencesThemePreferenceStore(applicationContext),
            ioDispatcher = Dispatchers.IO,
            driveStore = SharedPreferencesDrivePreferenceStore(applicationContext),
            synthDispatcher = Dispatchers.Default,
            pcmPlayerFactory = { AudioTrackPcmPlayer(ioDispatcher = Dispatchers.IO) },
            ttsSpeakerFactory = { AndroidCoachTtsSpeaker(applicationContext) },
            focusControllerFactory = { listener ->
                AndroidDriveAudioFocusController(applicationContext, listener)
            },
            vocalProfileStore = SharedPreferencesVocalProfilePreferenceStore(applicationContext),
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
        )
    }

    val container: AppContainer
        get() = overrideContainer ?: defaultContainer

    @VisibleForTesting
    fun setContainerForTesting(testContainer: AppContainer?) {
        overrideContainer = testContainer
    }
}
