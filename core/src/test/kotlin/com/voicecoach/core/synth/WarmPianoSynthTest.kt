package com.voicecoach.core.synth

import com.voicecoach.core.music.NoteEvent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmPianoSynthTest {
    @Test
    fun synthesizeNoteIsDeterministicBoundedNonClippingAndAntiClick() {
        val sampleRate = 44_100
        val pcmA = WarmPianoSynth.synthesizeNotePcm(
            frequencyHz = 440.0,
            durationMs = 500,
            velocity = 0.85,
            sampleRateHz = sampleRate,
        )
        val pcmB = WarmPianoSynth.synthesizeNotePcm(
            frequencyHz = 440.0,
            durationMs = 500,
            velocity = 0.85,
            sampleRateHz = sampleRate,
        )

        assertArrayEquals(pcmA, pcmB)
        assertEquals(22_050, pcmA.size)

        // Anti-click ramps start and end strictly at zero.
        assertEquals(0.toShort(), pcmA.first())
        assertEquals(0.toShort(), pcmA.last())

        var maxAbs = 0
        var sumSq = 0.0
        for (sample in pcmA) {
            val a = abs(sample.toInt())
            if (a > maxAbs) maxAbs = a
            sumSq += sample.toDouble() * sample.toDouble()
        }
        val rms = sqrt(sumSq / pcmA.size)

        assertTrue("Expected audible signal energy, rms=$rms", rms > 1_000.0)
        assertTrue("Expected zero clipping headroom, maxAbs=$maxAbs", maxAbs < Short.MAX_VALUE)

        // Float variant remains strictly within [-1.0f, 1.0f].
        val floats = WarmPianoSynth.synthesizeNoteFloat(440.0, 500, velocity = 1.0)
        assertTrue(floats.all { it.isFinite() && it in -1.0f..1.0f })
    }

    @Test
    fun synthesizedToneHasDominantEnergyAtFundamentalFrequency() {
        val sampleRate = 44_100
        val targetHz = 329.627557 // E4
        val pcm = WarmPianoSynth.synthesizeNoteFloat(
            frequencyHz = targetHz,
            durationMs = 400,
            velocity = 0.9,
            sampleRateHz = sampleRate,
        )

        val energyTarget = goertzelMagnitude(pcm, targetHz, sampleRate)
        val energyOffPitchLow = goertzelMagnitude(pcm, targetHz * 0.90, sampleRate)
        val energyOffPitchHigh = goertzelMagnitude(pcm, targetHz * 1.10, sampleRate)
        val energySecondHarmonic = goertzelMagnitude(pcm, targetHz * 2.0, sampleRate)

        assertTrue(energyTarget > energyOffPitchLow * 10.0)
        assertTrue(energyTarget > energyOffPitchHigh * 10.0)
        assertTrue("Fundamental must dominate warm overtones", energyTarget > energySecondHarmonic)
    }

    @Test
    fun chimeSilenceAndSequenceSynthesisBehaveCorrectly() {
        val chime = WarmPianoSynth.synthesizeChimePcm(frequencyHz = 659.25, durationMs = 300)
        assertEquals((0.3 * 44_100).toInt(), chime.size)
        assertEquals(0.toShort(), chime.first())
        assertEquals(0.toShort(), chime.last())
        assertTrue(chime.any { it != 0.toShort() })

        val silence = WarmPianoSynth.synthesizeSilencePcm(durationMs = 200)
        assertEquals(8_820, silence.size)
        assertTrue(silence.all { it == 0.toShort() })

        val sequence = WarmPianoSynth.synthesizeSequencePcm(
            events = listOf(
                NoteEvent(midiNote = 60, durationMs = 150, velocity = 0.8),
                NoteEvent(midiNote = null, durationMs = 100, velocity = 0.0),
                NoteEvent(midiNote = 67, durationMs = 150, velocity = 0.85, isChime = true),
            ),
        )
        assertEquals((0.4 * 44_100).toInt(), sequence.size)
        // Middle silence window must remain zeroed.
        val restStart = (0.15 * 44_100).toInt() + 10
        val restEnd = (0.25 * 44_100).toInt() - 10
        for (i in restStart until restEnd) {
            assertEquals(0.toShort(), sequence[i])
        }
    }

    @Test
    fun invalidParametersFailClosedToEmptyArraysWithoutThrowing() {
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(0.0, 500).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(-440.0, 500).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(Double.NaN, 500).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(Double.POSITIVE_INFINITY, 500).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(25_000.0, 500, sampleRateHz = 44_100).size)

        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, 0).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, -50).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, Int.MAX_VALUE).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, 500, velocity = Double.NaN).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, 500, velocity = 0.0).size)
        assertEquals(0, WarmPianoSynth.synthesizeNotePcm(440.0, 500, sampleRateHz = 0).size)
        assertEquals(0, WarmPianoSynth.synthesizeSilencePcm(-10).size)
        assertEquals(0, WarmPianoSynth.synthesizeSequencePcm(emptyList()).size)

        val pcmFromBadFloats = WarmPianoSynth.floatToPcm16(
            floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -2.5f, 2.5f),
        )
        assertArrayEquals(
            shortArrayOf(0, 0, 0, (-Short.MAX_VALUE).toShort(), Short.MAX_VALUE),
            pcmFromBadFloats,
        )
    }

    private fun goertzelMagnitude(samples: FloatArray, targetHz: Double, sampleRate: Int): Double {
        val omega = 2.0 * PI * targetHz / sampleRate
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (x in samples) {
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        val real = sPrev - sPrev2 * cos(omega)
        val imag = sPrev2 * sin(omega)
        return sqrt(real * real + imag * imag)
    }
}
