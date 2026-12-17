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
    fun manifestDeclaresRecordAudioForParkedBenchmarkWhileDriveModeNeverOpensMic() {
        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val permissions = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(permissions.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE))
        assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK))

        var micOpened = false
        var clipOpened = false
        val coordinator = buildBlockingCoordinator(
            TestScope(StandardTestDispatcher()),
            StandardTestDispatcher(),
        )
        val container = AppContainer(
            themeStore = SharedPreferencesThemePreferenceStore(app),
            ioDispatcher = UnconfinedTestDispatcher(),
            driveStore = InMemoryDrivePreferenceStore(),
            driveCoordinatorOverride = coordinator,
            micPitchSourceFactory = {
                object : com.voicecoach.app.mic.MicPitchSource {
                    override val sampleRateHz: Int = 44_100
                    override fun pitchFrames(): kotlinx.coroutines.flow.Flow<com.voicecoach.core.pitch.PitchFrameResult> {
                        micOpened = true
                        return kotlinx.coroutines.flow.emptyFlow()
                    }

                    override fun stop() = Unit
                }
            },
            voiceClipRecorderFactory = {
                object : com.voicecoach.app.mic.VoiceClipRecorder {
                    override suspend fun startRecording(clipId: String): Boolean {
                        clipOpened = true
                        return false
                    }

                    override suspend fun stopAndSave(): com.voicecoach.app.mic.ClipRecordingResult =
                        com.voicecoach.app.mic.ClipRecordingResult.Cancelled

                    override suspend fun cancelAndDelete() = Unit
                }
            },
        )
        app.setContainerForTesting(container)

        assertTrue(coordinator.startRoutine(DailyRoutineSequencer.buildRoutine(level = 2)))
        assertTrue(coordinator.skipNext())
        assertTrue(coordinator.pause())
        assertTrue(coordinator.resume())
        assertTrue(coordinator.completeSession())
        assertTrue(coordinator.submitVoiceFeel(VoiceFeel.FELT_FREE))
        assertFalse("Drive Mode must never open MicPitchSource", micOpened)
        assertFalse("Drive Mode must never open VoiceClipRecorder", clipOpened)
        coordinator.release()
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

    @Test
    fun concurrentSpeakAndPlayPcmWakeSupersededCallsAndInvalidSampleRateFailsClosed() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val player = AudioTrackPcmPlayer(
            ioDispatcher = schedulerDispatcher,
            trackFactory = { null },
        )

        // Invalid low/high sample rates fail closed in 0ms without entering fallback delay.
        val beforeInvalidMs = testScheduler.currentTime
        player.playPcm(ShortArray(1_000), sampleRateHz = 1)
        player.playPcm(ShortArray(1_000), sampleRateHz = 7_999)
        player.playPcm(ShortArray(1_000), sampleRateHz = 200_000)
        assertEquals(beforeInvalidMs, testScheduler.currentTime)

        // Concurrent playPcm supersedes the prior call immediately without waiting for 1s fallback.
        val pcmJob1 = launch { player.playPcm(ShortArray(8_000), sampleRateHz = 8_000) }
        runCurrent()
        assertFalse(pcmJob1.isCompleted)

        val pcmJob2 = launch { player.playPcm(ShortArray(8_000), sampleRateHz = 8_000) }
        runCurrent()
        assertTrue("Superseded playPcm call must complete immediately", pcmJob1.isCompleted)
        assertFalse(pcmJob2.isCompleted)

        player.stopImmediately()
        runCurrent()
        assertTrue(pcmJob2.isCompleted)
        player.release()

        // Concurrent speak() supersedes prior call both during init wait and during fallback wait.
        val tts = AndroidCoachTtsSpeaker(app)
        val speakJob1 = launch { tts.speak("First cue", fallbackDurationMs = 10_000L) }
        advanceTimeBy(50L)
        assertFalse(speakJob1.isCompleted)

        val speakJob2 = launch { tts.speak("Second cue", fallbackDurationMs = 10_000L) }
        runCurrent()
        assertTrue("Superseded speak() during init wait must complete immediately", speakJob1.isCompleted)
        assertFalse(speakJob2.isCompleted)

        // Advance past init timeout into delayFallback, then supersede with a third call.
        advanceTimeBy(2_000L)
        assertFalse(speakJob2.isCompleted)
        val speakJob3 = launch { tts.speak("Third cue", fallbackDurationMs = 10_000L) }
        runCurrent()
        assertTrue("Superseded speak() during fallback must complete immediately", speakJob2.isCompleted)
        assertFalse(speakJob3.isCompleted)

        tts.stopImmediately()
        runCurrent()
        assertTrue(speakJob3.isCompleted)
        tts.release()
    }

    @Test
    fun media3PlayFromCompletedHonorsPendingInMemorySelectedVoiceFeelBeforeStoreFlushes() {
        val testDispatcher = StandardTestDispatcher()
        val testScope = TestScope(testDispatcher)
        val coordinator = buildBlockingCoordinator(testScope, testDispatcher)
        // DrivePreferenceStore still has null (simulating un-flushed async check-in write).
        val unFlushedStore = InMemoryDrivePreferenceStore(lastFeelKey = null)

        val container = AppContainer(
            themeStore = SharedPreferencesThemePreferenceStore(app),
            ioDispatcher = UnconfinedTestDispatcher(),
            driveStore = unFlushedStore,
            driveCoordinatorOverride = coordinator,
        )
        app.setContainerForTesting(container)

        val serviceController = Robolectric.buildService(DriveMediaSessionService::class.java).create()
        val service = serviceController.get()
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
            val session = service.onGetSession(controllerInfo)!!
            val sessionPlayer = session.player as DriveMediaSessionPlayer

            assertTrue(coordinator.startRoutine(DailyRoutineSequencer.buildRoutine(level = 1)))
            assertTrue(coordinator.completeSession())
            assertTrue(coordinator.submitVoiceFeel(VoiceFeel.TIRED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Player.STATE_ENDED, sessionPlayer.playbackState)

            // Steering-wheel play() from COMPLETED must pick up in-memory TIRED -> D4 recovery.
            sessionPlayer.play()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)
            assertTrue(coordinator.state.value.routine?.isSovtRecoveryMode == true)
            assertEquals(62, coordinator.state.value.routine?.effectiveRange?.highMidi) // D4
        } finally {
            serviceController.destroy()
            coordinator.release()
        }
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
