package com.voicecoach.core.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure Kotlin/JVM state machine governing the top-level VoiceCoach navigation shell,
 * glare-free theme preference, and anti-flash startup readiness.
 *
 * All async settings loads and cache-hit fast paths are guarded by [MonotonicGeneration]
 * so stale completions can never overwrite newer user or reload actions.
 */
class AppShellStateMachine(
    initialTab: AppTab = AppTab.DRIVE,
    initialThemeMode: ThemeMode = ThemeMode.DARK,
    initialSettingsLoaded: Boolean = false,
) {
    private val stateRevision = MonotonicGeneration(0L)
    private val settingsLoadGeneration = MonotonicGeneration(0L)

    private val _state = MutableStateFlow(
        AppShellState(
            selectedTab = initialTab,
            themeMode = initialThemeMode,
            isSettingsLoaded = initialSettingsLoaded,
            generation = 0L,
        ),
    )
    val state: StateFlow<AppShellState> = _state.asStateFlow()

    val current: AppShellState
        get() = _state.value

    /**
     * Begins an async or cached settings load and returns its monotonic generation token.
     */
    @Synchronized
    fun beginSettingsLoad(): Long = settingsLoadGeneration.next()

    /**
     * Completes a settings load using [token] and a raw persisted storage key.
     * Fails closed to [ThemeMode.DARK] on invalid keys and ignores stale tokens.
     *
     * @return true if state transitioned, false if stale or already identical.
     */
    @Synchronized
    fun completeSettingsLoadFromKey(token: Long, rawThemeKey: String?): Boolean {
        return completeSettingsLoad(token, ThemeMode.fromStorageKey(rawThemeKey))
    }

    /**
     * Completes a settings load using [token] and a resolved [ThemeMode].
     *
     * @return true if state transitioned, false if [token] is stale or state is unchanged.
     */
    @Synchronized
    fun completeSettingsLoad(token: Long, loadedThemeMode: ThemeMode): Boolean {
        if (!settingsLoadGeneration.isCurrent(token)) {
            return false
        }
        // Consume token so duplicate completion of the same load cannot re-apply.
        settingsLoadGeneration.next()

        val prev = _state.value
        if (prev.isSettingsLoaded && prev.themeMode == loadedThemeMode) {
            return false
        }
        _state.value = prev.copy(
            themeMode = loadedThemeMode,
            isSettingsLoaded = true,
            generation = stateRevision.next(),
        )
        return true
    }

    /**
     * Selects [tab] idempotently. Returns true only when the active tab changed.
     */
    @Synchronized
    fun selectTab(tab: AppTab): Boolean {
        val prev = _state.value
        if (prev.selectedTab == tab) {
            return false
        }
        _state.value = prev.copy(
            selectedTab = tab,
            generation = stateRevision.next(),
        )
        return true
    }

    /**
     * Sets [mode] idempotently and invalidates any older in-flight settings load.
     *
     * @return true if theme or readiness changed, false if already settled on [mode].
     */
    @Synchronized
    fun setTheme(mode: ThemeMode): Boolean {
        settingsLoadGeneration.next()
        val prev = _state.value
        if (prev.isSettingsLoaded && prev.themeMode == mode) {
            return false
        }
        _state.value = prev.copy(
            themeMode = mode,
            isSettingsLoaded = true,
            generation = stateRevision.next(),
        )
        return true
    }

    /**
     * Toggles between [ThemeMode.DARK] and [ThemeMode.LIGHT] and returns the updated [AppShellState].
     */
    @Synchronized
    fun toggleTheme(): AppShellState {
        val next = _state.value.themeMode.toggled()
        setTheme(next)
        return _state.value
    }
}
