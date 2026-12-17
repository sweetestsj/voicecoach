package com.voicecoach.core.music

import java.util.Locale

/**
 * Post-Drive 1-Tap Check-In rating controlling adaptive safety rules on the next session.
 */
enum class VoiceFeel(
    val storageKey: String,
    val label: String,
) {
    FELT_FREE(storageKey = "felt_free", label = "Felt Free"),
    SLIGHT_TENSION(storageKey = "slight_tension", label = "Slight Tension"),
    TIRED(storageKey = "tired", label = "Tired"),
    ;

    val requiresSafetyTrim: Boolean
        get() = this == SLIGHT_TENSION || this == TIRED

    companion object {
        /**
         * Parses a persisted check-in key using [Locale.ROOT], failing closed to `null`.
         */
        fun fromStorageKey(key: String?): VoiceFeel? {
            val normalized = key?.trim()?.lowercase(Locale.ROOT) ?: return null
            return entries.firstOrNull { it.storageKey == normalized }
        }
    }
}
