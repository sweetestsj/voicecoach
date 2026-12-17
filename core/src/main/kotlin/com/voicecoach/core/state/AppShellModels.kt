package com.voicecoach.core.state

/**
 * Top-level navigation destinations in VoiceCoach.
 *
 * [DRIVE] is the daily default eyes-free audio-out mode (zero microphone access).
 */
enum class AppTab(
    val route: String,
    val label: String,
) {
    DRIVE(route = "drive", label = "Drive"),
    BENCHMARK(route = "benchmark", label = "Benchmark"),
    PROGRESS(route = "progress", label = "Progress"),
    ;

    companion object {
        /**
         * Parses a persisted or deep-link route, failing closed to [DRIVE].
         */
        fun fromRoute(route: String?): AppTab {
            val normalized = route?.trim()?.lowercase() ?: return DRIVE
            return entries.firstOrNull { it.route == normalized } ?: DRIVE
        }
    }
}

/**
 * Supported glare-free visual themes. [DARK] is always the default for car/night safety.
 */
enum class ThemeMode(val storageKey: String) {
    DARK(storageKey = "dark"),
    LIGHT(storageKey = "light"),
    ;

    fun toggled(): ThemeMode = when (this) {
        DARK -> LIGHT
        LIGHT -> DARK
    }

    companion object {
        /**
         * Parses a stored theme key, failing closed to [DARK] on null, blank, or unknown values.
         */
        fun fromStorageKey(key: String?): ThemeMode {
            val normalized = key?.trim()?.lowercase() ?: return DARK
            return entries.firstOrNull { it.storageKey == normalized } ?: DARK
        }
    }
}

/**
 * Immutable UI shell state snapshot.
 *
 * @property selectedTab Currently active top-level destination.
 * @property themeMode Active theme ([ThemeMode.DARK] default).
 * @property isSettingsLoaded True once initial persisted settings have resolved (anti-flash gate).
 * @property generation Monotonic state revision counter incremented only on actual mutations.
 */
data class AppShellState(
    val selectedTab: AppTab = AppTab.DRIVE,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val isSettingsLoaded: Boolean = false,
    val generation: Long = 0L,
)
