package com.voicecoach.app.ui.drive

import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.MainActivity
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveMediaSessionService
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.DrivePreferenceStore
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesDrivePreferenceStore
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.state.DriveSessionStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DriveModeScreenAndViewModelTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: VoiceCoachApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(SharedPreferencesThemePreferenceStore.PREFS_NAME, 0)
            .edit().clear().commit()
        app.getSharedPreferences(SharedPreferencesDrivePreferenceStore.PREFS_NAME, 0)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        app.setContainerForTesting(null)
        Dispatchers.resetMain()
    }

    @Test
    fun driveScreenRendersGiantControlsNavigatesDrillsAndAppliesNextDayRecoveryAfterCheckIn() {
        val driveStore = SharedPreferencesDrivePreferenceStore(app)
        val coordinator = buildPausableTestCoordinator()
        app.setContainerForTesting(
            AppContainer(
                themeStore = SharedPreferencesThemePreferenceStore(app),
                ioDispatcher = UnconfinedTestDispatcher(),
                driveStore = driveStore,
                driveCoordinatorOverride = coordinator,
            ),
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Initial idle state shows default E4 top note and >= 64dp Start button.
            composeRule.onNodeWithTag("drive_target_note").assertTextEquals("E4")
            composeRule.onNodeWithTag("drive_recovery_badge").assertDoesNotExist()
            composeRule.onNodeWithTag("drive_primary_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(64.dp)

            // Start Drive Routine -> step 0 (INTRO) and launches DriveMediaSessionService.
            composeRule.onNodeWithTag("drive_primary_button").performClick()
            val startedIntent = shadowOf(app).nextStartedService
            assertNotNull(startedIntent)
            assertEquals(DriveMediaSessionService.ACTION_START_DRIVE_FOREGROUND, startedIntent.action)

            composeRule.onNodeWithTag("drive_target_note").assertTextEquals("INTRO")
            composeRule.onNodeWithTag("drive_progress_bar").assertIsDisplayed()

            // Oversized Next / Prev / Pause / Resume controls.
            composeRule.onNodeWithTag("drive_next_button")
                .performScrollTo()
                .assertHeightIsAtLeast(64.dp)
                .performClick()
            composeRule.onNodeWithTag("drive_step_counter")
                .performScrollTo()
                .assertTextEquals("Step 2 of ${coordinator.state.value.totalSteps}")

            composeRule.onNodeWithTag("drive_prev_button")
                .performScrollTo()
                .assertHeightIsAtLeast(64.dp)
                .performClick()
            composeRule.onNodeWithTag("drive_step_counter")
                .performScrollTo()
                .assertTextEquals("Step 1 of ${coordinator.state.value.totalSteps}")

            composeRule.onNodeWithTag("drive_next_button")
                .performScrollTo()
                .performClick()
            composeRule.onNodeWithTag("drive_step_counter")
                .performScrollTo()
                .assertTextEquals("Step 2 of ${coordinator.state.value.totalSteps}")

            composeRule.onNodeWithTag("drive_primary_button")
                .performScrollTo()
                .performClick() // Pause
            assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
            composeRule.onNodeWithTag("drive_primary_button")
                .performScrollTo()
                .performClick() // Resume
            assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)

            // Keep Screen On toggle sets FLAG_KEEP_SCREEN_ON on window and clears on tab leave / toggle off.
            composeRule.onNodeWithTag("drive_keep_screen_on")
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("drive_keep_screen_on").assertIsOn()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertTrue((flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }

            // Switching tabs disposes DriveModeScreen and clears FLAG_KEEP_SCREEN_ON.
            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertFalse((flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }
            composeRule.onNodeWithTag("tab_drive").performClick()
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertTrue((flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }
            composeRule.onNodeWithTag("drive_keep_screen_on")
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("drive_keep_screen_on").assertIsOff()
            scenario.onActivity { activity ->
                val flags = activity.window.attributes.flags
                assertFalse((flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }

            // End session -> Post-Drive 1-Tap Check-In appears with >= 64dp buttons.
            composeRule.onNodeWithTag("drive_end_button")
                .performScrollTo()
                .performClick()
            composeRule.onNodeWithTag("drive_checkin_card").assertIsDisplayed()
            composeRule.onNodeWithTag("checkin_slight_tension")
                .performScrollTo()
                .assertHeightIsAtLeast(64.dp)
                .performClick()

            composeRule.onNodeWithTag("checkin_slight_tension")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "selected"))
            assertEquals(VoiceFeel.SLIGHT_TENSION.storageKey, driveStore.readLastVoiceFeelKey())

            // Recovery badge and 2-semitone top-note trim (E4 -> D4) apply immediately!
            composeRule.onNodeWithTag("drive_recovery_badge")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithTag("drive_primary_button")
                .performScrollTo()
                .performClick()
            assertTrue(coordinator.state.value.routine?.isSovtRecoveryMode == true)
            assertEquals(62, coordinator.state.value.routine?.effectiveRange?.highMidi) // D4
        }
        coordinator.release()
    }

    @Test
    fun driveViewModelResolvesPriorVoiceFeelFailsClosedAndIgnoresDuplicateOrPrematureCheckIns() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)

            val coordinator = buildPausableTestCoordinator()
            val store = object : DrivePreferenceStore {
                var writes = 0
                override fun readLastVoiceFeelKey(): String? = "tired"
                override fun writeLastVoiceFeelKey(key: String) {
                    writes += 1
                }
            }
            val vm = DriveViewModel(coordinator, store, ioDispatcher = testDispatcher)
            assertFalse(vm.uiState.value.isLoaded)

            advanceUntilIdle()
            assertTrue(vm.uiState.value.isLoaded)
            assertEquals(VoiceFeel.TIRED, vm.uiState.value.lastVoiceFeel)
            assertTrue(vm.uiState.value.isSovtRecoveryMode)
            assertEquals("D4", vm.uiState.value.activeEffectiveTopNote)

            // Premature check-in while IDLE is ignored without persisting.
            vm.submitVoiceFeel(VoiceFeel.FELT_FREE)
            advanceUntilIdle()
            assertEquals(0, store.writes)
            assertEquals(VoiceFeel.TIRED, vm.uiState.value.lastVoiceFeel)

            // Corrupted storage fails closed to default range (null VoiceFeel, E4 top note).
            val corruptedStore = object : DrivePreferenceStore {
                override fun readLastVoiceFeelKey(): String? = error("corrupted disk")
                override fun writeLastVoiceFeelKey(key: String) = Unit
            }
            val vmCorrupted = DriveViewModel(coordinator, corruptedStore, ioDispatcher = testDispatcher)
            advanceUntilIdle()
            assertTrue(vmCorrupted.uiState.value.isLoaded)
            assertNull(vmCorrupted.uiState.value.lastVoiceFeel)
            assertFalse(vmCorrupted.uiState.value.isSovtRecoveryMode)
            assertEquals("E4", vmCorrupted.uiState.value.activeEffectiveTopNote)

            coordinator.release()
        }

    @Test
    fun slowDriveStoreHoldsAntiFlashBackdropAndPreventsSafetyTrimBypassBeforeLoad() {
        val ioExecutor = Executors.newFixedThreadPool(2)
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val coordinator = buildPausableTestCoordinator()
        val themeReadDone = CountDownLatch(1)
        val allowDriveRead = CountDownLatch(1)

        val fastThemeStore = object : com.voicecoach.app.data.ThemePreferenceStore {
            override fun readThemeKey(): String {
                themeReadDone.countDown()
                return "dark"
            }

            override fun writeThemeKey(key: String) = Unit
        }
        val slowTiredDriveStore = object : DrivePreferenceStore {
            override fun readLastVoiceFeelKey(): String {
                assertTrue(allowDriveRead.await(5, TimeUnit.SECONDS))
                return VoiceFeel.TIRED.storageKey
            }

            override fun writeLastVoiceFeelKey(key: String) = Unit
        }

        // Programmatic startSession() before DrivePreferenceStore loads must be ignored (no E4 bypass).
        val guardVm = DriveViewModel(coordinator, slowTiredDriveStore, ioDispatcher = ioDispatcher)
        assertFalse(guardVm.uiState.value.isLoaded)
        guardVm.startSession()
        assertEquals(DriveSessionStatus.IDLE, coordinator.state.value.status)

        app.setContainerForTesting(
            AppContainer(
                themeStore = fastThemeStore,
                ioDispatcher = ioDispatcher,
                driveStore = slowTiredDriveStore,
                driveCoordinatorOverride = coordinator,
            ),
        )

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(themeReadDone.await(5, TimeUnit.SECONDS))
                composeRule.waitForIdle()

                // Theme resolved immediately, yet anti-flash backdrop stays up while DrivePreferenceStore loads,
                // preventing an unadapted E4 flash before D4 recovery resolves.
                composeRule.onNodeWithTag("startup_loading_backdrop").assertIsDisplayed()
                composeRule.onNodeWithTag("drive_target_note").assertDoesNotExist()

                allowDriveRead.countDown()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runCatching {
                        composeRule.onNodeWithTag("drive_recovery_badge").assertIsDisplayed()
                        true
                    }.getOrDefault(false)
                }

                composeRule.onNodeWithTag("drive_target_note").assertTextEquals("D4")
                composeRule.onNodeWithTag("drive_primary_button").performClick()
                assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)
                assertTrue(coordinator.state.value.routine?.isSovtRecoveryMode == true)
                assertEquals(62, coordinator.state.value.routine?.effectiveRange?.highMidi) // D4
            }
        } finally {
            allowDriveRead.countDown()
            coordinator.release()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun checkInWriteRaceAndReloadRacePreserveLatestVoiceFeelUnderMutexAndGenGuard() {
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        val coordinator = buildPausableTestCoordinator()
        try {
            val secondReadEntered = CountDownLatch(1)
            val allowSecondReadReturn = CountDownLatch(1)
            val firstWriteEntered = CountDownLatch(1)
            val allowFirstWriteFinish = CountDownLatch(1)
            val twoWritesCommitted = CountDownLatch(2)
            val readCount = AtomicInteger(0)
            val writeCount = AtomicInteger(0)
            val backingStore = AtomicReference<String?>(null)

            val store = object : DrivePreferenceStore {
                override fun readLastVoiceFeelKey(): String? {
                    val call = readCount.incrementAndGet()
                    if (call == 2) {
                        secondReadEntered.countDown()
                        assertTrue(allowSecondReadReturn.await(5, TimeUnit.SECONDS))
                    }
                    return backingStore.get()
                }

                override fun writeLastVoiceFeelKey(key: String) {
                    val call = writeCount.incrementAndGet()
                    if (call == 1) {
                        firstWriteEntered.countDown()
                        assertTrue(allowFirstWriteFinish.await(5, TimeUnit.SECONDS))
                    }
                    backingStore.set(key)
                    twoWritesCommitted.countDown()
                }
            }

            val vm = DriveViewModel(coordinator, store, ioDispatcher = ioTracker)
            awaitDriveLoaded(vm, ioTracker, mainTracker)

            vm.startSession()
            vm.endSession()

            // Race 1: Reload stalls while reading stale null; user submits TIRED concurrently.
            vm.reloadDrivePreferences()
            assertTrue(secondReadEntered.await(5, TimeUnit.SECONDS))
            vm.submitVoiceFeel(VoiceFeel.TIRED)
            assertEquals(VoiceFeel.TIRED, vm.uiState.value.lastVoiceFeel)

            allowSecondReadReturn.countDown()
            assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

            // Race 2: While write #1 ("tired") is stalled inside writeLastVoiceFeelKey, user changes
            // selection to FELT_FREE, queuing onto 2nd IO thread.
            vm.submitVoiceFeel(VoiceFeel.FELT_FREE)
            assertEquals(VoiceFeel.FELT_FREE, vm.uiState.value.lastVoiceFeel)
            allowFirstWriteFinish.countDown()

            assertTrue(twoWritesCommitted.await(5, TimeUnit.SECONDS))
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()
            assertEquals(VoiceFeel.FELT_FREE, vm.uiState.value.lastVoiceFeel)
            assertEquals(VoiceFeel.FELT_FREE.storageKey, backingStore.get())
            assertEquals(2, writeCount.get())

            // Duplicate tap on already-selected FELT_FREE is idempotent (no extra write).
            vm.submitVoiceFeel(VoiceFeel.FELT_FREE)
            ioTracker.awaitIdle()
            mainTracker.awaitIdle()
            assertEquals(2, writeCount.get())
        } finally {
            coordinator.release()
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    private fun awaitDriveLoaded(
        vm: DriveViewModel,
        ioTracker: TrackingCoroutineDispatcher,
        mainTracker: TrackingCoroutineDispatcher,
    ) {
        runBlocking {
            withTimeout(5_000) {
                vm.uiState.first { it.isLoaded }
            }
        }
        ioTracker.awaitIdle()
        mainTracker.awaitIdle()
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

    private fun buildPausableTestCoordinator(): DriveRoutinePlaybackCoordinator {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val neverEndingPcm = object : PcmAudioPlayer {
            override val sampleRateHz: Int = 8_000
            override fun setVolume(volume: Float) = Unit
            override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
                CompletableDeferred<Unit>().await()
            }

            override fun stopImmediately() = Unit
            override fun release() = Unit
        }
        val neverEndingTts = object : CoachTtsSpeaker {
            override fun setVolume(volume: Float) = Unit
            override suspend fun speak(text: String, fallbackDurationMs: Long) {
                CompletableDeferred<Unit>().await()
            }

            override fun stopImmediately() = Unit
            override fun release() = Unit
        }
        return DriveRoutinePlaybackCoordinator(
            pcmPlayer = neverEndingPcm,
            ttsSpeaker = neverEndingTts,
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
