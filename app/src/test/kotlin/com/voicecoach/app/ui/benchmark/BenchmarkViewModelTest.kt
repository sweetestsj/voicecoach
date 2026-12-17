package com.voicecoach.app.ui.benchmark

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfileSnapshot
import com.voicecoach.app.mic.AudioRecordMicPitchSource
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MediaRecorderClipRecorder
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.app.ui.drive.DriveViewModel
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.state.BenchmarkStage
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.synth.WarmPianoSynth
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BenchmarkViewModelTest {
    private lateinit var app: VoiceCoachApplication
    private val detector = YinPitchDetector()
    private val sampleRate = 44_100

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun fullFourStageBenchmarkWithRealWarmPianoSynthPcmProducesAccurateSummaryAndClipPath() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)

            val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 128)
            val eventLog = mutableListOf<String>()
            val micSource = object : MicPitchSource {
                override val sampleRateHz: Int = sampleRate
                override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                override fun stop() {
                    eventLog += "mic_stop"
                }
            }
            val clipRecorder = object : VoiceClipRecorder {
                var startedClipId: String? = null
                override suspend fun startRecording(clipId: String): Boolean {
                    eventLog += "clip_start"
                    startedClipId = clipId
                    return true
                }

                override suspend fun stopAndSave(): ClipRecordingResult {
                    eventLog += "clip_stop_save"
                    return ClipRecordingResult.Saved(
                        filePath = "/data/user/0/com.voicecoach.app/files/voice_clips/${startedClipId}.m4a",
                        durationMs = 12_000L,
                    )
                }

                override suspend fun cancelAndDelete() {
                    eventLog += "clip_cancel"
                }
            }
            val store = InMemoryVocalProfilePreferenceStore(
                initialRange = VocalRange(lowMidi = 45, highMidi = 64), // A2..E4 (passaggio = 58 A#3)
            )
            val vm = BenchmarkViewModel(
                micPitchSource = micSource,
                voiceClipRecorder = clipRecorder,
                vocalProfileStore = store,
                ioDispatcher = dispatcher,
                clockEpochMs = { 1_766_100_000_000L },
                initialHasMicPermission = true,
            )
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isLoaded)

            vm.startWeeklyBenchmark()
            runCurrent()
            assertEquals(BenchmarkStage.STAGE_1_SCALE_ACCURACY, vm.uiState.value.checkState.stage)

            // Stage 1: Real WarmPianoSynth 5-tone scale (A2, B2, C#3, D3, E3) -> YinPitchDetector
            val scaleMidis = listOf(45, 47, 49, 50, 52)
            for ((idx, midi) in scaleMidis.withIndex()) {
                val pcm = WarmPianoSynth.synthesizeNotePcm(
                    frequencyHz = NoteMath.midiToHz(midi),
                    durationMs = 160,
                    sampleRateHz = sampleRate,
                )
                val detected = detector.detect(pcm.copyOfRange(800, 800 + 2_048), sampleRate)
                assertTrue(pitchFlow.tryEmit(detected))
                runCurrent()
                if (idx < scaleMidis.lastIndex) {
                    vm.advancePromptNote()
                    runCurrent()
                }
            }
            assertEquals(5, vm.uiState.value.checkState.stageFrameCount)

            // Stage 2: 5s Sustained Hold at Passaggio (A#3 = 58) with simulated onset scoop (-85c -> 0c)
            vm.advanceWeeklyStage()
            runCurrent()
            assertEquals(BenchmarkStage.STAGE_2_SUSTAINED_HOLD, vm.uiState.value.checkState.stage)
            val holdHz = NoteMath.midiToHz(58)
            for (idx in 0 until 32) {
                val offsetCents = if (idx < 5) -85.0 + (idx * 10.0) else 0.0
                val wave = synthesizeHarmonicWave(holdHz * 2.0.pow(offsetCents / 1200.0), amplitude = 0.35)
                assertTrue(pitchFlow.tryEmit(detector.detect(wave, sampleRate)))
                runCurrent()
            }

            // Stage 3: Clean Top Note Strain Guard (notes <= E4 comfortable ~0.17 amp, notes > E4 pushed +12 dB at 0.72 amp)
            vm.advanceWeeklyStage()
            runCurrent()
            assertEquals(BenchmarkStage.STAGE_3_STRAIN_GUARD, vm.uiState.value.checkState.stage)
            val promptCount = vm.uiState.value.promptStepCount
            for (step in 0 until promptCount) {
                val targetMidi = vm.uiState.value.checkState.currentTargetMidi!!
                val amp = if (targetMidi <= 64) 0.17 else 0.72
                val wave = synthesizeHarmonicWave(NoteMath.midiToHz(targetMidi), amplitude = amp)
                val frame = detector.detect(wave, sampleRate)
                assertTrue(pitchFlow.tryEmit(frame))
                runCurrent()
                if (step < promptCount - 1) {
                    vm.advancePromptNote()
                    runCurrent()
                }
            }

            // Stage 4: Stop mic BEFORE starting MediaRecorder clip capture
            vm.advanceWeeklyStage()
            advanceUntilIdle()
            assertEquals(BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP, vm.uiState.value.checkState.stage)
            assertTrue(vm.uiState.value.isRecordingClip)
            assertFalse(vm.uiState.value.isListening)
            val micStopIdx = eventLog.indexOf("mic_stop")
            val clipStartIdx = eventLog.indexOf("clip_start")
            assertTrue("AudioRecord must stop before MediaRecorder starts", micStopIdx in 0 until clipStartIdx)

            // Finish Stage 4 -> COMPLETED & persisted
            vm.advanceWeeklyStage()
            advanceUntilIdle()
            assertEquals(BenchmarkStage.COMPLETED, vm.uiState.value.checkState.stage)
            assertFalse(vm.uiState.value.isRecordingClip)

            val summary = vm.uiState.value.latestSavedSummary
            assertNotNull(summary)
            summary!!
            assertTrue("Expected real PCM scale error <= 3 cents, got ${summary.avgPitchErrorCents}", summary.avgPitchErrorCents <= 3.0)
            assertTrue(summary.hasOnsetScoop)
            assertFalse(summary.hasFlatDrift)
            assertEquals(63, summary.cleanTopMidi)
            assertEquals(65, summary.strainedAtMidi)
            assertNotNull(vm.uiState.value.savedClipPath)
            assertTrue(vm.uiState.value.savedClipPath!!.endsWith(".m4a"))
            assertEquals(summary, store.readSnapshot().latestBenchmarkSummary)
        }

    @Test
    fun rangeCalibrationPersistsVocalRangeAndSyncsImmediatelyToDriveViewModel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)

        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 32)
        val store = InMemoryVocalProfilePreferenceStore()
        val coordinator = buildBlockingCoordinator(dispatcher)
        val driveVm = DriveViewModel(
            coordinator = coordinator,
            driveStore = InMemoryDrivePreferenceStore(),
            ioDispatcher = dispatcher,
            vocalProfileStore = store,
        )
        val benchVm = BenchmarkViewModel(
            micPitchSource = object : MicPitchSource {
                override val sampleRateHz: Int = sampleRate
                override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                override fun stop() = Unit
            },
            voiceClipRecorder = object : VoiceClipRecorder {
                override suspend fun startRecording(clipId: String): Boolean = false
                override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                override suspend fun cancelAndDelete() = Unit
            },
            vocalProfileStore = store,
            ioDispatcher = dispatcher,
            initialHasMicPermission = true,
        )
        advanceUntilIdle()
        assertEquals("E4", driveVm.uiState.value.activeEffectiveTopNote)

        benchVm.startRangeCalibration()
        runCurrent()
        assertEquals(CalibrationPhase.CAPTURING_LOW, benchVm.uiState.value.calibrationPhase)

        // Emit G2 (MIDI 43) PCM through real YIN detector
        val g2Pcm = synthesizeHarmonicWave(NoteMath.midiToHz(43), amplitude = 0.35)
        assertTrue(pitchFlow.tryEmit(detector.detect(g2Pcm, sampleRate)))
        runCurrent()

        benchVm.lockLowNote()
        runCurrent()
        assertEquals(CalibrationPhase.CAPTURING_HIGH, benchVm.uiState.value.calibrationPhase)
        assertEquals(43, benchVm.uiState.value.capturedLowMidi)

        // Too narrow (< 5 semitones, A2 = 45) must fail closed without saving
        val a2Pcm = synthesizeHarmonicWave(NoteMath.midiToHz(45), amplitude = 0.35)
        assertTrue(pitchFlow.tryEmit(detector.detect(a2Pcm, sampleRate)))
        runCurrent()
        benchVm.lockHighNoteAndSave()
        runCurrent()
        assertEquals(CalibrationPhase.CAPTURING_HIGH, benchVm.uiState.value.calibrationPhase)
        assertNotNull(benchVm.uiState.value.errorMessage)
        assertNull(store.readSnapshot().calibratedRange)

        // Sing G4 (MIDI 67) -> saves G2..G4 & updates DriveViewModel immediately!
        val g4Pcm = synthesizeHarmonicWave(NoteMath.midiToHz(67), amplitude = 0.35)
        assertTrue(pitchFlow.tryEmit(detector.detect(g4Pcm, sampleRate)))
        runCurrent()
        benchVm.lockHighNoteAndSave()
        advanceUntilIdle()

        assertEquals(CalibrationPhase.SAVED, benchVm.uiState.value.calibrationPhase)
        val savedRange = store.readSnapshot().calibratedRange!!
        assertEquals(43, savedRange.lowMidi)
        assertEquals(67, savedRange.highMidi)
        assertEquals(VocalRange.estimatePassaggioMidi(43, 67), savedRange.passaggioMidi)
        assertEquals("G4", driveVm.uiState.value.activeEffectiveTopNote)

        coordinator.release()
    }

    @Test
    fun rapidCancelTabLeaveStopsMicDeletesPartialClipAndPermissionDeniedFailsClosed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)

        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
        var micStops = 0
        var clipCancels = 0
        val vm = BenchmarkViewModel(
            micPitchSource = object : MicPitchSource {
                override val sampleRateHz: Int = sampleRate
                override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                override fun stop() {
                    micStops += 1
                }
            },
            voiceClipRecorder = object : VoiceClipRecorder {
                override suspend fun startRecording(clipId: String): Boolean = true
                override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                override suspend fun cancelAndDelete() {
                    clipCancels += 1
                }
            },
            ioDispatcher = dispatcher,
            initialHasMicPermission = false,
        )
        advanceUntilIdle()

        // Permission denied blocks mic workflows cleanly.
        vm.startRangeCalibration()
        assertEquals(CalibrationPhase.IDLE, vm.uiState.value.calibrationPhase)
        assertNotNull(vm.uiState.value.errorMessage)
        vm.startWeeklyBenchmark()
        assertEquals(BenchmarkStage.IDLE, vm.uiState.value.checkState.stage)

        // Grant permission, advance into Stage 4 recording, then leave screen -> stops mic & deletes partial clip.
        vm.updateMicPermission(true)
        vm.startWeeklyBenchmark()
        runCurrent()
        vm.advanceWeeklyStage() // Stage 2
        vm.advanceWeeklyStage() // Stage 3
        vm.advanceWeeklyStage() // Stage 4 -> starts recording
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isRecordingClip)

        vm.onScreenStopOrLeave()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isListening)
        assertFalse(vm.uiState.value.isRecordingClip)
        assertEquals(BenchmarkStage.CANCELLED, vm.uiState.value.checkState.stage)
        assertTrue(micStops >= 1)
        assertEquals(1, clipCancels)

        // Real Android classes fail closed when RECORD_AUDIO permission is denied in Robolectric.
        val realMic = AudioRecordMicPitchSource(app, ioDispatcher = dispatcher)
        val emitted = realMic.pitchFrames().toList()
        assertTrue(emitted.isEmpty())
        realMic.stop()

        val realClipRecorder = MediaRecorderClipRecorder(app, ioDispatcher = dispatcher)
        assertFalse(realClipRecorder.startRecording("denied_clip"))
        assertTrue(realClipRecorder.stopAndSave() is ClipRecordingResult.Failed)
        val clipsDir = File(app.filesDir, MediaRecorderClipRecorder.CLIPS_DIR_NAME)
        assertTrue(clipsDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun twoThreadIoRacePreservesLatestCalibratedRangeUnderMutexAndGenGuard() {
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        try {
            val secondReadEntered = CountDownLatch(1)
            val allowSecondReadReturn = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val writeCount = AtomicInteger(0)
            val rangeCommitted = CountDownLatch(1)
            val backingSnap = AtomicReference(VocalProfileSnapshot())

            val store = object : VocalProfilePreferenceStore {
                override val changeCounter = kotlinx.coroutines.flow.MutableStateFlow(0L)
                override fun readSnapshot(): VocalProfileSnapshot {
                    if (readCount.incrementAndGet() == 2) {
                        secondReadEntered.countDown()
                        assertTrue(allowSecondReadReturn.await(5, TimeUnit.SECONDS))
                    }
                    return backingSnap.get()
                }

                override fun writeCalibratedRange(range: VocalRange) {
                    writeCount.incrementAndGet()
                    backingSnap.set(backingSnap.get().copy(calibratedRange = range))
                    rangeCommitted.countDown()
                }

                override fun writeLatestBenchmark(summary: BenchmarkSummary, clipPath: String?) = Unit
            }

            val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
            val vm = BenchmarkViewModel(
                micPitchSource = object : MicPitchSource {
                    override val sampleRateHz: Int = sampleRate
                    override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                    override fun stop() = Unit
                },
                voiceClipRecorder = object : VoiceClipRecorder {
                    override suspend fun startRecording(clipId: String): Boolean = false
                    override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                    override suspend fun cancelAndDelete() = Unit
                },
                vocalProfileStore = store,
                ioDispatcher = ioTracker,
                initialHasMicPermission = true,
            )
            runBlocking { withTimeout(5_000) { vm.uiState.first { it.isLoaded } } }
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()

            // Start stalled reload, then calibrate G2..G4 concurrently.
            vm.reloadProfile()
            assertTrue(secondReadEntered.await(5, TimeUnit.SECONDS))

            vm.startRangeCalibration()
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.calibrationPhase == CalibrationPhase.CAPTURING_LOW && it.isListening }
                }
            }
            mainTracker.awaitIdle()
            assertTrue(pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(43), 0.35), sampleRate)))
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.latestFrame?.nearestMidi == 43 }
                }
            }
            vm.lockLowNote()
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.calibrationPhase == CalibrationPhase.CAPTURING_HIGH }
                }
            }
            assertTrue(pitchFlow.tryEmit(detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(67), 0.35), sampleRate)))
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.latestFrame?.nearestMidi == 67 }
                }
            }
            vm.lockHighNoteAndSave()

            allowSecondReadReturn.countDown()
            assertTrue(rangeCommitted.await(5, TimeUnit.SECONDS))
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()

            assertEquals(1, writeCount.get())
            assertEquals(43, vm.uiState.value.calibratedRange.lowMidi)
            assertEquals(67, vm.uiState.value.calibratedRange.highMidi)
            assertEquals(67, backingSnap.get().calibratedRange?.highMidi)
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    @Test
    fun sharedPreferencesVocalProfileStorePersistsAndFailsClosedOnCorruptedJson() {
        val prefsName = "test_vocal_profile_prefs"
        app.getSharedPreferences(prefsName, 0).edit().clear().commit()
        val store = com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore(app, prefsName)

        assertNull(store.readSnapshot().calibratedRange)
        assertNull(store.readSnapshot().latestBenchmarkSummary)

        val range = VocalRange(lowMidi = 43, highMidi = 67)
        val summary = BenchmarkSummary(
            avgPitchErrorCents = 2.1,
            holdStabilityPercent = 94.0,
            onsetScoopCents = 10.0,
            hasOnsetScoop = false,
            flatDriftCents = 5.0,
            hasFlatDrift = false,
            cleanTopMidi = 65,
            strainedAtMidi = 67,
            clipPitchTrace = emptyList(),
            timestampEpochMs = 123456L,
        )
        store.writeCalibratedRange(range)
        store.writeLatestBenchmark(summary, "/files/voice_clips/clip_123.m4a")

        val reloaded = com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore(app, prefsName)
        val snap = reloaded.readSnapshot()
        assertEquals(range, snap.calibratedRange)
        assertEquals(summary, snap.latestBenchmarkSummary)
        assertEquals("/files/voice_clips/clip_123.m4a", snap.latestClipPath)

        // Corrupt JSON & invalid MIDI bounds fail closed without throwing.
        app.getSharedPreferences(prefsName, 0).edit()
            .putInt(com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore.KEY_LOW_MIDI, 90)
            .putInt(com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore.KEY_HIGH_MIDI, 40)
            .putString(
                com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore.KEY_LATEST_SUMMARY_JSON,
                "{not-valid-json",
            )
            .commit()
        val corrupted = reloaded.readSnapshot()
        assertNull(corrupted.calibratedRange)
        assertNull(corrupted.latestBenchmarkSummary)
    }

    @Test
    fun cancelDuringInFlightStage4StartRecordingDeletesClipAndNeverKillsSession2() {
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        try {
            val start1Entered = CountDownLatch(1)
            val allowStart1Finish = CountDownLatch(1)
            val cancel1Entered = CountDownLatch(1)
            val allowCancel1Finish = CountDownLatch(1)
            val startCallCount = AtomicInteger(0)
            val cancelCallCount = AtomicInteger(0)
            val activeClip = AtomicReference<String?>(null)
            val stage4StartedSession2 = CountDownLatch(1)

            val clipRecorder = object : VoiceClipRecorder {
                override suspend fun startRecording(clipId: String): Boolean {
                    val call = startCallCount.incrementAndGet()
                    if (call == 1) {
                        start1Entered.countDown()
                        assertTrue(allowStart1Finish.await(5, TimeUnit.SECONDS))
                        activeClip.set(clipId)
                        return true
                    }
                    activeClip.set(clipId)
                    stage4StartedSession2.countDown()
                    return true
                }

                override suspend fun stopAndSave(): ClipRecordingResult {
                    val saved = activeClip.getAndSet(null)
                    return if (saved != null) {
                        ClipRecordingResult.Saved("/files/voice_clips/$saved.m4a", 10_000L)
                    } else {
                        ClipRecordingResult.Failed("No active recording")
                    }
                }

                override suspend fun cancelAndDelete() {
                    val call = cancelCallCount.incrementAndGet()
                    activeClip.set(null)
                    if (call == 1) {
                        cancel1Entered.countDown()
                        assertTrue(allowCancel1Finish.await(5, TimeUnit.SECONDS))
                    }
                }
            }

            val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
            val vm = BenchmarkViewModel(
                micPitchSource = object : MicPitchSource {
                    override val sampleRateHz: Int = sampleRate
                    override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                    override fun stop() = Unit
                },
                voiceClipRecorder = clipRecorder,
                ioDispatcher = ioTracker,
                clockEpochMs = { 5000L + startCallCount.get() },
                initialHasMicPermission = true,
            )
            runBlocking { withTimeout(5_000) { vm.uiState.first { it.isLoaded } } }
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()

            // Bug #1: Advance Session #1 to Stage 4, then cancel while startRecording() is suspended.
            vm.startWeeklyBenchmark()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage() // Stage 4 -> enters startRecording #1
            assertTrue(start1Entered.await(5, TimeUnit.SECONDS))
            assertFalse(vm.uiState.value.isRecordingClip)

            vm.onScreenStopOrLeave() // cancels while startRecording #1 is still in flight
            allowStart1Finish.countDown()
            assertTrue("Cancelled in-flight startRecording must call cancelAndDelete()", cancel1Entered.await(5, TimeUnit.SECONDS))

            // Bug #2: While Session #1's cancelAndDelete() is stalled, start Session #2 -> Stage 4.
            vm.startWeeklyBenchmark()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage()
            allowCancel1Finish.countDown()

            assertTrue(stage4StartedSession2.await(5, TimeUnit.SECONDS))
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()

            assertTrue("Session #2 clip recording must remain active", vm.uiState.value.isRecordingClip)
            assertNotNull("Session #2 clip must not be wiped by Session #1 cleanup", activeClip.get())
            assertEquals(1, cancelCallCount.get())

            // Finishing Session #2 saves its .m4a clip cleanly.
            vm.advanceWeeklyStage()
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.checkState.stage == BenchmarkStage.COMPLETED }
                }
            }
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()
            assertNotNull(vm.uiState.value.savedClipPath)
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    @Test
    fun doubleTappingFinishInStage4IsIdempotentAndPreservesSavedClipPath() {
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        try {
            val stopEntered = CountDownLatch(1)
            val allowStopFinish = CountDownLatch(1)
            val stopCalls = AtomicInteger(0)
            val store = InMemoryVocalProfilePreferenceStore()

            val clipRecorder = object : VoiceClipRecorder {
                private var currentClip: String? = null
                override suspend fun startRecording(clipId: String): Boolean {
                    currentClip = "/files/voice_clips/$clipId.m4a"
                    return true
                }

                override suspend fun stopAndSave(): ClipRecordingResult {
                    stopCalls.incrementAndGet()
                    stopEntered.countDown()
                    assertTrue(allowStopFinish.await(5, TimeUnit.SECONDS))
                    val path = currentClip
                    currentClip = null
                    return if (path != null) {
                        ClipRecordingResult.Saved(path, 12_000L)
                    } else {
                        ClipRecordingResult.Failed("No active clip")
                    }
                }

                override suspend fun cancelAndDelete() {
                    currentClip = null
                }
            }

            val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
            val vm = BenchmarkViewModel(
                micPitchSource = object : MicPitchSource {
                    override val sampleRateHz: Int = sampleRate
                    override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                    override fun stop() = Unit
                },
                voiceClipRecorder = clipRecorder,
                vocalProfileStore = store,
                ioDispatcher = ioTracker,
                clockEpochMs = { 777L },
                initialHasMicPermission = true,
            )
            runBlocking { withTimeout(5_000) { vm.uiState.first { it.isLoaded } } }

            vm.startWeeklyBenchmark()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage()
            vm.advanceWeeklyStage()
            runBlocking { withTimeout(5_000) { vm.uiState.first { it.isRecordingClip } } }

            // Tap Finish #1 -> stalls inside stopAndSave(); Tap Finish #2 must be an idempotent no-op.
            vm.advanceWeeklyStage()
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS))
            vm.advanceWeeklyStage()

            allowStopFinish.countDown()
            runBlocking {
                withTimeout(5_000) {
                    vm.uiState.first { it.checkState.stage == BenchmarkStage.COMPLETED }
                }
            }
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()

            assertEquals(1, stopCalls.get())
            assertNotNull(vm.uiState.value.savedClipPath)
            assertEquals(vm.uiState.value.savedClipPath, store.readSnapshot().latestClipPath)
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    @Test
    fun lockLowNoteClearsStaleLatestFrameSoImmediateLockHighFailsClosed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
        val store = InMemoryVocalProfilePreferenceStore()

        val vm = BenchmarkViewModel(
            micPitchSource = object : MicPitchSource {
                override val sampleRateHz: Int = sampleRate
                override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                override fun stop() = Unit
            },
            voiceClipRecorder = object : VoiceClipRecorder {
                override suspend fun startRecording(clipId: String): Boolean = false
                override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                override suspend fun cancelAndDelete() = Unit
            },
            vocalProfileStore = store,
            ioDispatcher = dispatcher,
            initialHasMicPermission = true,
        )
        advanceUntilIdle()

        vm.startRangeCalibration()
        runCurrent()
        val g2 = detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(43), 0.35), sampleRate)
        assertTrue(pitchFlow.tryEmit(g2))
        runCurrent()
        assertNotNull(vm.uiState.value.latestFrame)

        vm.lockLowNote()
        runCurrent()
        assertEquals(CalibrationPhase.CAPTURING_HIGH, vm.uiState.value.calibrationPhase)
        assertNull("lockLowNote() must clear stale latestFrame", vm.uiState.value.latestFrame)
        assertTrue(vm.uiState.value.pitchTrace.isEmpty())

        // Immediate lockHighNoteAndSave() with no fresh CAPTURING_HIGH frames must fail closed.
        vm.lockHighNoteAndSave()
        runCurrent()
        assertEquals(CalibrationPhase.CAPTURING_HIGH, vm.uiState.value.calibrationPhase)
        assertNotNull(vm.uiState.value.errorMessage)
        assertNull(store.readSnapshot().calibratedRange)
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

    private fun buildBlockingCoordinator(dispatcher: CoroutineDispatcher): DriveRoutinePlaybackCoordinator {
        return DriveRoutinePlaybackCoordinator(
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
