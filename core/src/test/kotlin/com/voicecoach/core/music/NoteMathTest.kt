package com.voicecoach.core.music

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMathTest {
    @Test
    fun midiToHzMatchesConcertPitchAndOctaveDoubling() {
        assertEquals(440.0, NoteMath.midiToHz(69), 1e-6)
        assertEquals(261.625565, NoteMath.midiToHz(60), 1e-4)
        assertEquals(329.627557, NoteMath.midiToHz(64), 1e-4)
        assertEquals(220.0, NoteMath.midiToHz(57), 1e-6)
        assertEquals(880.0, NoteMath.midiToHz(81), 1e-6)

        for (midi in 12..115) {
            assertEquals(NoteMath.midiToHz(midi) * 2.0, NoteMath.midiToHz(midi + 12), 1e-6)
        }
    }

    @Test
    fun midiHzRoundTripIsSymmetricAcrossFullMidiRange() {
        for (midi in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI) {
            val hz = NoteMath.midiToHz(midi)
            assertTrue(hz > 0.0)
            val parsedMidi = NoteMath.hzToFractionalMidi(hz)
            assertNotNull(parsedMidi)
            assertEquals(midi.toDouble(), parsedMidi!!, 1e-9)

            val nearest = NoteMath.nearestNote(hz)
            assertNotNull(nearest)
            assertEquals(midi, nearest!!.midi)
            assertEquals(0.0, nearest.centsError, 1e-6)
        }
    }

    @Test
    fun centsBetweenMeasuresSharpFlatAndExactOctaves() {
        assertEquals(0.0, NoteMath.centsBetween(440.0, 440.0)!!, 1e-9)
        assertEquals(1200.0, NoteMath.centsBetween(880.0, 440.0)!!, 1e-9)
        assertEquals(-1200.0, NoteMath.centsBetween(220.0, 440.0)!!, 1e-9)

        val e4Hz = NoteMath.midiToHz(64)
        val f4Hz = NoteMath.midiToHz(65)
        assertEquals(100.0, NoteMath.centsBetween(f4Hz, e4Hz)!!, 1e-6)

        val sharpNearest = NoteMath.nearestNote(445.0)!!
        assertEquals(69, sharpNearest.midi)
        assertEquals("A4", sharpNearest.noteName)
        assertTrue(sharpNearest.centsError > 15.0 && sharpNearest.centsError < 25.0)

        val flatNearest = NoteMath.nearestNote(435.0)!!
        assertEquals(69, flatNearest.midi)
        assertTrue(flatNearest.centsError < -15.0 && flatNearest.centsError > -25.0)
    }

    @Test
    fun invalidHzAndMidiInputsFailClosedWithoutThrowing() {
        assertEquals(0.0, NoteMath.midiToHz(-1), 0.0)
        assertEquals(0.0, NoteMath.midiToHz(128), 0.0)
        assertEquals(0.0, NoteMath.midiToHz(Double.NaN), 0.0)
        assertEquals(0.0, NoteMath.midiToHz(Double.POSITIVE_INFINITY), 0.0)

        assertNull(NoteMath.hzToFractionalMidi(0.0))
        assertNull(NoteMath.hzToFractionalMidi(-440.0))
        assertNull(NoteMath.hzToFractionalMidi(Double.NaN))
        assertNull(NoteMath.hzToFractionalMidi(Double.POSITIVE_INFINITY))
        assertNull(NoteMath.hzToFractionalMidi(Double.NEGATIVE_INFINITY))

        assertNull(NoteMath.centsBetween(0.0, 440.0))
        assertNull(NoteMath.centsBetween(440.0, 0.0))
        assertNull(NoteMath.centsBetween(-100.0, 440.0))
        assertNull(NoteMath.centsBetween(Double.NaN, 440.0))
        assertNull(NoteMath.centsBetween(440.0, Double.POSITIVE_INFINITY))

        assertNull(NoteMath.nearestNote(0.0))
        assertNull(NoteMath.nearestNote(-10.0))
        assertNull(NoteMath.nearestNote(Double.NaN))

        assertEquals("--", NoteMath.formatMidiNote(-1))
        assertEquals("--", NoteMath.formatMidiNote(128))
    }

    @Test
    fun formatAndParseNoteNameSupportSharpsFlatsLocaleAndFailClosed() {
        assertEquals("E4", NoteMath.formatMidiNote(64))
        assertEquals("C#3", NoteMath.formatMidiNote(49))
        assertEquals("A2", NoteMath.formatMidiNote(45))
        assertEquals("C-1", NoteMath.formatMidiNote(0))
        assertEquals("G9", NoteMath.formatMidiNote(127))

        assertEquals(64, NoteMath.parseNoteName("E4"))
        assertEquals(64, NoteMath.parseNoteName("  e4 "))
        assertEquals(49, NoteMath.parseNoteName("C#3"))
        assertEquals(45, NoteMath.parseNoteName("A2"))
        assertEquals(46, NoteMath.parseNoteName("Bb2"))
        assertEquals(46, NoteMath.parseNoteName("bb2"))
        assertEquals(59, NoteMath.parseNoteName("B3"))
        assertEquals(59, NoteMath.parseNoteName("Cb4"))
        assertEquals(0, NoteMath.parseNoteName("C-1"))
        assertEquals(127, NoteMath.parseNoteName("G9"))

        // Turkish locale must not corrupt ASCII letter parsing.
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(64, NoteMath.parseNoteName("e4"))
            assertEquals(46, NoteMath.parseNoteName("bb2"))
            assertNull(NoteMath.parseNoteName("İ4"))
            assertNull(NoteMath.parseNoteName("ı4"))
        } finally {
            Locale.setDefault(previousLocale)
        }

        // Invalid & out-of-range inputs fail closed to null.
        assertNull(NoteMath.parseNoteName(null))
        assertNull(NoteMath.parseNoteName(""))
        assertNull(NoteMath.parseNoteName("   "))
        assertNull(NoteMath.parseNoteName("H4"))
        assertNull(NoteMath.parseNoteName("E"))
        assertNull(NoteMath.parseNoteName("E 4"))
        assertNull(NoteMath.parseNoteName("E4abc"))
        assertNull(NoteMath.parseNoteName("E##4"))
        assertNull(NoteMath.parseNoteName("G#9"))
        assertNull(NoteMath.parseNoteName("Cb-1"))
        assertNull(NoteMath.parseNoteName("C10"))
    }
}
