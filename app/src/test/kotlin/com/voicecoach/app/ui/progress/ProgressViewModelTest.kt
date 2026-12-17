package com.voicecoach.app.ui.progress

import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.MediaPlayerEngine
import com.voicecoach.app.audio.MediaPlayerVoiceTimeMachinePlayer
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.InMemoryThemePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.db.InMemoryVoiceCoachRepository
import com.voicecoach.app.data.db.VocalProfileState
import com.voicecoach.app.data.db.VoiceCoachSnapshot
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.app.ui.AppShellViewModel
import com.voicecoach.app.ui.benchmark.BenchmarkViewModel
import com.voicecoach.app.ui.drive.DriveViewModel
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.progress.BenchmarkHistoryRecord
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.DailySessionRecord
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.progress.VoiceCoachBackupCodec
import com.voicecoach.core.progress.VoiceCoachBackupV2
import com.voicecoach.core.state.ThemeMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressViewModelTest {
    private val dayMs = ProgressComparisonEngine.MILLIS_PER_DAY
    private val nowMs = 1_766_500_000_000L

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun windowSwitchingUpdatesComparisonsRapidAbToggleRejectsStaleCompletionAndSafHandlesSuccessAndFailure() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)

            val tempDir = createTempDirectory("vc_time_machine_test").toFile()
            try {
                val clipsDir = File(tempDir, "voice_clips").apply { mkdirs() }
                File(clipsDir, "clip_30d.m4a").writeBytes(byteArrayOf(1, 2, 3))
                File(clipsDir, "clip_90d.m4a").writeBytes(byteArrayOf(4, 5, 6))
                File(clipsDir, "clip_today.m4a").writeBytes(byteArrayOf(7, 8, 9))

                val b90 = BenchmarkHistoryRecord(
                    id = "b90",
                    timestampEpochMs = nowMs - 88L * dayMs,
                    avgPitchErrorCents = 34.0,
                    holdStabilityPercent = 68.0,
                    onsetScoopCents = 30.0,
                    hasOnsetScoop = true,
                    flatDriftCents = 20.0,
                    hasFlatDrift = true,
                    cleanLowMidi = 45,
                    cleanTopMidi = 63,
                    strainedAtMidi = 64,
                    clipRelativePath = "voice_clips/clip_90d.m4a",
                )
                val b30 = BenchmarkHistoryRecord(
                    id = "b30",
                    timestampEpochMs = nowMs - 30L * dayMs,
                    avgPitchErrorCents = 28.0,
                    holdStabilityPercent = 71.0,
                    onsetScoopCents = 18.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 10.0,
                    hasFlatDrift = false,
                    cleanLowMidi = 45,
                    cleanTopMidi = 64,
                    strainedAtMidi = 65,
                    clipRelativePath = "voice_clips/clip_30d.m4a",
                )
                val bToday = BenchmarkHistoryRecord(
                    id = "bToday",
                    timestampEpochMs = nowMs,
                    avgPitchErrorCents = 15.0,
                    holdStabilityPercent = 88.0,
                    onsetScoopCents = 8.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 3.0,
                    hasFlatDrift = false,
                    cleanLowMidi = 45,
                    cleanTopMidi = 66,
                    strainedAtMidi = 67,
                    clipRelativePath = "voice_clips/clip_today.m4a",
                )
                val sessions = List(6) { idx ->
                    DailySessionRecord(
                        id = "s$idx",
                        timestampEpochMs = nowMs - (5 - idx) * dayMs,
                        level = 2,
                        effectiveLowMidi = 45,
                        effectiveHighMidi = 64,
                        completed = true,
                        voiceFeel = VoiceFeel.FELT_FREE,
                    )
                }

                val repo = InMemoryVoiceCoachRepository(
                    ioDispatcher = dispatcher,
                    clockEpochMs = { nowMs },
                    initialSnapshot = VoiceCoachSnapshot(
                        profile = VocalProfileState(
                            calibratedRange = VocalRange(45, 64),
                            currentLevel = 2,
                            pitchToleranceCents = 35.0,
                            lastVoiceFeel = VoiceFeel.FELT_FREE,
                            themeMode = ThemeMode.DARK,
                            isLoaded = true,
                        ),
                        sessions = sessions,
                        benchmarks = listOf(b90, b30, bToday),
                    ),
                )

                val completionCallbacks = mutableListOf<() -> Unit>()
                var releasedEngines = 0
                val player = MediaPlayerVoiceTimeMachinePlayer(
                    filesDir = tempDir,
                    ioDispatcher = dispatcher,
                    engineFactory = {
                        object : MediaPlayerEngine {
                            override fun setDataSourceAndPrepare(path: String) = Unit
                            override fun start() = Unit
                            override fun setOnCompletionListener(listener: () -> Unit) {
                                completionCallbacks += listener
                            }

                            override fun setOnErrorListener(listener: () -> Unit) = Unit
                            override fun stopAndRelease() {
                                releasedEngines += 1
                            }
                        }
                    },
                )

                val vm = ProgressViewModel(
                    repository = repo,
                    timeMachinePlayer = player,
                    clockEpochMs = { nowMs },
                )
                advanceUntilIdle()

                assertTrue(vm.uiState.value.isLoaded)
                assertEquals(-13.0, vm.uiState.value.comparison.pitchErrorDeltaCents!!, 1e-6)
                assertEquals("voice_clips/clip_30d.m4a", vm.uiState.value.comparison.baselineClipPath)
                assertEquals(3, vm.uiState.value.progression.recommendedLevel)

                // Switch to 90-day window -> selects b90 baseline (-19c delta & clip_90d.m4a)
                vm.selectWindow(ComparisonWindow.DAYS_90)
                runCurrent()
                assertEquals(-19.0, vm.uiState.value.comparison.pitchErrorDeltaCents!!, 1e-6)
                assertEquals("voice_clips/clip_90d.m4a", vm.uiState.value.comparison.baselineClipPath)

                // Rapid A/B toggle: Play Baseline, then immediately Play Today.
                vm.toggleBaselineClip()
                advanceUntilIdle()
                assertEquals(ClipPlaybackSlot.BASELINE, vm.uiState.value.playbackState.activeSlot)
                assertTrue(vm.uiState.value.playbackState.isPlaying)

                vm.toggleCurrentClip()
                advanceUntilIdle()
                assertEquals(ClipPlaybackSlot.CURRENT, vm.uiState.value.playbackState.activeSlot)
                assertTrue(vm.uiState.value.playbackState.isPlaying)
                assertTrue(releasedEngines >= 1)

                // Stale completion callback from Baseline (index 0) must NOT clear Current playback!
                completionCallbacks[0].invoke()
                advanceUntilIdle()
                assertEquals(ClipPlaybackSlot.CURRENT, vm.uiState.value.playbackState.activeSlot)
                assertTrue(vm.uiState.value.playbackState.isPlaying)

                // Leaving screen immediately stops playback.
                vm.onScreenStopOrLeave()
                advanceUntilIdle()
                assertFalse(vm.uiState.value.playbackState.isPlaying)

                // SAF Export -> Corrupt Import fails closed -> Valid Import succeeds.
                var exportedText: String? = null
                vm.exportBackup { json ->
                    exportedText = json
                    true
                }
                advanceUntilIdle()
                assertNotNull(exportedText)
                assertFalse(vm.uiState.value.backupIsError)

                vm.importBackup { "{broken-json" }
                advanceUntilIdle()
                assertTrue(vm.uiState.value.backupIsError)
                assertEquals(3, vm.uiState.value.comparison.totalCompletedSessions.coerceAtMost(3))

                vm.importBackup { exportedText }
                advanceUntilIdle()
                assertFalse(vm.uiState.value.backupIsError)
                assertTrue(vm.uiState.value.backupStatusMessage!!.contains("Restored"))
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun driveViewModelUsesProgressionEngineLevelAndSpokenIntroWith30DayDelta() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)

        val repo = InMemoryVoiceCoachRepository(
            ioDispatcher = dispatcher,
            clockEpochMs = { nowMs },
            initialSnapshot = VoiceCoachSnapshot(
                profile = VocalProfileState(
                    calibratedRange = VocalRange(45, 64),
                    currentLevel = 2,
                    pitchToleranceCents = 35.0,
                    lastVoiceFeel = VoiceFeel.FELT_FREE,
                    isLoaded = true,
                ),
                sessions = List(6) { idx ->
                    DailySessionRecord(
                        id = "s$idx",
                        timestampEpochMs = nowMs - (6 - idx) * dayMs,
                        level = 2,
                        effectiveLowMidi = 45,
                        effectiveHighMidi = 64,
                        completed = true,
                        voiceFeel = VoiceFeel.FELT_FREE,
                    )
                },
                benchmarks = listOf(
                    BenchmarkHistoryRecord(
                        id = "b_30",
                        timestampEpochMs = nowMs - 30L * dayMs,
                        avgPitchErrorCents = 28.0,
                        holdStabilityPercent = 74.0,
                        onsetScoopCents = 12.0,
                        hasOnsetScoop = false,
                        flatDriftCents = 6.0,
                        hasFlatDrift = false,
                        cleanLowMidi = 45,
                        cleanTopMidi = 64,
                        strainedAtMidi = 65,
                    ),
                    BenchmarkHistoryRecord(
                        id = "b_today",
                        timestampEpochMs = nowMs,
                        avgPitchErrorCents = 15.0,
                        holdStabilityPercent = 90.0,
                        onsetScoopCents = 5.0,
                        hasOnsetScoop = false,
                        flatDriftCents = 2.0,
                        hasFlatDrift = false,
                        cleanLowMidi = 45,
                        cleanTopMidi = 65,
                        strainedAtMidi = 66,
                    ),
                ),
            ),
        )

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = object : PcmAudioPlayer {
                override val sampleRateHz: Int = 8_000
                override fun setVolume(volume: Float) = Unit
                override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
                    CompletableDeferred<Unit>().await()
                }

                override fun stopImmediately() = Unit
                override fun release() = Unit
            },
            ttsSpeaker = object : CoachTtsSpeaker {
                override fun setVolume(volume: Float) = Unit
                override suspend fun speak(text: String, fallbackDurationMs: Long) {
                    CompletableDeferred<Unit>().await()
                }

                override fun stopImmediately() = Unit
                override fun release() = Unit
            },
            focusControllerFactory = {
                object : DriveAudioFocusController {
                    override fun requestFocus(): Boolean = true
                    override fun abandonFocus() = Unit
                    override fun onAudioFocusChange(focusChange: Int) = Unit
                }
            },
            scope = TestScope(dispatcher),
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val driveVm = DriveViewModel(
            coordinator = coordinator,
            driveStore = InMemoryDrivePreferenceStore(),
            ioDispatcher = dispatcher,
            repository = repo,
            clockEpochMs = { nowMs },
        )
        advanceUntilIdle()

        assertTrue(driveVm.uiState.value.isLoaded)
        assertEquals(3, driveVm.uiState.value.level)
        assertTrue(driveVm.uiState.value.spokenIntroText.contains("28 to 15 cents"))
        assertEquals("F4", driveVm.uiState.value.activeEffectiveTopNote) // +1 semitone nudge after 6 FELT_FREE

        driveVm.startSession()
        runCurrent()
        val activeRoutine = coordinator.state.value.routine!!
        assertEquals(3, activeRoutine.level)
        assertTrue(activeRoutine.hasEarChecks()) // Lv 3 unlocks Eyes-Free Ear Checks
        assertEquals(driveVm.uiState.value.spokenIntroText, activeRoutine.steps.first().spokenCue)

        // Post-Drive TIRED check-in records session to Room & trims next session by 2 semitones.
        coordinator.completeSession()
        driveVm.submitVoiceFeel(VoiceFeel.TIRED)
        advanceUntilIdle()

        assertEquals(7, repo.state.value.sessions.size)
        assertEquals(VoiceFeel.TIRED, repo.state.value.sessions.last().voiceFeel)
        assertTrue(driveVm.uiState.value.isSovtRecoveryMode)

        coordinator.release()
    }

    @Test
    fun backupRestoreSyncsKeepScreenOnToDriveAndResetsClearedRangeAndBenchmarksInBenchmarkViewModel() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)

            val themeStore = InMemoryThemePreferenceStore("dark")
            val driveStore = InMemoryDrivePreferenceStore("tired")
            val profileStore = InMemoryVocalProfilePreferenceStore(initialRange = VocalRange(43, 67))
            val repo = InMemoryVoiceCoachRepository(
                themeStore = themeStore,
                driveStore = driveStore,
                vocalProfileStore = profileStore,
                ioDispatcher = dispatcher,
                clockEpochMs = { nowMs },
                initialSnapshot = VoiceCoachSnapshot(
                    profile = VocalProfileState(
                        calibratedRange = VocalRange(43, 67), // G2..G4
                        currentLevel = 3,
                        pitchToleranceCents = 20.0,
                        lastVoiceFeel = VoiceFeel.TIRED,
                        keepScreenOn = false,
                        themeMode = ThemeMode.DARK,
                        isLoaded = true,
                    ),
                    benchmarks = listOf(
                        BenchmarkHistoryRecord(
                            id = "old_bench",
                            timestampEpochMs = nowMs - dayMs,
                            avgPitchErrorCents = 19.0,
                            holdStabilityPercent = 87.0,
                            onsetScoopCents = 6.0,
                            hasOnsetScoop = false,
                            flatDriftCents = 2.0,
                            hasFlatDrift = false,
                            cleanLowMidi = 43,
                            cleanTopMidi = 67,
                            strainedAtMidi = null,
                            clipRelativePath = "voice_clips/old.m4a",
                        ),
                    ),
                ),
            )
            val coordinator = DriveRoutinePlaybackCoordinator(
                pcmPlayer = object : PcmAudioPlayer {
                    override val sampleRateHz: Int = 8_000
                    override fun setVolume(volume: Float) = Unit
                    override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) = Unit
                    override fun stopImmediately() = Unit
                    override fun release() = Unit
                },
                ttsSpeaker = object : CoachTtsSpeaker {
                    override fun setVolume(volume: Float) = Unit
                    override suspend fun speak(text: String, fallbackDurationMs: Long) = Unit
                    override fun stopImmediately() = Unit
                    override fun release() = Unit
                },
                focusControllerFactory = {
                    object : DriveAudioFocusController {
                        override fun requestFocus(): Boolean = true
                        override fun abandonFocus() = Unit
                        override fun onAudioFocusChange(focusChange: Int) = Unit
                    }
                },
                scope = TestScope(dispatcher),
                synthDispatcher = dispatcher,
                sampleRateHz = 8_000,
            )

            val shellVm = AppShellViewModel(themeStore, dispatcher, repository = repo)
            val driveVm = DriveViewModel(
                coordinator = coordinator,
                driveStore = driveStore,
                ioDispatcher = dispatcher,
                vocalProfileStore = profileStore,
                repository = repo,
                clockEpochMs = { nowMs },
            )
            val benchVm = BenchmarkViewModel(
                micPitchSource = object : MicPitchSource {
                    override val sampleRateHz: Int = 44_100
                    override fun pitchFrames(): Flow<PitchFrameResult> = emptyFlow()
                    override fun stop() = Unit
                },
                voiceClipRecorder = object : VoiceClipRecorder {
                    override suspend fun startRecording(clipId: String): Boolean = false
                    override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                    override suspend fun cancelAndDelete() = Unit
                },
                vocalProfileStore = profileStore,
                ioDispatcher = dispatcher,
                repository = repo,
            )
            val tempDir = createTempDirectory("vc_restore_test").toFile()
            val player = MediaPlayerVoiceTimeMachinePlayer(
                filesDir = tempDir,
                ioDispatcher = dispatcher,
                engineFactory = {
                    object : MediaPlayerEngine {
                        override fun setDataSourceAndPrepare(path: String) = Unit
                        override fun start() = Unit
                        override fun setOnCompletionListener(listener: () -> Unit) = Unit
                        override fun setOnErrorListener(listener: () -> Unit) = Unit
                        override fun stopAndRelease() = Unit
                    }
                },
            )
            val progressVm = ProgressViewModel(repo, player, clockEpochMs = { nowMs })
            advanceUntilIdle()

            assertFalse(driveVm.uiState.value.keepScreenOn)
            assertEquals(67, benchVm.uiState.value.calibratedRange.highMidi)
            assertTrue(benchVm.uiState.value.hasCalibratedRange)
            assertNotNull(benchVm.uiState.value.latestSavedSummary)
            assertEquals("voice_clips/old.m4a", benchVm.uiState.value.savedClipPath)

            // Restore backup with light theme, keepScreenOn = true, null calibrated range, empty benchmarks.
            val restoredBackupJson = VoiceCoachBackupCodec.encode(
                VoiceCoachBackupV2(
                    exportedAtEpochMs = nowMs,
                    themeModeKey = "light",
                    keepScreenOn = true,
                    calibratedLowMidi = null,
                    calibratedHighMidi = null,
                    currentLevel = 1,
                    pitchToleranceCents = 35.0,
                    dailySessions = emptyList(),
                    benchmarks = emptyList(),
                ),
            )
            progressVm.importBackup { restoredBackupJson }
            advanceUntilIdle()

            assertEquals(ThemeMode.LIGHT, shellVm.uiState.value.themeMode)
            assertTrue("DriveViewModel must sync keepScreenOn = true from restored backup", driveVm.uiState.value.keepScreenOn)
            assertEquals(VocalRange.DEFAULT, benchVm.uiState.value.calibratedRange)
            assertFalse("BenchmarkViewModel must reset hasCalibratedRange when backup has null range", benchVm.uiState.value.hasCalibratedRange)
            assertNull("BenchmarkViewModel must clear latestSavedSummary on empty benchmarks restore", benchVm.uiState.value.latestSavedSummary)
            assertNull("BenchmarkViewModel must clear savedClipPath on empty benchmarks restore", benchVm.uiState.value.savedClipPath)

            coordinator.release()
            player.release()
            tempDir.deleteRecursively()
        }

    @Test
    fun stopImmediateNonBlockingGenerationGuardNeverKillsSubsequentPlayClip() {
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        val tempDir = createTempDirectory("vc_stop_race").toFile()
        try {
            val clipsDir = File(tempDir, "voice_clips").apply { mkdirs() }
            File(clipsDir, "clip_1.m4a").writeBytes(byteArrayOf(1, 2, 3))
            File(clipsDir, "clip_2.m4a").writeBytes(byteArrayOf(4, 5, 6))

            val engineCounter = AtomicInteger(0)
            val engine2StopCalls = AtomicInteger(0)
            val play2Started = CountDownLatch(1)

            val player = MediaPlayerVoiceTimeMachinePlayer(
                filesDir = tempDir,
                ioDispatcher = ioTracker,
                engineFactory = {
                    val idx = engineCounter.incrementAndGet()
                    object : MediaPlayerEngine {
                        override fun setDataSourceAndPrepare(path: String) = Unit
                        override fun start() {
                            if (idx == 2) {
                                play2Started.countDown()
                            }
                        }

                        override fun setOnCompletionListener(listener: () -> Unit) = Unit
                        override fun setOnErrorListener(listener: () -> Unit) = Unit
                        override fun stopAndRelease() {
                            if (idx == 2) {
                                engine2StopCalls.incrementAndGet()
                            }
                        }
                    }
                },
            )

            runBlocking {
                assertTrue(player.playClip(ClipPlaybackSlot.BASELINE, "voice_clips/clip_1.m4a"))
                // Rapidly fire stopImmediateNonBlocking() immediately followed by playClip(CURRENT)
                player.stopImmediateNonBlocking()
                assertTrue(player.playClip(ClipPlaybackSlot.CURRENT, "voice_clips/clip_2.m4a"))
                assertTrue(play2Started.await(5, TimeUnit.SECONDS))
                ioTracker.awaitIdle()
            }

            assertEquals("Stale stopImmediateNonBlocking must never stop newer engine 2", 0, engine2StopCalls.get())
            assertTrue(player.state.value.isPlaying)
            assertEquals(ClipPlaybackSlot.CURRENT, player.state.value.activeSlot)
            player.release()
            ioTracker.awaitIdle()
        } finally {
            ioDelegate.close()
            tempDir.deleteRecursively()
        }
    }

    private class TrackingCoroutineDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        private val activeTasks = AtomicInteger(0)
        private val lock = Object()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            activeTasks.incrementAndGet()
            delegate.dispatch(
                context,
                Runnable {
                    try {
                        block.run()
                    } finally {
                        synchronized(lock) {
                            if (activeTasks.decrementAndGet() == 0) {
                                lock.notifyAll()
                            }
                        }
                    }
                },
            )
        }

        fun awaitIdle(timeoutMs: Long = 5_000L) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            synchronized(lock) {
                while (activeTasks.get() > 0) {
                    val remainingNs = deadline - System.nanoTime()
                    if (remainingNs <= 0L) {
                        throw AssertionError("Timed out waiting for dispatcher to become idle")
                    }
                    lock.wait((remainingNs / 1_000_000L).coerceAtLeast(1L))
                }
            }
        }
    }
}
