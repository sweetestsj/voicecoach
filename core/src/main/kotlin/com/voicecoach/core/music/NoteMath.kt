package com.voicecoach.core.music

import java.util.Locale
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Nearest equal-temperament MIDI note match for a detected frequency.
 */
data class NearestNote(
    val midi: Int,
    val noteName: String,
    val centsError: Double,
    val targetHz: Double,
)

/**
 * Pure equal-temperament music math (`A4 = MIDI 69 = 440.0 Hz`) with fail-closed parsers
 * and domain guards (never throws on invalid/NaN/Infinity/out-of-range inputs).
 */
object NoteMath {
    const val A4_MIDI: Int = 69
    const val A4_HZ: Double = 440.0
    const val MIN_MIDI: Int = 0
    const val MAX_MIDI: Int = 127

    private val SHARP_NAMES = arrayOf(
        "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B",
    )

    private val LN2: Double = ln(2.0)

    /**
     * Converts an integer MIDI note (`0..127`) to frequency in Hz (`A4 = 440.0`).
     * Returns `0.0` (fail closed) if [midi] is outside `0..127`.
     */
    fun midiToHz(midi: Int): Double {
        if (midi !in MIN_MIDI..MAX_MIDI) return 0.0
        return A4_HZ * 2.0.pow((midi - A4_MIDI) / 12.0)
    }

    /**
     * Converts a fractional MIDI note (`0.0..127.0`) to frequency in Hz.
     * Returns `0.0` (fail closed) on non-finite or out-of-range values.
     */
    fun midiToHz(midi: Double): Double {
        if (!midi.isFinite() || midi < MIN_MIDI.toDouble() || midi > MAX_MIDI.toDouble()) {
            return 0.0
        }
        return A4_HZ * 2.0.pow((midi - A4_MIDI) / 12.0)
    }

    /**
     * Converts a positive finite frequency in Hz to fractional MIDI note number (`A4 = 69.0`).
     * Returns `null` on non-positive, `NaN`, or infinite frequencies.
     */
    fun hzToFractionalMidi(hz: Double): Double? {
        if (!hz.isFinite() || hz <= 0.0) return null
        val midi = A4_MIDI + 12.0 * (ln(hz / A4_HZ) / LN2)
        return if (midi.isFinite()) midi else null
    }

    /**
     * Returns signed pitch error in cents (`actualHz` relative to `referenceHz`).
     * Positive means sharp, negative means flat. Returns `null` if either input is
     * non-finite or `<= 0.0`.
     */
    fun centsBetween(actualHz: Double, referenceHz: Double): Double? {
        if (!actualHz.isFinite() || !referenceHz.isFinite() || actualHz <= 0.0 || referenceHz <= 0.0) {
            return null
        }
        val cents = 1200.0 * log2(actualHz / referenceHz)
        return if (cents.isFinite()) cents else null
    }

    /**
     * Finds the nearest MIDI note (`0..127`) and signed cents error for [hz].
     * Returns `null` on non-positive, `NaN`, or infinite frequencies.
     */
    fun nearestNote(hz: Double): NearestNote? {
        val fractional = hzToFractionalMidi(hz) ?: return null
        val midi = fractional.roundToInt().coerceIn(MIN_MIDI, MAX_MIDI)
        val targetHz = midiToHz(midi)
        val centsError = centsBetween(actualHz = hz, referenceHz = targetHz) ?: return null
        return NearestNote(
            midi = midi,
            noteName = formatMidiNote(midi),
            centsError = centsError,
            targetHz = targetHz,
        )
    }

    /**
     * Formats a MIDI note (`0..127`) using canonical sharp names (e.g. `64 -> "E4"`, `49 -> "C#3"`).
     * Returns `"--"` if [midi] is outside `0..127`.
     */
    fun formatMidiNote(midi: Int): String {
        if (midi !in MIN_MIDI..MAX_MIDI) return "--"
        val pitchClass = midi % 12
        val octave = (midi / 12) - 1
        return "${SHARP_NAMES[pitchClass]}$octave"
    }

    /**
     * Parses a note string like `"E4"`, `"C#3"`, `"Bb2"`, `"C-1"` into MIDI (`0..127`).
     * Uses [Locale.ROOT] and fails closed to `null` on null, blank, malformed, or out-of-range inputs.
     */
    fun parseNoteName(input: String?): Int? {
        val trimmed = input?.trim() ?: return null
        if (trimmed.length < 2) return null

        val letter = trimmed.substring(0, 1).uppercase(Locale.ROOT)[0]
        val baseSemitone = when (letter) {
            'C' -> 0
            'D' -> 2
            'E' -> 4
            'F' -> 5
            'G' -> 7
            'A' -> 9
            'B' -> 11
            else -> return null
        }

        val rest = trimmed.substring(1)
        val (accidentalOffset, octavePart) = when {
            rest.startsWith('#') -> 1 to rest.substring(1)
            rest.startsWith('b') || rest.startsWith('B') -> -1 to rest.substring(1)
            else -> 0 to rest
        }

        if (octavePart.isEmpty()) return null
        val isNegative = octavePart.startsWith('-')
        val digits = if (isNegative) octavePart.substring(1) else octavePart
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        if (digits.length > 2) return null

        val octave = octavePart.toIntOrNull() ?: return null
        if (octave !in -1..9) return null

        val midi = (octave + 1) * 12 + baseSemitone + accidentalOffset
        return if (midi in MIN_MIDI..MAX_MIDI) midi else null
    }
}
