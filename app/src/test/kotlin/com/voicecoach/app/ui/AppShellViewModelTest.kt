package com.voicecoach.app.ui

import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.ThemeMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppShellViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun antiFlashHoldsNotLoadedUntilStorageResolvesThenAppliesLightTheme() = runTest(testDispatcher) {
        val store = FakeThemePreferenceStore(storedKey = "light")
        val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = testDispatcher)

        // Before coroutine resolves, shell stays gated (anti-flash) with safe DARK default.
        assertFalse(viewModel.uiState.value.isSettingsLoaded)
        assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)
        assertEquals(AppTab.DRIVE, viewModel.uiState.value.selectedTab)

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSettingsLoaded)
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
    }

    @Test
    fun corruptedStorageValueFailsClosedToDarkTheme() = runTest(testDispatcher) {
        val store = FakeThemePreferenceStore(storedKey = "invalid-garbage", throwOnRead = true)
        val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = testDispatcher)

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSettingsLoaded)
        assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)
    }

    @Test
    fun userToggleBeforeAsyncLoadFinishesSupersedesDiskRead() = runTest(testDispatcher) {
        val store = FakeThemePreferenceStore(storedKey = "dark")
        val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = testDispatcher)

        // User toggles to LIGHT before initial disk read returns DARK.
        viewModel.toggleTheme()
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
        assertTrue(viewModel.uiState.value.isSettingsLoaded)

        advanceUntilIdle()

        // Stale disk read ("dark") must NOT overwrite user's newer LIGHT selection.
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
        assertEquals("light", store.storedKey)
    }

    @Test
    fun selectTabAndThemeUpdatesAreIdempotentAndPersistThemeChanges() = runTest(testDispatcher) {
        val store = FakeThemePreferenceStore(storedKey = "dark")
        val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = testDispatcher)
        advanceUntilIdle()

        val initialGen = viewModel.uiState.value.generation
        viewModel.selectTab(AppTab.DRIVE)
        assertEquals(initialGen, viewModel.uiState.value.generation)

        viewModel.selectTab(AppTab.PROGRESS)
        assertEquals(AppTab.PROGRESS, viewModel.uiState.value.selectedTab)
        val genAfterTab = viewModel.uiState.value.generation
        assertTrue(genAfterTab > initialGen)

        viewModel.setTheme(ThemeMode.DARK)
        advanceUntilIdle()
        assertEquals(genAfterTab, viewModel.uiState.value.generation)
        assertEquals(0, store.writeCount)

        viewModel.toggleTheme()
        advanceUntilIdle()
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
        assertEquals("light", store.storedKey)
        assertEquals(1, store.writeCount)
    }

    @Test
    fun outOfOrderTwoThreadIoWriteRaceCommitsLatestThemeToStorage() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val ioExecutor = Executors.newFixedThreadPool(2)
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        try {
            val initialReadDone = CountDownLatch(1)
            val firstWriteEntered = CountDownLatch(1)
            val allowFirstWriteFinish = CountDownLatch(1)
            val secondWriteDone = CountDownLatch(1)
            val writeAttempt = AtomicInteger(0)
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? {
                    return backingStore.get().also { initialReadDone.countDown() }
                }

                override fun writeThemeKey(key: String) {
                    val call = writeAttempt.incrementAndGet()
                    if (call == 1) {
                        firstWriteEntered.countDown()
                        assertTrue(
                            "Timed out waiting to release stalled write #1",
                            allowFirstWriteFinish.await(5, TimeUnit.SECONDS),
                        )
                    }
                    backingStore.set(key)
                    if (call >= 2) {
                        secondWriteDone.countDown()
                    }
                }
            }

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioDispatcher)
            assertTrue(initialReadDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}
            assertTrue(viewModel.uiState.value.isSettingsLoaded)

            // Toggle #1 (DARK -> LIGHT) stalls inside writeThemeKey("light").
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

            // Toggle #2 (LIGHT -> DARK) queues onto 2nd IO thread while write #1 is stalled.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)

            // Release stalled write #1; mutex ensures write #2 runs after write #1 finishes.
            allowFirstWriteFinish.countDown()
            assertTrue(secondWriteDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}

            assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)
            assertEquals("dark", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDispatcher.close()
            mainDispatcher.close()
        }
    }

    @Test
    fun reloadPersistedThemeRacingInFlightWritePreservesNewerUiAndStorageState() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val ioExecutor = Executors.newFixedThreadPool(2)
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        try {
            val initialReadDone = CountDownLatch(1)
            val reloadReadDone = CountDownLatch(1)
            val firstWriteEntered = CountDownLatch(1)
            val allowFirstWriteCommit = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? {
                    val value = backingStore.get()
                    if (readCount.incrementAndGet() == 1) {
                        initialReadDone.countDown()
                    } else {
                        reloadReadDone.countDown()
                    }
                    return value
                }

                override fun writeThemeKey(key: String) {
                    firstWriteEntered.countDown()
                    assertTrue(
                        "Timed out waiting to commit in-flight write",
                        allowFirstWriteCommit.await(5, TimeUnit.SECONDS),
                    )
                    backingStore.set(key)
                }
            }

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioDispatcher)
            assertTrue(initialReadDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}
            assertTrue(viewModel.uiState.value.isSettingsLoaded)

            // Start write ("light") and stall before backingStore.set("light") executes.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

            // Concurrently trigger reloadPersistedTheme() on the 2-thread IO pool.
            viewModel.reloadPersistedTheme()

            // Release write commit; serialized storage guarantees reload waits and reads "light".
            allowFirstWriteCommit.countDown()
            assertTrue(reloadReadDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}

            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertEquals("light", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDispatcher.close()
            mainDispatcher.close()
        }
    }

    @Test
    fun toggleThemeDuringInFlightReloadWinsOverStaleReadAndPersists() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val ioExecutor = Executors.newFixedThreadPool(2)
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        try {
            val initialReadDone = CountDownLatch(1)
            val secondReadEntered = CountDownLatch(1)
            val allowSecondReadReturn = CountDownLatch(1)
            val writeDone = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? {
                    val call = readCount.incrementAndGet()
                    if (call == 1) {
                        return backingStore.get().also { initialReadDone.countDown() }
                    }
                    secondReadEntered.countDown()
                    assertTrue(
                        "Timed out waiting to release stalled reload read",
                        allowSecondReadReturn.await(5, TimeUnit.SECONDS),
                    )
                    return backingStore.get()
                }

                override fun writeThemeKey(key: String) {
                    backingStore.set(key)
                    writeDone.countDown()
                }
            }

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioDispatcher)
            assertTrue(initialReadDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}

            // Start reload and pause inside readThemeKey() while it holds storageMutex.
            viewModel.reloadPersistedTheme()
            assertTrue(secondReadEntered.await(5, TimeUnit.SECONDS))

            // User toggles DARK -> LIGHT while reload is still in flight.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)

            // Let stale reload return "dark", then wait for pending write ("light") to commit.
            allowSecondReadReturn.countDown()
            assertTrue(writeDone.await(5, TimeUnit.SECONDS))
            runBlocking(mainDispatcher) {}

            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertEquals("light", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDispatcher.close()
            mainDispatcher.close()
        }
    }

    private class FakeThemePreferenceStore(
        var storedKey: String? = null,
        private val throwOnRead: Boolean = false,
    ) : ThemePreferenceStore {
        var writeCount: Int = 0

        override fun readThemeKey(): String? {
            if (throwOnRead) error("simulated read error")
            return storedKey
        }

        override fun writeThemeKey(key: String) {
            writeCount += 1
            storedKey = key
        }
    }
}
