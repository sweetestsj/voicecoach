package com.voicecoach.app.ui

import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
