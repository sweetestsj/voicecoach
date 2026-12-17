package com.voicecoach.app.ui.benchmark

import android.Manifest
import android.provider.Settings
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
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.synth.WarmPianoSynth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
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
}
