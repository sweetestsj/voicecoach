package com.voicecoach.app.ui.benchmark

import android.Manifest
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.MainActivity
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.app.data.SharedPreferencesVocalProfilePreferenceStore
import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfileSnapshot
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.state.BenchmarkCheckState
import com.voicecoach.core.state.BenchmarkStage
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.synth.WarmPianoSynth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BenchmarkScreenRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: VoiceCoachApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)
        app.getSharedPreferences(SharedPreferencesThemePreferenceStore.PREFS_NAME, 0).edit().clear().commit()
        app.getSharedPreferences(SharedPreferencesVocalProfilePreferenceStore.PREFS_NAME, 0).edit().clear().commit()
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @After
    fun tearDown() {
        app.setContainerForTesting(null)
    }

    @Test
    fun benchmarkScreenShowsPermissionCardWhenDeniedAndRendersRibbonWithReducedMotionAndSummaryWhenGranted() {
        var micOpenedInDrive = false
        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 32)
        val detector = YinPitchDetector()
        val profileStore = SharedPreferencesVocalProfilePreferenceStore(app)

        app.setContainerForTesting(
            AppContainer(
                themeStore = SharedPreferencesThemePreferenceStore(app),
                ioDispatcher = UnconfinedTestDispatcher(),
                driveStore = InMemoryDrivePreferenceStore(),
                vocalProfileStore = profileStore,
                micPitchSourceFactory = {
                    object : MicPitchSource {
                        override val sampleRateHz: Int = 44_100
                        override fun pitchFrames(): Flow<PitchFrameResult> {
                            micOpenedInDrive = true
                            return pitchFlow
                        }

                        override fun stop() = Unit
                    }
                },
                voiceClipRecorderFactory = {
                    object : VoiceClipRecorder {
                        override suspend fun startRecording(clipId: String): Boolean = true
                        override suspend fun stopAndSave(): ClipRecordingResult =
                            ClipRecordingResult.Saved("/tmp/clip_demo.m4a", 12_000L)

                        override suspend fun cancelAndDelete() = Unit
                    }
                },
            ),
        )

        // 1. Denied permission: Drive Mode opens zero mic, Benchmark shows permission prompt.
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
            assertFalse(micOpenedInDrive)

            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.onNodeWithTag("screen_benchmark").assertIsDisplayed()
            composeRule.onNodeWithTag("benchmark_permission_card").assertIsDisplayed()
            composeRule.onNodeWithTag("benchmark_request_permission_button").assertIsDisplayed()
            composeRule.onNodeWithTag("calibration_action_button").assertIsNotEnabled()
            assertFalse(micOpenedInDrive)
        }

        // 2. Grant permission + Reduced Motion ON: verify PitchRibbonCanvas & 4-stage Benchmark Summary.
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0.0f)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.onNodeWithTag("benchmark_permission_card").assertDoesNotExist()
            composeRule.onNodeWithTag("calibration_action_button").assertIsEnabled()

            // Switch to Weekly Check mode and start 4-stage flow.
            composeRule.onNodeWithTag("benchmark_mode_weekly").performClick()
            composeRule.onNodeWithTag("benchmark_start_button")
                .performScrollTo()
                .performClick()

            composeRule.onNodeWithTag("benchmark_stage_label")
                .performScrollTo()
                .assertTextContains("Stage 1/4", substring = true)
            composeRule.onNodeWithTag("pitch_ribbon_canvas")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "reduced_motion"))

            // Pipe real WarmPianoSynth PCM into YIN and feed live ribbon.
            val pcm = WarmPianoSynth.synthesizeNotePcm(NoteMath.midiToHz(45), durationMs = 160)
            pitchFlow.tryEmit(detector.detect(pcm.copyOfRange(800, 800 + 2_048), 44_100))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("benchmark_live_readout")
                .performScrollTo()
                .assertTextContains("cents", substring = true)

            // Advance Stages 1 -> 2 -> 3 -> 4 -> Completed Summary Card.
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick()
            composeRule.onNodeWithTag("benchmark_stage_label")
                .performScrollTo()
                .assertTextContains("Stage 2/4", substring = true)
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick()
            composeRule.onNodeWithTag("benchmark_stage_label")
                .performScrollTo()
                .assertTextContains("Stage 3/4", substring = true)
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick()
            composeRule.onNodeWithTag("benchmark_stage_label")
                .performScrollTo()
                .assertTextContains("Stage 4/4", substring = true)
            composeRule.onNodeWithTag("benchmark_clip_recording_chip")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick()

            composeRule.onNodeWithTag("benchmark_summary_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("benchmark_clip_status")
                .performScrollTo()
                .assertTextContains("clip_demo.m4a", substring = true)
        }
    }

    @Test
    fun leavingBenchmarkTabImmediatelyStopsMicAndCancelsPartialClip() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val pitchFlow = MutableSharedFlow<PitchFrameResult>(extraBufferCapacity = 16)
        var micStops = 0
        var clipCancelled = 0

        app.setContainerForTesting(
            AppContainer(
                themeStore = SharedPreferencesThemePreferenceStore(app),
                ioDispatcher = UnconfinedTestDispatcher(),
                driveStore = InMemoryDrivePreferenceStore(),
                micPitchSourceFactory = {
                    object : MicPitchSource {
                        override val sampleRateHz: Int = 44_100
                        override fun pitchFrames(): Flow<PitchFrameResult> = pitchFlow
                        override fun stop() {
                            micStops += 1
                        }
                    }
                },
                voiceClipRecorderFactory = {
                    object : VoiceClipRecorder {
                        override suspend fun startRecording(clipId: String): Boolean = true
                        override suspend fun stopAndSave(): ClipRecordingResult = ClipRecordingResult.Cancelled
                        override suspend fun cancelAndDelete() {
                            clipCancelled += 1
                        }
                    }
                },
            ),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.onNodeWithTag("benchmark_mode_weekly").performClick()
            composeRule.onNodeWithTag("benchmark_start_button").performScrollTo().performClick()
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick() // Stage 2
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick() // Stage 3
            composeRule.onNodeWithTag("benchmark_advance_button").performScrollTo().performClick() // Stage 4 clip recording
            composeRule.onNodeWithTag("benchmark_clip_recording_chip").performScrollTo().assertIsDisplayed()

            // Switch back to Drive tab -> DisposableEffect releases mic & cancels partial clip immediately.
            composeRule.onNodeWithTag("tab_drive").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
            assertTrue(micStops >= 1)
            assertTrue(clipCancelled >= 1)
        }
    }

    @Test
    fun slowVocalProfileStoreHoldsAntiFlashBackdropAndPreventsBenchmarkBypassBeforeLoad() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val ioExecutor = Executors.newFixedThreadPool(2)
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val themeAndDriveResolved = CountDownLatch(2)
        val allowProfileRead = CountDownLatch(1)

        val fastThemeStore = object : ThemePreferenceStore {
            override fun readThemeKey(): String {
                themeAndDriveResolved.countDown()
                return "dark"
            }

            override fun writeThemeKey(key: String) = Unit
        }
        val fastDriveStore = object : com.voicecoach.app.data.DrivePreferenceStore {
            override fun readLastVoiceFeelKey(): String? {
                themeAndDriveResolved.countDown()
                return null
            }

            override fun writeLastVoiceFeelKey(key: String) = Unit
        }
        val slowCalibratedStore = object : VocalProfilePreferenceStore {
            override val changeCounter = MutableStateFlow(0L)
            override fun readSnapshot(): VocalProfileSnapshot {
                assertTrue(allowProfileRead.await(5, TimeUnit.SECONDS))
                return VocalProfileSnapshot(calibratedRange = VocalRange(lowMidi = 43, highMidi = 67))
            }

            override fun writeCalibratedRange(range: VocalRange) = Unit
            override fun writeLatestBenchmark(summary: BenchmarkSummary, clipPath: String?) = Unit
        }

        // Programmatic start calls before isLoaded == true must be no-ops.
        val guardVm = BenchmarkViewModel(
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
            vocalProfileStore = slowCalibratedStore,
            ioDispatcher = ioDispatcher,
            initialHasMicPermission = true,
        )
        assertFalse(guardVm.uiState.value.isLoaded)
        guardVm.startRangeCalibration()
        guardVm.startWeeklyBenchmark()
        assertEquals(CalibrationPhase.IDLE, guardVm.uiState.value.calibrationPhase)
        assertEquals(BenchmarkStage.IDLE, guardVm.uiState.value.checkState.stage)

        app.setContainerForTesting(
            AppContainer(
                themeStore = fastThemeStore,
                ioDispatcher = ioDispatcher,
                driveStore = fastDriveStore,
                vocalProfileStore = slowCalibratedStore,
            ),
        )

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(themeAndDriveResolved.await(5, TimeUnit.SECONDS))
                composeRule.waitForIdle()

                // Anti-flash backdrop holds while slow vocalProfileStore loads G2..G4.
                composeRule.onNodeWithTag("startup_loading_backdrop").assertIsDisplayed()
                composeRule.onNodeWithTag("screen_benchmark").assertDoesNotExist()

                allowProfileRead.countDown()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithTag("tab_benchmark").assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }

                composeRule.onNodeWithTag("tab_benchmark").performClick()
                composeRule.onNodeWithTag("benchmark_range_summary")
                    .performScrollTo()
                    .assertTextContains("G2 – G4", substring = true)
            }
        } finally {
            allowProfileRead.countDown()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun pitchRibbonCanvasAndReadoutSanitizeNanAndInfinityWithoutCrashing() {
        val nanFrame = PitchFrameResult(
            isVoiced = true,
            frequencyHz = 220.0,
            nearestMidi = 57,
            noteName = "A3",
            centsError = Double.NaN,
            confidence = 0.92,
            rmsDb = Double.POSITIVE_INFINITY,
        )
        val infFrame = PitchFrameResult(
            isVoiced = true,
            frequencyHz = 220.0,
            nearestMidi = 57,
            noteName = "A3",
            centsError = Double.NEGATIVE_INFINITY,
            confidence = 0.90,
            rmsDb = Double.NaN,
        )
        val corruptedSummary = BenchmarkSummary(
            avgPitchErrorCents = Double.NaN,
            holdStabilityPercent = Double.NaN,
            onsetScoopCents = Double.NaN,
            hasOnsetScoop = false,
            flatDriftCents = Double.NaN,
            hasFlatDrift = false,
            cleanTopMidi = 64,
            strainedAtMidi = null,
            clipPitchTrace = emptyList(),
            timestampEpochMs = 1L,
        )

        val stateWithNan = BenchmarkUiState(
            mode = BenchmarkMode.WEEKLY_CHECK,
            hasMicPermission = true,
            isLoaded = true,
            checkState = BenchmarkCheckState(
                stage = BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP,
                currentTargetMidi = null,
            ),
            latestFrame = nanFrame,
            pitchTrace = listOf(nanFrame, infFrame),
            latestSavedSummary = corruptedSummary,
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    com.voicecoach.app.ui.theme.VoiceCoachTheme {
                        BenchmarkScreen(
                            uiState = stateWithNan,
                            onRequestMicPermission = {},
                            onSelectMode = {},
                            onStartRangeCalibration = {},
                            onLockLowNote = {},
                            onLockHighNoteAndSave = {},
                            onStartWeeklyBenchmark = {},
                            onAdvancePromptNote = {},
                            onAdvanceWeeklyStage = {},
                            onCancelActiveWork = {},
                            onScreenStopOrLeave = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("pitch_ribbon_canvas")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("benchmark_live_readout")
                .performScrollTo()
                .assertTextContains("Listening for clear vocal tone...", substring = true)

            // Also render BenchmarkSummaryCard with NaN summary fields -> zero IllegalArgumentException or "NaN" text.
            scenario.onActivity { activity ->
                activity.setContent {
                    com.voicecoach.app.ui.theme.VoiceCoachTheme {
                        BenchmarkScreen(
                            uiState = stateWithNan.copy(
                                checkState = BenchmarkCheckState(
                                    stage = BenchmarkStage.COMPLETED,
                                    summary = corruptedSummary,
                                ),
                            ),
                            onRequestMicPermission = {},
                            onSelectMode = {},
                            onStartRangeCalibration = {},
                            onLockLowNote = {},
                            onLockHighNoteAndSave = {},
                            onStartWeeklyBenchmark = {},
                            onAdvancePromptNote = {},
                            onAdvanceWeeklyStage = {},
                            onCancelActiveWork = {},
                            onScreenStopOrLeave = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("benchmark_summary_card")
                .performScrollTo()
                .assertIsDisplayed()
        }
    }
}
