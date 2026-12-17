package com.voicecoach.app.ui

import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.MainActivity
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.SharedPreferencesThemePreferenceStore
import com.voicecoach.core.state.ThemeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class VoiceCoachShellRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: VoiceCoachApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)
        app.getSharedPreferences(SharedPreferencesThemePreferenceStore.PREFS_NAME, 0)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        app.setContainerForTesting(null)
    }

    @Test
    fun mainActivityLaunchesWithDefaultDriveTabAndNavigatesAllThreeTabs() {
        val store = SharedPreferencesThemePreferenceStore(app)
        app.setContainerForTesting(AppContainer(store, UnconfinedTestDispatcher()))

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("app_title").assertIsDisplayed()
            composeRule.onNodeWithTag("tab_drive").assertIsSelected()
            composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_toggle")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, ThemeMode.DARK.storageKey))

            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.onNodeWithTag("tab_benchmark").assertIsSelected()
            composeRule.onNodeWithTag("screen_benchmark").assertIsDisplayed()

            composeRule.onNodeWithTag("tab_progress").performClick()
            composeRule.onNodeWithTag("tab_progress").assertIsSelected()
            composeRule.onNodeWithTag("screen_progress").assertIsDisplayed()

            composeRule.onNodeWithTag("tab_drive").performClick()
            composeRule.onNodeWithTag("tab_drive").assertIsSelected()
            composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
        }
    }

    @Test
    fun themeToggleSwitchesDarkToWarmLightPersistsAndHonorsReducedMotion() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0.0f)
        val store = SharedPreferencesThemePreferenceStore(app)
        app.setContainerForTesting(AppContainer(store, UnconfinedTestDispatcher()))

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("tab_benchmark").performClick()
            composeRule.onNodeWithText("Dark · Reduced Motion")
                .performScrollTo()
                .assertIsDisplayed()

            composeRule.onNodeWithTag("theme_toggle").performClick()
            composeRule.onNodeWithTag("theme_toggle")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, ThemeMode.LIGHT.storageKey))
            composeRule.onNodeWithText("Warm Light · Reduced Motion")
                .performScrollTo()
                .assertIsDisplayed()
            assertEquals("light", store.readThemeKey())

            composeRule.onNodeWithTag("theme_toggle").performClick()
            composeRule.onNodeWithTag("theme_toggle")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, ThemeMode.DARK.storageKey))
            assertEquals("dark", store.readThemeKey())
        }
    }

    @Test
    fun productionContainerResolvesPersistedLightThemeOnRealDispatchers() {
        app.getSharedPreferences(SharedPreferencesThemePreferenceStore.PREFS_NAME, 0)
            .edit()
            .putString(SharedPreferencesThemePreferenceStore.KEY_THEME_MODE, "light")
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            composeRule.onNodeWithTag("theme_toggle")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, ThemeMode.LIGHT.storageKey))
        }
    }

    @Test
    fun antiFlashHoldsBackdropUntilAsyncStoreResolvesThenRendersLight() {
        val ioDispatcher = StandardTestDispatcher()
        val store = SharedPreferencesThemePreferenceStore(app)
        store.writeThemeKey("light")
        app.setContainerForTesting(AppContainer(store, ioDispatcher))

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithTag("startup_loading_backdrop").assertIsDisplayed()
            composeRule.onNodeWithTag("tab_drive").assertDoesNotExist()

            ioDispatcher.scheduler.advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("screen_drive").assertIsDisplayed()
            composeRule.onNodeWithTag("theme_toggle")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, ThemeMode.LIGHT.storageKey))
        }
    }
}
