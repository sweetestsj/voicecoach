package com.voicecoach.app.ui

import androidx.lifecycle.viewModelScope
import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.ThemeMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        try {
            val firstWriteEntered = CountDownLatch(1)
            val allowFirstWriteFinish = CountDownLatch(1)
            val writeAttempt = AtomicInteger(0)
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? = backingStore.get()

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
                }
            }

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioTracker)
            awaitInitialLoadAndIdle(viewModel, ioTracker, mainTracker)

            // Toggle #1 (DARK -> LIGHT) stalls inside writeThemeKey("light").
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

            // Toggle #2 (LIGHT -> DARK) queues onto 2nd IO thread while write #1 is stalled.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)

            // Release stalled write #1; mutex ensures write #2 runs after write #1 finishes.
            allowFirstWriteFinish.countDown()
            awaitAllViewModelWork(viewModel, ioTracker, mainTracker)

            assertEquals(2, writeAttempt.get())
            assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)
            assertEquals("dark", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    @Test
    fun reloadPersistedThemeRacingInFlightWritePreservesNewerUiAndStorageState() {
        val mainDelegate = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ioDelegate = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val mainTracker = TrackingCoroutineDispatcher(mainDelegate)
        val ioTracker = TrackingCoroutineDispatcher(ioDelegate)
        Dispatchers.setMain(mainTracker)

        try {
            val firstWriteEntered = CountDownLatch(1)
            val allowFirstWriteCommit = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? {
                    readCount.incrementAndGet()
                    return backingStore.get()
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

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioTracker)
            awaitInitialLoadAndIdle(viewModel, ioTracker, mainTracker)

            // Start write ("light") and stall before backingStore.set("light") executes.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

            // Concurrently trigger reloadPersistedTheme() on the 2-thread IO pool.
            viewModel.reloadPersistedTheme()

            // Release write commit; serialized storage guarantees reload waits and reads "light".
            allowFirstWriteCommit.countDown()
            awaitAllViewModelWork(viewModel, ioTracker, mainTracker)

            assertEquals(2, readCount.get())
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertEquals("light", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    @Test
    fun toggleThemeDuringInFlightReloadWinsOverStaleReadAndPersists() {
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
            val backingStore = AtomicReference<String?>("dark")

            val store = object : ThemePreferenceStore {
                override fun readThemeKey(): String? {
                    val call = readCount.incrementAndGet()
                    if (call == 1) {
                        return backingStore.get()
                    }
                    secondReadEntered.countDown()
                    assertTrue(
                        "Timed out waiting to release stalled reload read",
                        allowSecondReadReturn.await(5, TimeUnit.SECONDS),
                    )
                    return backingStore.get()
                }

                override fun writeThemeKey(key: String) {
                    writeCount.incrementAndGet()
                    backingStore.set(key)
                }
            }

            val viewModel = AppShellViewModel(themeStore = store, ioDispatcher = ioTracker)
            awaitInitialLoadAndIdle(viewModel, ioTracker, mainTracker)

            // Start reload and pause inside readThemeKey() while it holds storageMutex.
            viewModel.reloadPersistedTheme()
            assertTrue(secondReadEntered.await(5, TimeUnit.SECONDS))

            // User toggles DARK -> LIGHT while reload is still in flight.
            viewModel.toggleTheme()
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)

            // Let stale reload return "dark", then wait for reload completion & pending write ("light").
            allowSecondReadReturn.countDown()
            awaitAllViewModelWork(viewModel, ioTracker, mainTracker)

            assertEquals(2, readCount.get())
            assertEquals(1, writeCount.get())
            assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
            assertEquals("light", backingStore.get())
        } finally {
            Dispatchers.resetMain()
            ioDelegate.close()
            mainDelegate.close()
        }
    }

    private fun awaitInitialLoadAndIdle(
        viewModel: AppShellViewModel,
        ioTracker: TrackingCoroutineDispatcher,
        mainTracker: TrackingCoroutineDispatcher,
    ) {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.isSettingsLoaded }
            }
        }
        awaitAllViewModelWork(viewModel, ioTracker, mainTracker)
        assertTrue(viewModel.uiState.value.isSettingsLoaded)
    }

    private fun awaitAllViewModelWork(
        viewModel: AppShellViewModel,
        ioTracker: TrackingCoroutineDispatcher,
        mainTracker: TrackingCoroutineDispatcher,
    ) {
        runBlocking {
            withTimeout(5_000) {
                viewModel.viewModelScope.coroutineContext.job.children.toList().joinAll()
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
