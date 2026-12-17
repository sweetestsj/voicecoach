package com.voicecoach.app.audio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.state.DriveSessionStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DriveAudioFocusAndMedia3RobolectricTest {

    private lateinit var app: VoiceCoachApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        app.setContainerForTesting(null)
    }

    @Test
    fun manifestNeverDeclaresRecordAudioInDriveModePhase() {
        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val permissions = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "Drive Mode phase must not request RECORD_AUDIO",
            permissions.contains(Manifest.permission.RECORD_AUDIO),
        )
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK))
    }

    @Test
    fun androidDriveAudioFocusControllerHandlesDuckTransientAndPermanentFocus() {
        val duckVolumes = mutableListOf<Float>()
        var transientPauses = 0
        var transientResumes = 0
        var permanentPauses = 0

        val controller = AndroidDriveAudioFocusController(
            appContext = app,
            listener = object : DriveAudioFocusListener {
                override fun onDuckVolumeChanged(volume: Float) {
                    duckVolumes += volume
                }

                override fun onTransientFocusLossPause() {
                    transientPauses += 1
                }

                override fun onTransientFocusRegainedResume() {
                    transientResumes += 1
                }

                override fun onPermanentFocusLossPause() {
                    permanentPauses += 1
                }
            },
        )

        assertTrue(controller.requestFocus())
        controller.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(AndroidDriveAudioFocusController.DUCKED_VOLUME, duckVolumes.last(), 1e-4f)

        controller.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AndroidDriveAudioFocusController.FULL_VOLUME, duckVolumes.last(), 1e-4f)
        assertEquals(1, transientResumes)

        controller.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, transientPauses)

        controller.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, permanentPauses)

        controller.abandonFocus()
    }

    @Test
    fun media3SessionServiceRoutesSteeringWheelCommandsAndForegroundLifecycle() {
        val testDispatcher = StandardTestDispatcher()
        val testScope = TestScope(testDispatcher)
        val coordinator = buildBlockingCoordinator(testScope, testDispatcher)
        val driveStore = InMemoryDrivePreferenceStore(lastFeelKey = VoiceFeel.TIRED.storageKey)

        val container = AppContainer(
            themeStore = SharedPreferencesThemePreferenceStore(app),
            ioDispatcher = UnconfinedTestDispatcher(),
            driveStore = driveStore,
            driveCoordinatorOverride = coordinator,
        )
        app.setContainerForTesting(container)

        val serviceController = Robolectric.buildService(DriveMediaSessionService::class.java).create()
        val service = serviceController.get()
        lateinit var sessionPlayer: DriveMediaSessionPlayer
        try {
            val controllerInfo = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                app.packageName,
                Process.myPid(),
                Process.myUid(),
                1,
                1,
                true,
                Bundle.EMPTY,
            )
            val session = service.onGetSession(controllerInfo)
            assertNotNull(session)
            assertTrue(service.isSessionAdded(session!!))
            sessionPlayer = session.player as DriveMediaSessionPlayer

            // Steering-wheel Play from IDLE starts default routine honoring persisted VoiceFeel ("tired").
            sessionPlayer.prepare()
            sessionPlayer.play()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)
            assertTrue(coordinator.state.value.routine?.isSovtRecoveryMode == true)
            assertEquals(62, coordinator.state.value.routine?.effectiveRange?.highMidi) // D4
            assertEquals(Player.STATE_READY, sessionPlayer.playbackState)
            assertTrue(sessionPlayer.playWhenReady)
            assertEquals(0, coordinator.state.value.currentStepIndex)
            assertEquals(
                coordinator.state.value.currentStep?.title,
                sessionPlayer.mediaMetadata.title?.toString(),
            )

            // Foreground service start command posts notification without throwing.
            service.onStartCommand(
                Intent(app, DriveMediaSessionService::class.java).apply {
                    action = DriveMediaSessionService.ACTION_START_DRIVE_FOREGROUND
                },
                0,
                1,
            )
            assertNotNull(shadowOf(service).lastForegroundNotification)

            // Steering-wheel Next -> skips drill forward.
            sessionPlayer.seekToNext()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, coordinator.state.value.currentStepIndex)
            assertEquals(
                coordinator.state.value.currentStep?.title,
                sessionPlayer.mediaMetadata.title?.toString(),
            )

            // Steering-wheel Previous -> skips drill back.
            sessionPlayer.seekToPrevious()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, coordinator.state.value.currentStepIndex)

            // Steering-wheel Pause / Play -> pauses and resumes coordinator.
            sessionPlayer.pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
            assertFalse(sessionPlayer.playWhenReady)

            sessionPlayer.play()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)
            assertTrue(sessionPlayer.playWhenReady)
        } finally {
            serviceController.destroy()
            coordinator.release()
        }
        assertTrue(sessionPlayer.isPlayerReleased)
    }

    @Test
    fun audioTrackPlayerAndAndroidTtsSpeakerFailClosedAndWakeCleanlyOnStop() = runTest {
        val player = AudioTrackPcmPlayer(ioDispatcher = StandardTestDispatcher(testScheduler))
        player.setVolume(Float.NaN)
        player.setVolume(0.5f)
        // Empty / invalid inputs fail closed immediately without throwing.
        player.playPcm(ShortArray(0), 8_000)
        player.playPcm(ShortArray(100), 0)

        // When audio hardware is unavailable in Robolectric or headless environments, stopImmediately
        // wakes any fallback delay promptly without throwing CancellationException.
        val playJob = launch {
            player.playPcm(ShortArray(8_000), 8_000)
        }
        runCurrent()
        player.stopImmediately()
        runCurrent()
        assertTrue(playJob.isCompleted)
        player.release()
        player.playPcm(ShortArray(100), 8_000)

        val tts = AndroidCoachTtsSpeaker(app)
        tts.setVolume(Float.NaN)
        tts.setVolume(0.25f)
        tts.speak("   ", 500L)

        val speakJob = launch {
            tts.speak("Round 1 warmup", fallbackDurationMs = 5_000L)
        }
        advanceTimeBy(100L)
        tts.stopImmediately()
        runCurrent()
        assertTrue(speakJob.isCompleted)
        tts.release()
        tts.speak("After release", fallbackDurationMs = 5_000L)
    }

    private fun buildBlockingCoordinator(
        scope: TestScope,
        dispatcher: CoroutineDispatcher,
    ): DriveRoutinePlaybackCoordinator {
        val blockingPcm = object : PcmAudioPlayer {
            override val sampleRateHz: Int = 8_000
            override fun setVolume(volume: Float) = Unit
            override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
                CompletableDeferred<Unit>().await()
            }

            override fun stopImmediately() = Unit
            override fun release() = Unit
        }
        val blockingTts = object : CoachTtsSpeaker {
            override fun setVolume(volume: Float) = Unit
            override suspend fun speak(text: String, fallbackDurationMs: Long) {
                CompletableDeferred<Unit>().await()
            }

            override fun stopImmediately() = Unit
            override fun release() = Unit
        }
        return DriveRoutinePlaybackCoordinator(
            pcmPlayer = blockingPcm,
            ttsSpeaker = blockingTts,
            focusControllerFactory = {
                object : DriveAudioFocusController {
                    override fun requestFocus(): Boolean = true
                    override fun abandonFocus() = Unit
                    override fun onAudioFocusChange(focusChange: Int) = Unit
                }
            },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )
    }
}
