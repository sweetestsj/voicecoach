package com.voicecoach.core.state

import org.junit.Assert.assertEquals
import org.junit.Test

class AppShellModelsTest {
    @Test
    fun appTabFromRouteNormalizesAndFailsClosedToDrive() {
        assertEquals(AppTab.DRIVE, AppTab.fromRoute("drive"))
        assertEquals(AppTab.BENCHMARK, AppTab.fromRoute("  Benchmark "))
        assertEquals(AppTab.PROGRESS, AppTab.fromRoute("PROGRESS"))
        assertEquals(AppTab.DRIVE, AppTab.fromRoute(null))
        assertEquals(AppTab.DRIVE, AppTab.fromRoute(""))
        assertEquals(AppTab.DRIVE, AppTab.fromRoute("unknown_tab"))
    }

    @Test
    fun themeModeFromStorageKeyNormalizesAndFailsClosedToDark() {
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageKey("dark"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorageKey("  LIGHT "))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageKey(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageKey(""))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageKey("amoled"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorageKey("{\"bad\":true}"))
    }

    @Test
    fun themeModeToggledFlipsBetweenDarkAndLight() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.DARK.toggled())
        assertEquals(ThemeMode.DARK, ThemeMode.LIGHT.toggled())
    }
}
