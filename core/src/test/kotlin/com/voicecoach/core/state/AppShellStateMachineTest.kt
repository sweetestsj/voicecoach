package com.voicecoach.core.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellStateMachineTest {
    @Test
    fun initialStateDefaultsToDriveDarkAndNotLoaded() {
        val machine = AppShellStateMachine()
        assertEquals(AppTab.DRIVE, machine.current.selectedTab)
        assertEquals(ThemeMode.DARK, machine.current.themeMode)
        assertFalse(machine.current.isSettingsLoaded)
        assertEquals(0L, machine.current.generation)
    }

    @Test
    fun settingsLoadMarksReadyAndAppliesPersistedTheme() {
        val machine = AppShellStateMachine()
        val token = machine.beginSettingsLoad()

        assertTrue(machine.completeSettingsLoadFromKey(token, "light"))
        assertTrue(machine.current.isSettingsLoaded)
        assertEquals(ThemeMode.LIGHT, machine.current.themeMode)
        assertEquals(1L, machine.current.generation)
    }

    @Test
    fun staleSettingsLoadIsRejectedWhenSupersededByNewerLoad() {
        val machine = AppShellStateMachine()
        val staleToken = machine.beginSettingsLoad()
        val newerToken = machine.beginSettingsLoad()

        assertFalse(machine.completeSettingsLoad(staleToken, ThemeMode.LIGHT))
        assertFalse(machine.current.isSettingsLoaded)
        assertEquals(ThemeMode.DARK, machine.current.themeMode)
        assertEquals(0L, machine.current.generation)

        assertTrue(machine.completeSettingsLoad(newerToken, ThemeMode.DARK))
        assertTrue(machine.current.isSettingsLoaded)
        assertEquals(ThemeMode.DARK, machine.current.themeMode)
        assertEquals(1L, machine.current.generation)

        // Replaying an already-consumed token must be ignored.
        assertFalse(machine.completeSettingsLoad(newerToken, ThemeMode.LIGHT))
        assertEquals(ThemeMode.DARK, machine.current.themeMode)
        assertEquals(1L, machine.current.generation)
    }

    @Test
    fun userThemeToggleSupersedesPendingDiskLoad() {
        val machine = AppShellStateMachine()
        val pendingLoadToken = machine.beginSettingsLoad()

        val toggled = machine.toggleTheme()
        assertEquals(ThemeMode.LIGHT, toggled.themeMode)
        assertTrue(machine.current.isSettingsLoaded)
        assertEquals(ThemeMode.LIGHT, machine.current.themeMode)
        val genAfterToggle = machine.current.generation

        // Late disk read returning DARK must not overwrite user's LIGHT toggle.
        assertFalse(machine.completeSettingsLoad(pendingLoadToken, ThemeMode.DARK))
        assertEquals(ThemeMode.LIGHT, machine.current.themeMode)
        assertEquals(genAfterToggle, machine.current.generation)
    }

    @Test
    fun tabSelectionAndThemeSetAreIdempotent() {
        val machine = AppShellStateMachine(initialSettingsLoaded = true)
        assertFalse(machine.selectTab(AppTab.DRIVE))
        assertEquals(0L, machine.current.generation)

        assertTrue(machine.selectTab(AppTab.BENCHMARK))
        assertEquals(AppTab.BENCHMARK, machine.current.selectedTab)
        assertEquals(1L, machine.current.generation)

        // Selecting BENCHMARK again is a no-op.
        assertFalse(machine.selectTab(AppTab.BENCHMARK))
        assertEquals(1L, machine.current.generation)

        // Setting DARK when already settled on DARK is a no-op.
        assertFalse(machine.setTheme(ThemeMode.DARK))
        assertEquals(1L, machine.current.generation)

        assertTrue(machine.setTheme(ThemeMode.LIGHT))
        assertEquals(ThemeMode.LIGHT, machine.current.themeMode)
        assertEquals(2L, machine.current.generation)
    }

    @Test
    fun invalidPersistedKeyFailsClosedToDarkWithoutThrowing() {
        val machine = AppShellStateMachine()
        val token = machine.beginSettingsLoad()

        assertTrue(machine.completeSettingsLoadFromKey(token, "corrupted-value"))
        assertTrue(machine.current.isSettingsLoaded)
        assertEquals(ThemeMode.DARK, machine.current.themeMode)
    }
}
