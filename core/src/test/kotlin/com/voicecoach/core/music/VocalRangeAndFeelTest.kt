package com.voicecoach.core.music

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalRangeAndFeelTest {
    @Test
    fun defaultRangeAndPassaggioEstimatesSitInExpectedBounds() {
        val defaultRange = VocalRange.DEFAULT
        assertEquals(45, defaultRange.lowMidi) // A2
        assertEquals(64, defaultRange.highMidi) // E4
        assertEquals(58, defaultRange.passaggioMidi) // A#3 (~68% of A2..E4)
        assertTrue(defaultRange.passaggioMidi in (defaultRange.lowMidi + 2)..(defaultRange.highMidi - 2))

        val wideBaritone = VocalRange.fromNoteNames("E2", "C5")
        assertEquals(40, wideBaritone.lowMidi)
        assertEquals(72, wideBaritone.highMidi)
        assertTrue(wideBaritone.passaggioMidi in 59..63)

        val mezzo = VocalRange.fromNoteNames("A3", "A5")
        assertEquals(57, mezzo.lowMidi)
        assertEquals(81, mezzo.highMidi)
        assertTrue(mezzo.passaggioMidi in 71..75)
    }

    @Test
    fun invalidOrInvertedRangesFailClosedToA2ToE4Default() {
        assertEquals(VocalRange.DEFAULT, VocalRange.sanitized(lowMidi = 70, highMidi = 50))
        assertEquals(VocalRange.DEFAULT, VocalRange.sanitized(lowMidi = 60, highMidi = 62))
        assertEquals(VocalRange.DEFAULT, VocalRange.sanitized(lowMidi = 10, highMidi = 60))
        assertEquals(VocalRange.DEFAULT, VocalRange.sanitized(lowMidi = 45, highMidi = 120))
        assertEquals(VocalRange.DEFAULT, VocalRange.fromNoteNames("invalid", "E4"))
        assertEquals(VocalRange.DEFAULT, VocalRange.fromNoteNames("E4", "A2"))

        // Out-of-bounds custom passaggio clamps cleanly inside range.
        val clamped = VocalRange.sanitized(lowMidi = 45, highMidi = 64, passaggioMidi = 99)
        assertEquals(62, clamped.passaggioMidi)
    }

    @Test
    fun adaptiveSafetyTrimDropsTwoSemitonesAndClampsMinimumSpan() {
        val base = VocalRange.DEFAULT // A2 (45) .. E4 (64)
        assertEquals(64, base.adaptedFor(null).highMidi)
        assertEquals(64, base.adaptedFor(VoiceFeel.FELT_FREE).highMidi)

        val tensionAdapted = base.adaptedFor(VoiceFeel.SLIGHT_TENSION)
        assertEquals(45, tensionAdapted.lowMidi)
        assertEquals(62, tensionAdapted.highMidi) // D4

        val tiredAdapted = base.adaptedFor(VoiceFeel.TIRED)
        assertEquals(62, tiredAdapted.highMidi)

        // Minimum 5-semitone span is preserved even if range was already narrow.
        val narrow = VocalRange.sanitized(lowMidi = 45, highMidi = 50)
        val adaptedNarrow = narrow.adaptedFor(VoiceFeel.TIRED)
        assertEquals(45, adaptedNarrow.lowMidi)
        assertEquals(50, adaptedNarrow.highMidi)
    }

    @Test
    fun voiceFeelParserIsLocaleSafeAndFailClosed() {
        assertEquals(VoiceFeel.FELT_FREE, VoiceFeel.fromStorageKey("felt_free"))
        assertEquals(VoiceFeel.SLIGHT_TENSION, VoiceFeel.fromStorageKey(" SLIGHT_TENSION "))
        assertEquals(VoiceFeel.TIRED, VoiceFeel.fromStorageKey("TIRED"))
        assertFalse(VoiceFeel.FELT_FREE.requiresSafetyTrim)
        assertTrue(VoiceFeel.SLIGHT_TENSION.requiresSafetyTrim)
        assertTrue(VoiceFeel.TIRED.requiresSafetyTrim)

        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(VoiceFeel.TIRED, VoiceFeel.fromStorageKey("TIRED"))
            assertNull(VoiceFeel.fromStorageKey("tİred"))
        } finally {
            Locale.setDefault(prev)
        }

        assertNull(VoiceFeel.fromStorageKey(null))
        assertNull(VoiceFeel.fromStorageKey(""))
        assertNull(VoiceFeel.fromStorageKey("unknown"))
    }
}
