package com.voicecoach.app.ui.progress

import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.MainActivity
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.audio.ClipPlaybackState
import com.voicecoach.app.audio.VoiceTimeMachinePlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.app.data.db.RoomVoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachDatabase
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.state.BenchmarkSummary
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ProgressDashboardRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: VoiceCoachApplication
    private lateinit var db: VoiceCoachDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)
        app.getSharedPreferences(SharedPreferencesThemePreferenceStore.PREFS_NAME, 0).edit().clear().commit()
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
    fun progressDashboardRendersRoomDeltasWindowTabsTimeMachineAbButtonsAndTabLeaveStop() {
        val nowMs = System.currentTimeMillis()
        val dayMs = ProgressComparisonEngine.MILLIS_PER_DAY
        val repo = RoomVoiceCoachRepository(
            dao = db.voiceCoachDao(),
            themeStore = SharedPreferencesThemePreferenceStore(app),
            driveStore = InMemoryDrivePreferenceStore(),
            filesDir = app.filesDir,
            ioDispatcher = UnconfinedTestDispatcher(),
            clockEpochMs = { nowMs },
        )

        runBlocking {
            repo.saveCalibratedRange(VocalRange(45, 64))
            repo.recordBenchmark(
                summary = BenchmarkSummary(
                    avgPitchErrorCents = 28.0,
                    holdStabilityPercent = 71.0,
                    onsetScoopCents = 15.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 8.0,
                    hasFlatDrift = false,
                    cleanTopMidi = 64,
                    strainedAtMidi = 65,
                    clipPitchTrace = emptyList(),
                    timestampEpochMs = nowMs - 30L * dayMs,
                ),
                cleanLowMidi = 45,
                clipRelativePath = "voice_clips/clip_30d.m4a",
            )
            repo.recordBenchmark(
                summary = BenchmarkSummary(
                    avgPitchErrorCents = 15.0,
                    holdStabilityPercent = 88.0,
                    onsetScoopCents = 6.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 2.0,
                    hasFlatDrift = false,
                    cleanTopMidi = 67,
                    strainedAtMidi = 68,
                    clipPitchTrace = emptyList(),
                    timestampEpochMs = nowMs,
                ),
                cleanLowMidi = 45,
                clipRelativePath = "voice_clips/clip_today.m4a",
            )
            repo.recordDailySession(
                level = 2,
                effectiveRange = VocalRange(45, 64),
                completed = true,
                voiceFeel = VoiceFeel.FELT_FREE,
                wasSovtRecovery = false,
            )
        }

        var stoppedByLeave = false
        val fakePlayer = object : VoiceTimeMachinePlayer {
            private val _state = MutableStateFlow(ClipPlaybackState())
            override val state: StateFlow<ClipPlaybackState> = _state
            override suspend fun playClip(slot: ClipPlaybackSlot, relativePath: String?): Boolean {
                _state.value = ClipPlaybackState(slot, relativePath, isPlaying = true)
                return true
            }

            override suspend fun stop() {
                _state.value = ClipPlaybackState()
            }

            override fun stopImmediateNonBlocking() {
                if (_state.value.isPlaying) {
                    stoppedByLeave = true
                }
                _state.value = ClipPlaybackState()
            }

            override fun release() = Unit
        }

        app.setContainerForTesting(
            AppContainer(
                themeStore = SharedPreferencesThemePreferenceStore(app),
                ioDispatcher = UnconfinedTestDispatcher(),
                voiceCoachRepositoryOverride = repo,
                voiceTimeMachinePlayerFactory = { fakePlayer },
            ),
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("tab_progress").performClick()
            composeRule.onNodeWithTag("screen_progress").assertIsDisplayed()

            composeRule.onNodeWithTag("progress_pitch_delta")
                .performScrollTo()
                .assertTextContains("±28¢ → ±15¢", substring = true)
            composeRule.onNodeWithTag("progress_stability_delta")
                .performScrollTo()
                .assertTextContains("71% → 88%", substring = true)
            composeRule.onNodeWithTag("progress_range_delta")
                .performScrollTo()
                .assertTextContains("A2–E4 → A2–G4", substring = true)

            composeRule.onNodeWithTag("progress_window_90d").performScrollTo().performClick()
            composeRule.onNodeWithTag("progress_play_baseline_button")
                .performScrollTo()
                .assertTextContains("90 Days Ago", substring = true)

            composeRule.onNodeWithTag("progress_window_all").performScrollTo().performClick()
            composeRule.onNodeWithTag("progress_play_baseline_button")
                .performScrollTo()
                .assertTextContains("First Clip", substring = true)

            composeRule.onNodeWithTag("progress_window_30d").performScrollTo().performClick()
            composeRule.onNodeWithTag("progress_play_baseline_button")
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            composeRule.onNodeWithTag("progress_play_baseline_button")
                .assertTextContains("Stop 30 Days Ago", substring = true)

            composeRule.onNodeWithTag("progress_export_backup_button").performScrollTo().assertIsEnabled()
            composeRule.onNodeWithTag("progress_import_backup_button").performScrollTo().assertIsEnabled()

            // Leaving Progress tab stops Voice Time Machine clip immediately.
            composeRule.onNodeWithTag("tab_drive").performClick()
            composeRule.waitForIdle()
            assertTrue(stoppedByLeave)
        }
    }

    @Test
    fun antiFlashBackdropHoldsWhileRoomRepositoryLoadsAndEmptyStateDisablesAbButtons() {
        val ioExecutor = Executors.newSingleThreadExecutor()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val allowLoad = CountDownLatch(1)
        val slowThemeStore = object : com.voicecoach.app.data.ThemePreferenceStore {
            override fun readThemeKey(): String {
                assertTrue(allowLoad.await(5, TimeUnit.SECONDS))
                return "dark"
            }

            override fun writeThemeKey(key: String) = Unit
        }
        val repo = RoomVoiceCoachRepository(
            dao = db.voiceCoachDao(),
            themeStore = slowThemeStore,
            ioDispatcher = ioDispatcher,
        )

        app.setContainerForTesting(
            AppContainer(
                themeStore = slowThemeStore,
                ioDispatcher = ioDispatcher,
                voiceCoachRepositoryOverride = repo,
            ),
        )

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("startup_loading_backdrop").assertIsDisplayed()

                allowLoad.countDown()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithTag("tab_progress").assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }

                composeRule.onNodeWithTag("tab_progress").performClick()
                composeRule.onNodeWithTag("progress_play_baseline_button")
                    .performScrollTo()
                    .assertIsNotEnabled()
                composeRule.onNodeWithTag("progress_play_today_button")
                    .performScrollTo()
                    .assertIsNotEnabled()
            }
        } finally {
            allowLoad.countDown()
            ioExecutor.shutdownNow()
        }
    }
}
