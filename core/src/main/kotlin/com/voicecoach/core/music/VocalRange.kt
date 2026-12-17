package com.voicecoach.core.music

import kotlin.math.roundToInt

/**
 * Calibrated or default vocal range and estimated register bridge (*passaggio*).
 */
data class VocalRange(
    val lowMidi: Int,
    val highMidi: Int,
    val passaggioMidi: Int = estimatePassaggioMidi(lowMidi, highMidi),
) {
    val spanSemitones: Int
        get() = (highMidi - lowMidi).coerceAtLeast(0)

    /**
     * Returns an adapted range for today's session.
     * When [priorVoiceFeel] indicates tension or fatigue, trims 2 semitones off the top note
     * while preserving at least [MIN_SPAN_SEMITONES] above [lowMidi].
     */
    fun adaptedFor(priorVoiceFeel: VoiceFeel?): VocalRange {
        if (priorVoiceFeel == null || !priorVoiceFeel.requiresSafetyTrim) {
            return sanitized(lowMidi, highMidi, passaggioMidi)
        }
        val safeBase = sanitized(lowMidi, highMidi, passaggioMidi)
        val trimmedHigh = (safeBase.highMidi - SAFETY_TRIM_SEMITONES)
            .coerceAtLeast(safeBase.lowMidi + MIN_SPAN_SEMITONES)
        return sanitized(
            lowMidi = safeBase.lowMidi,
            highMidi = trimmedHigh,
            passaggioMidi = estimatePassaggioMidi(safeBase.lowMidi, trimmedHigh)
                .coerceAtMost(safeBase.passaggioMidi),
        )
    }

    companion object {
        const val DEFAULT_LOW_MIDI: Int = 45 // A2
        const val DEFAULT_HIGH_MIDI: Int = 64 // E4
        const val MIN_SUPPORTED_MIDI: Int = 33 // A1
        const val MAX_SUPPORTED_MIDI: Int = 96 // C7
        const val MIN_SPAN_SEMITONES: Int = 5
        const val SAFETY_TRIM_SEMITONES: Int = 2

        val DEFAULT: VocalRange = VocalRange(
            lowMidi = DEFAULT_LOW_MIDI,
            highMidi = DEFAULT_HIGH_MIDI,
            passaggioMidi = estimatePassaggioMidi(DEFAULT_LOW_MIDI, DEFAULT_HIGH_MIDI),
        )

        /**
         * Estimates *passaggio* around ~67% up the usable range, safely clamped inside
         * `[lowMidi + 2, highMidi - 2]`. Fails closed to default range estimate if bounds are invalid.
         */
        fun estimatePassaggioMidi(lowMidi: Int, highMidi: Int): Int {
            if (lowMidi !in MIN_SUPPORTED_MIDI..MAX_SUPPORTED_MIDI ||
                highMidi !in MIN_SUPPORTED_MIDI..MAX_SUPPORTED_MIDI ||
                highMidi - lowMidi < MIN_SPAN_SEMITONES
            ) {
                return DEFAULT_LOW_MIDI + ((DEFAULT_HIGH_MIDI - DEFAULT_LOW_MIDI) * 0.67).roundToInt()
            }
            val span = highMidi - lowMidi
            val raw = lowMidi + (span * 0.67).roundToInt()
            return raw.coerceIn(lowMidi + 2, highMidi - 2)
        }

        /**
         * Builds a sanitized [VocalRange], failing closed to [DEFAULT] (`A2..E4`) when inputs are
         * inverted, narrower than [MIN_SPAN_SEMITONES], or out of supported vocal bounds.
         */
        fun sanitized(
            lowMidi: Int,
            highMidi: Int,
            passaggioMidi: Int? = null,
        ): VocalRange {
            if (lowMidi !in MIN_SUPPORTED_MIDI..MAX_SUPPORTED_MIDI ||
                highMidi !in MIN_SUPPORTED_MIDI..MAX_SUPPORTED_MIDI ||
                highMidi - lowMidi < MIN_SPAN_SEMITONES
            ) {
                return DEFAULT
            }
            val safePassaggio = (passaggioMidi ?: estimatePassaggioMidi(lowMidi, highMidi))
                .coerceIn(lowMidi + 2, highMidi - 2)
            return VocalRange(
                lowMidi = lowMidi,
                highMidi = highMidi,
                passaggioMidi = safePassaggio,
            )
        }

        /**
         * Parses note names (e.g. `"A2"`, `"E4"`) into a sanitized [VocalRange], failing closed to [DEFAULT].
         */
        fun fromNoteNames(
            lowNote: String?,
            highNote: String?,
            passaggioNote: String? = null,
        ): VocalRange {
            val low = NoteMath.parseNoteName(lowNote) ?: return DEFAULT
            val high = NoteMath.parseNoteName(highNote) ?: return DEFAULT
            val pass = NoteMath.parseNoteName(passaggioNote)
            return sanitized(low, high, pass)
        }
    }
}
