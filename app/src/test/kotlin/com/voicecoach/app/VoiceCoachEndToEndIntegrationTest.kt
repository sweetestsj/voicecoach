package com.voicecoach.app

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.audio.AndroidDriveAudioFocusController
import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveMediaSessionPlayer
import com.voicecoach.app.audio.DriveMediaSessionService
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.MediaPlayerEngine
import com.voicecoach.app.audio.MediaPlayerVoiceTimeMachinePlayer
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.InMemoryThemePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.db.RoomVoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachDatabase
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.app.ui.AppShellViewModel
import com.voicecoach.app.ui.benchmark.BenchmarkViewModel
import com.voicecoach.app.ui.benchmark.CalibrationPhase
import com.voicecoach.app.ui.drive.DriveViewModel
import com.voicecoach.app.ui.progress.ProgressViewModel
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.progress.SpokenCoachIntroGenerator
import com.voicecoach.core.state.BenchmarkStage
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.state.DriveSessionStatus
import com.voicecoach.core.state.ThemeMode
import com.voicecoach.core.synth.WarmPianoSynth
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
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

/**
 * Full end-to-end real-runtime integration test exercising the complete multi-day user journey
 * across Room SQLite, WarmPianoSynth PCM -> YinPitchDetector, DriveRoutinePlaybackCoordinator,
 * AndroidDriveAudioFocusController, Media3 DriveMediaSessionService, ProgressionEngine,
 * SpokenCoachIntroGenerator, VoiceTimeMachinePlayer, and VoiceCoachBackupCodec.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class VoiceCoachEndToEndIntegrationTest {
    private lateinit var app: VoiceCoachApplication
    private lateinit var db: VoiceCoachDatabase
    private val sampleRate = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ
    private val detector = YinPitchDetector()
    private val dayMs = ProgressComparisonEngine.MILLIS_PER_DAY

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        db = Room.inMemoryDatabaseBuilder(app, VoiceCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        app.setContainerForTesting(null)
        db.close()
    }

    @Test
    fun fullMultiDayJourneyAcrossRoomMedia3AudioFocusYinProgressionAndBackupRoundTrip() {
        val nowMs = AtomicLong(1_766_000_000_000L)
        val themeStore = InMemoryThemePreferenceStore()
        val driveStore = InMemoryDrivePreferenceStore()
        val profileStore = InMemoryVocalProfilePreferenceStore()

        val repo = RoomVoiceCoachRepository(
            dao = db.voiceCoachDao(),
            themeStore = themeStore,
            driveStore = driveStore,
            vocalProfileStore = profileStore,
            filesDir = app.filesDir,
            ioDispatcher = Dispatchers.IO,
            clockEpochMs = { nowMs.get() },
        )

        val clipsDir = File(app.filesDir, "voice_clips").apply { mkdirs() }
        val clip30dFile = File(clipsDir, "clip_baseline_30d.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        var todayClipFile: File? = null

        val micOpenedCount = AtomicInteger(0)
        val micStoppedCount = AtomicInteger(0)
        val clipRecorderStartedCount = AtomicInteger(0)
        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 128)
        val micPitchSource = object : MicPitchSource {
            override val sampleRateHz: Int = sampleRate
            override fun pitchFrames(): Flow<PitchFrameResult> {
                micOpenedCount.incrementAndGet()
                return pitchFlow
            }

            override fun stop() {
                micStoppedCount.incrementAndGet()
            }
        }
        val voiceClipRecorder = object : VoiceClipRecorder {
            private var currentFile: File? = null
            override suspend fun startRecording(clipId: String): Boolean {
                clipRecorderStartedCount.incrementAndGet()
                val f = File(clipsDir, "clip_${nowMs.get()}.m4a")
                f.writeBytes(byteArrayOf(5, 6, 7, 8, 9))
                currentFile = f
                todayClipFile = f
                return true
            }

            override suspend fun stopAndSave(): ClipRecordingResult {
                val saved = currentFile
                currentFile = null
                return if (saved != null && saved.exists()) {
                    ClipRecordingResult.Saved(saved.absolutePath, 12_000L)
                } else {
                    ClipRecordingResult.Failed("Missing")
                }
            }

            override suspend fun cancelAndDelete() {
                currentFile?.delete()
                currentFile = null
            }
        }

        val volumeHistory = mutableListOf<Float>()
        val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var audioFocusController: AndroidDriveAudioFocusController
        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = object : PcmAudioPlayer {
                override val sampleRateHz: Int = sampleRate
                override fun setVolume(volume: Float) {
                    volumeHistory += volume
                }

                override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
                    assertTrue("WarmPianoSynth must emit non-empty PCM", samples.isNotEmpty())
                    CompletableDeferred<Unit>().await()
                }

                override fun stopImmediately() = Unit
                override fun release() = Unit
            },
            ttsSpeaker = object : CoachTtsSpeaker {
                override fun setVolume(volume: Float) = Unit
                override suspend fun speak(text: String, fallbackDurationMs: Long) {
                    assertTrue(text.isNotBlank())
                    CompletableDeferred<Unit>().await()
                }

                override fun stopImmediately() = Unit
                override fun release() = Unit
            },
            focusControllerFactory = { listener ->
                AndroidDriveAudioFocusController(app, listener).also {
                    audioFocusController = it
                }
            },
            scope = coordinatorScope,
            synthDispatcher = Dispatchers.Default,
            sampleRateHz = sampleRate,
        )

        val timeMachinePlayer = MediaPlayerVoiceTimeMachinePlayer(
            filesDir = app.filesDir,
            ioDispatcher = Dispatchers.IO,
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

        val container = AppContainer(
            themeStore = themeStore,
            ioDispatcher = Dispatchers.IO,
            driveStore = driveStore,
            vocalProfileStore = profileStore,
            driveCoordinatorOverride = coordinator,
            micPitchSourceFactory = { micPitchSource },
            voiceClipRecorderFactory = { voiceClipRecorder },
            voiceCoachRepositoryOverride = repo,
            voiceTimeMachinePlayerFactory = { timeMachinePlayer },
        )
        app.setContainerForTesting(container)

        val shellVm = AppShellViewModel(themeStore, Dispatchers.IO, repository = repo)
        val driveVm = DriveViewModel(
            coordinator = coordinator,
            driveStore = driveStore,
            ioDispatcher = Dispatchers.IO,
            vocalProfileStore = profileStore,
            repository = repo,
            clockEpochMs = { nowMs.get() },
        )
        val benchVm = BenchmarkViewModel(
            micPitchSource = micPitchSource,
            voiceClipRecorder = voiceClipRecorder,
            vocalProfileStore = profileStore,
            ioDispatcher = Dispatchers.IO,
            clockEpochMs = { nowMs.get() },
            initialHasMicPermission = true,
            repository = repo,
        )
        val progressVm = ProgressViewModel(
            repository = repo,
            timeMachinePlayer = timeMachinePlayer,
            clockEpochMs = { nowMs.get() },
        )

        awaitMainUntil {
            shellVm.uiState.value.isSettingsLoaded &&
                driveVm.uiState.value.isLoaded &&
                benchVm.uiState.value.isLoaded &&
                progressVm.uiState.value.isLoaded
        }

        // ------------------------------------------------------------------
        // 1. Initial Range Calibration (G2..G4) -> Drive Mode adopts G2..G4 with zero mic use
        // ------------------------------------------------------------------
        benchVm.startRangeCalibration()
        awaitMainUntil { benchVm.uiState.value.calibrationPhase == CalibrationPhase.CAPTURING_LOW && benchVm.uiState.value.isListening }
        pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(43), 0.35), sampleRate))
        awaitMainUntil { benchVm.uiState.value.latestFrame?.nearestMidi == 43 }
        benchVm.lockLowNote()
        awaitMainUntil { benchVm.uiState.value.calibrationPhase == CalibrationPhase.CAPTURING_HIGH }

        pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(67), 0.35), sampleRate))
        awaitMainUntil { benchVm.uiState.value.latestFrame?.nearestMidi == 67 }
        benchVm.lockHighNoteAndSave()
        awaitMainUntil {
            benchVm.uiState.value.calibrationPhase == CalibrationPhase.SAVED &&
                driveVm.uiState.value.activeEffectiveTopNote == "G4"
        }
        benchVm.onScreenStopOrLeave()
        assertEquals(43, repo.state.value.profile.calibratedRange?.lowMidi)
        assertEquals(67, repo.state.value.profile.calibratedRange?.highMidi)

        val micCallsBeforeDrive = micOpenedCount.get()
        val clipCallsBeforeDrive = clipRecorderStartedCount.get()

        // ------------------------------------------------------------------
        // 2. Drive Mode via Media3 steering-wheel commands + AudioFocus + 3 FELT_FREE sessions
        // ------------------------------------------------------------------
        val serviceController = Robolectric.buildService(DriveMediaSessionService::class.java).create()
        val service = serviceController.get()
        try {
            val ctrlInfo = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                app.packageName,
                Process.myPid(),
                Process.myUid(),
                1,
                1,
                true,
                Bundle.EMPTY,
            )
            val session = service.onGetSession(ctrlInfo)!!
            val sessionPlayer = session.player as DriveMediaSessionPlayer

            sessionPlayer.prepare()
            sessionPlayer.play()
            awaitMainUntil { coordinator.state.value.status == DriveSessionStatus.ACTIVE }
            assertEquals(67, coordinator.state.value.routine?.effectiveRange?.highMidi)

            service.onStartCommand(
                Intent(app, DriveMediaSessionService::class.java).apply {
                    action = DriveMediaSessionService.ACTION_START_DRIVE_FOREGROUND
                },
                0,
                1,
            )
            assertNotNull(shadowOf(service).lastForegroundNotification)

            // Steering-wheel Next / Previous / Pause / Play
            sessionPlayer.seekToNext()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, coordinator.state.value.currentStepIndex)

            sessionPlayer.seekToPrevious()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, coordinator.state.value.currentStepIndex)

            // AudioFocus duck (0.25f) and transient pause/auto-resume
            audioFocusController.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertEquals(0.25f, volumeHistory.last(), 1e-4f)
            audioFocusController.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(1.0f, volumeHistory.last(), 1e-4f)

            audioFocusController.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
            audioFocusController.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)

            // Drive Mode MUST NEVER touch AudioRecord or MediaRecorder.
            assertEquals("Drive Mode must never open MicPitchSource", micCallsBeforeDrive, micOpenedCount.get())
            assertEquals("Drive Mode must never open VoiceClipRecorder", clipCallsBeforeDrive, clipRecorderStartedCount.get())

            // Complete 3 consecutive FELT_FREE sessions across 3 days -> strictly +1 semitone nudge (G4 -> G#4 = 68)
            repeat(3) {
                nowMs.addAndGet(dayMs)
                if (coordinator.state.value.status != DriveSessionStatus.ACTIVE) {
                    driveVm.startSession()
                    awaitMainUntil { coordinator.state.value.status == DriveSessionStatus.ACTIVE }
                }
                driveVm.endSession()
                driveVm.submitVoiceFeel(VoiceFeel.FELT_FREE)
                awaitMainUntil { repo.state.value.sessions.size == it + 1 }
            }
            awaitMainUntil { driveVm.uiState.value.effectiveRange.highMidi == 68 }
            assertEquals(67, repo.state.value.profile.calibratedRange?.highMidi) // baseline preserved!
            assertEquals("G#4", driveVm.uiState.value.activeEffectiveTopNote)
            assertTrue(driveVm.uiState.value.spokenIntroText.wordCount() <= SpokenCoachIntroGenerator.MAX_SPOKEN_WORDS)
            assertTrue(driveVm.uiState.value.spokenIntroText.contains("G#4"))

            // ------------------------------------------------------------------
            // 3. TIRED Check-In -> immediate -2 semitone SOVT recovery override (G4 -> F4 = 65)
            // ------------------------------------------------------------------
            nowMs.addAndGet(dayMs)
            driveVm.startSession()
            awaitMainUntil { coordinator.state.value.status == DriveSessionStatus.ACTIVE }
            driveVm.endSession()
            driveVm.submitVoiceFeel(VoiceFeel.TIRED)
            awaitMainUntil {
                repo.state.value.sessions.size == 4 &&
                    driveVm.uiState.value.isSovtRecoveryMode &&
                    driveVm.uiState.value.effectiveRange.highMidi == 65
            }
            assertEquals("F4", driveVm.uiState.value.activeEffectiveTopNote)
            assertTrue(driveVm.uiState.value.spokenIntroText.contains("SOVT recovery"))
        } finally {
            serviceController.destroy()
        }

        // ------------------------------------------------------------------
        // 4. Weekly Benchmark with real WarmPianoSynth PCM -> YIN -> Strain Guard -> Progress Deltas + A/B Clips
        // ------------------------------------------------------------------
        val todayBenchmarkMs = nowMs.get()
        runBlocking {
            // Seed a 30-day-old baseline benchmark into Room for comparison deltas & A/B clip playback.
            repo.recordBenchmark(
                summary = BenchmarkSummary(
                    avgPitchErrorCents = 28.0,
                    holdStabilityPercent = 74.0,
                    onsetScoopCents = 20.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 12.0,
                    hasFlatDrift = false,
                    cleanTopMidi = 65, // F4
                    strainedAtMidi = 67,
                    clipPitchTrace = emptyList(),
                    timestampEpochMs = todayBenchmarkMs - 30L * dayMs,
                ),
                cleanLowMidi = 43,
                clipRelativePath = "voice_clips/clip_baseline_30d.m4a",
            )
        }

        benchVm.startWeeklyBenchmark()
        awaitMainUntil {
            benchVm.uiState.value.checkState.stage == BenchmarkStage.STAGE_1_SCALE_ACCURACY &&
                benchVm.uiState.value.isListening
        }
        // Stage 1: 5-tone scale with real WarmPianoSynth PCM -> YinPitchDetector
        repeat(benchVm.uiState.value.promptStepCount) { idx ->
            val midi = benchVm.uiState.value.checkState.currentTargetMidi!!
            val pcm = WarmPianoSynth.synthesizeNotePcm(
                frequencyHz = NoteMath.midiToHz(midi),
                durationMs = 160,
                sampleRateHz = sampleRate,
            )
            pitchFlow.tryEmit(detector.detect(pcm.copyOfRange(800, 800 + 2_048), sampleRate))
            awaitMainUntil { benchVm.uiState.value.checkState.stageFrameCount >= idx + 1 }
            if (idx < benchVm.uiState.value.promptStepCount - 1) {
                benchVm.advancePromptNote()
            }
        }

        // Stage 2: 5s steady hold (no scoop, no drift)
        benchVm.advanceWeeklyStage()
        awaitMainUntil { benchVm.uiState.value.checkState.stage == BenchmarkStage.STAGE_2_SUSTAINED_HOLD }
        val holdMidi = benchVm.uiState.value.checkState.currentTargetMidi!!
        repeat(16) { count ->
            pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(holdMidi), 0.35), sampleRate))
            awaitMainUntil { benchVm.uiState.value.checkState.stageFrameCount >= count + 1 }
        }

        // Stage 3: Clean Top Note Strain Guard (<= G4 clean @ 0.17 amp, > G4 strained +12 dB @ 0.72 amp)
        benchVm.advanceWeeklyStage()
        awaitMainUntil { benchVm.uiState.value.checkState.stage == BenchmarkStage.STAGE_3_STRAIN_GUARD }
        val strainSteps = benchVm.uiState.value.promptStepCount
        repeat(strainSteps) { step ->
            val targetMidi = benchVm.uiState.value.checkState.currentTargetMidi!!
            val amp = if (targetMidi <= 67) 0.17 else 0.72
            pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(targetMidi), amp), sampleRate))
            awaitMainUntil { benchVm.uiState.value.checkState.stageFrameCount >= step + 1 }
            if (step < strainSteps - 1) {
                benchVm.advancePromptNote()
            }
        }

        // Stage 4: Voice Time Machine .m4a clip capture -> Finish & Save
        benchVm.advanceWeeklyStage()
        awaitMainUntil {
            benchVm.uiState.value.checkState.stage == BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP &&
                benchVm.uiState.value.isRecordingClip
        }
        benchVm.advanceWeeklyStage()
        awaitMainUntil {
            benchVm.uiState.value.checkState.stage == BenchmarkStage.COMPLETED &&
                repo.state.value.benchmarks.size == 2
        }

        // Verify Progress Dashboard 30-day deltas & A/B clip playback
        awaitMainUntil {
            progressVm.uiState.value.comparison.hasBaselineComparison &&
                progressVm.uiState.value.comparison.currentClipPath != null
        }
        val comp = progressVm.uiState.value.comparison
        assertTrue("Pitch error should improve vs 28c baseline", comp.pitchErrorDeltaCents!! < 0.0)
        assertTrue("Stability should improve vs 74% baseline", comp.stabilityDeltaPercent!! > 0.0)
        assertTrue("Clean top note should improve vs F4 (65)", comp.cleanTopDeltaSemitones!! > 0)
        assertEquals("voice_clips/clip_baseline_30d.m4a", comp.baselineClipPath)
        assertTrue(comp.currentClipPath!!.startsWith("voice_clips/"))

        progressVm.toggleBaselineClip()
        awaitMainUntil {
            progressVm.uiState.value.playbackState.isPlaying &&
                progressVm.uiState.value.playbackState.activeSlot == ClipPlaybackSlot.BASELINE
        }
        progressVm.toggleCurrentClip()
        awaitMainUntil {
            progressVm.uiState.value.playbackState.isPlaying &&
                progressVm.uiState.value.playbackState.activeSlot == ClipPlaybackSlot.CURRENT
        }
        progressVm.stopClip()
        awaitMainUntil { !progressVm.uiState.value.playbackState.isPlaying }

        // ------------------------------------------------------------------
        // 5. Full JSON Backup Export -> Wipe Room DB -> Atomic Restore Round-Trip
        // ------------------------------------------------------------------
        shellVm.setTheme(ThemeMode.LIGHT)
        driveVm.toggleKeepScreenOn()
        awaitMainUntil {
            repo.state.value.profile.themeMode == ThemeMode.LIGHT &&
                repo.state.value.profile.keepScreenOn
        }

        var exportedJson: String? = null
        progressVm.exportBackup { payload ->
            exportedJson = payload
            true
        }
        awaitMainUntil { exportedJson != null && !progressVm.uiState.value.isBusyBackup }

        // Wipe Room tables & reset profile back to defaults
        shellVm.setTheme(ThemeMode.DARK)
        driveVm.toggleKeepScreenOn()
        runBlocking {
            db.voiceCoachDao().clearSessions()
            db.voiceCoachDao().clearBenchmarks()
            repo.saveCalibratedRange(VocalRange.DEFAULT)
        }
        awaitMainUntil {
            repo.state.value.sessions.isEmpty() &&
                repo.state.value.benchmarks.isEmpty() &&
                shellVm.uiState.value.themeMode == ThemeMode.DARK &&
                !driveVm.uiState.value.keepScreenOn
        }

        // Atomically restore from exported JSON -> 100% fidelity across all ViewModels!
        progressVm.importBackup { exportedJson }
        awaitMainUntil {
            repo.state.value.sessions.size == 4 &&
                repo.state.value.benchmarks.size == 2 &&
                shellVm.uiState.value.themeMode == ThemeMode.LIGHT &&
                driveVm.uiState.value.keepScreenOn &&
                benchVm.uiState.value.calibratedRange == VocalRange(43, 67)
        }

        assertEquals(ThemeMode.LIGHT, shellVm.uiState.value.themeMode)
        assertTrue(driveVm.uiState.value.keepScreenOn)
        assertTrue(driveVm.uiState.value.isSovtRecoveryMode)
        assertEquals(4, repo.state.value.sessions.size)
        assertEquals(2, repo.state.value.benchmarks.size)
        assertEquals(comp.currentClipPath, progressVm.uiState.value.comparison.currentClipPath)

        timeMachinePlayer.release()
        coordinator.release()
        coordinatorScope.cancel()
        clip30dFile.delete()
        todayClipFile?.delete()
    }

    private fun awaitMainUntil(timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            if (System.nanoTime() >= deadline) {
                throw AssertionError("Timed out waiting for E2E condition")
            }
            Thread.sleep(5L)
        }
    }

    private fun synthesizeHarmonicWave(frequencyHz: Double, amplitude: Double): FloatArray {
        return FloatArray(2_048) { i ->
            val t = i.toDouble() / sampleRate.toDouble()
            val raw = (sin(2.0 * PI * frequencyHz * t) +
                0.35 * sin(2.0 * PI * 2.0 * frequencyHz * t) +
                0.15 * sin(2.0 * PI * 3.0 * frequencyHz * t)) / 1.5
            (raw * amplitude).toFloat()
        }
    }

    private fun String.wordCount(): Int =
        trim().split(Regex("\\s+")).count { it.isNotEmpty() }
}
