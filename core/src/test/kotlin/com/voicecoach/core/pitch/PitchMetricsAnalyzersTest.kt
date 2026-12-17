package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.synth.WarmPianoSynth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchMetricsAnalyzersTest {
    private val detector = YinPitchDetector()
    private val sampleRate = 44_100

    @Test
    fun scaleAccuracyAnalyzerEvaluatesRealPcmFiveToneScaleAndFailsClosedOnEmpty() {
        val invalidEmpty = ScaleAccuracyAnalyzer.analyze(emptyList())
        assertFalse(invalidEmpty.isValid)
        assertEquals(0, invalidEmpty.voicedFrameCount)
        assertEquals(0.0, invalidEmpty.avgAbsCentsError, 0.0)

        val invalidUnvoiced = ScaleAccuracyAnalyzer.analyze(
            listOf(
                TargetPitchFrame(60, PitchFrameResult.unvoiced()),
                TargetPitchFrame(62, PitchFrameResult.unvoiced(-70.0)),
            ),
        )
        assertFalse(invalidUnvoiced.isValid)
        assertEquals(2, invalidUnvoiced.totalFrameCount)

        // Real WarmPianoSynth 5-tone scale (C4-D4-E4-F4-G4) piped through real YinPitchDetector.
        val scaleMidis = listOf(60, 62, 64, 65, 67)
        val frames = mutableListOf<TargetPitchFrame>()
        for (midi in scaleMidis) {
            val pcm = WarmPianoSynth.synthesizeNotePcm(
                frequencyHz = NoteMath.midiToHz(midi),
                durationMs = 160,
                velocity = 0.85,
                sampleRateHz = sampleRate,
            )
            val slice = pcm.copyOfRange(800, 800 + 2_048)
            frames += TargetPitchFrame(midi, detector.detect(slice, sampleRate))
        }

        val result = ScaleAccuracyAnalyzer.analyze(frames)
        assertTrue(result.isValid)
        assertEquals(5, result.voicedFrameCount)
        assertEquals(5, result.perNoteBreakdown.size)
        assertTrue("Expected real PCM scale error <= 3 cents, got ${result.avgAbsCentsError}", result.avgAbsCentsError <= 3.0)

        // Deliberate +25 cents sharp scale frames measure ~+25 cents signed and ~25 cents abs.
        val sharpFrames = scaleMidis.map { midi ->
            val sharpHz = NoteMath.midiToHz(midi) * 2.0.pow(25.0 / 1200.0)
            val wave = synthesizeHarmonicFrame(sharpHz, amplitude = 0.35, frameLen = 2_048)
            TargetPitchFrame(midi, detector.detect(wave, sampleRate))
        }
        val sharpResult = ScaleAccuracyAnalyzer.analyze(sharpFrames)
        assertTrue(sharpResult.isValid)
        assertEquals(25.0, sharpResult.avgAbsCentsError, 2.5)
        assertEquals(25.0, sharpResult.perNoteBreakdown.first().signedMeanCentsError, 2.5)
    }

    @Test
    fun sustainedHoldAnalyzerDetectsCleanHoldOnsetScoopAndFlatDriftFromRealPcm() {
        val targetMidi = 57 // A3 (220 Hz)
        val baseHz = NoteMath.midiToHz(targetMidi)
        val frameLen = 2_048
        val totalFrames = 50 // Simulates 5-second hold at 100ms frame hop

        // 1. Clean steady hold across all 50 frames.
        val cleanHoldFrames = List(totalFrames) {
            val pcm = synthesizeHarmonicFrame(baseHz, amplitude = 0.35, frameLen = frameLen)
            detector.detect(pcm, sampleRate)
        }
        val cleanResult = SustainedHoldAnalyzer.analyze(targetMidi, cleanHoldFrames)
        assertTrue(cleanResult.isValid)
        assertTrue("Expected stability >= 98%, got ${cleanResult.stabilityPercent}", cleanResult.stabilityPercent >= 98.0)
        assertFalse(cleanResult.hasOnsetScoop)
        assertFalse(cleanResult.hasFlatDrift)

        // 2. Simulated onset scoop: first 7 frames (~14%) start at -90 cents and scoop up to 0 cents.
        val scoopHoldFrames = List(totalFrames) { idx ->
            val centsOffset = when {
                idx < 7 -> -90.0 + (idx * 11.0)
                else -> 0.0
            }
            val hz = baseHz * 2.0.pow(centsOffset / 1200.0)
            val pcm = synthesizeHarmonicFrame(hz, amplitude = 0.35, frameLen = frameLen)
            detector.detect(pcm, sampleRate)
        }
        val scoopResult = SustainedHoldAnalyzer.analyze(targetMidi, scoopHoldFrames)
        assertTrue(scoopResult.isValid)
        assertTrue("Expected onset scoop to be detected", scoopResult.hasOnsetScoop)
        assertTrue("Expected onsetScoopCents >= 35, got ${scoopResult.onsetScoopCents}", scoopResult.onsetScoopCents >= 35.0)
        assertFalse("Onset scoop must not falsely trigger flat drift", scoopResult.hasFlatDrift)

        // 3. Simulated late flat drift: steady for first 32 frames, then sags down to -48 cents.
        val driftHoldFrames = List(totalFrames) { idx ->
            val centsOffset = when {
                idx < 32 -> 0.0
                else -> -((idx - 31).toDouble() / 18.0) * 48.0
            }
            val hz = baseHz * 2.0.pow(centsOffset / 1200.0)
            val pcm = synthesizeHarmonicFrame(hz, amplitude = 0.35, frameLen = frameLen)
            detector.detect(pcm, sampleRate)
        }
        val driftResult = SustainedHoldAnalyzer.analyze(targetMidi, driftHoldFrames)
        assertTrue(driftResult.isValid)
        assertTrue("Expected flat drift to be detected", driftResult.hasFlatDrift)
        assertTrue("Expected flatDriftCents >= 22, got ${driftResult.flatDriftCents}", driftResult.flatDriftCents >= 22.0)
        assertFalse(driftResult.hasOnsetScoop)

        // Fail-closed on empty / unvoiced / invalid MIDI
        assertFalse(SustainedHoldAnalyzer.analyze(targetMidi, emptyList()).isValid)
        assertFalse(SustainedHoldAnalyzer.analyze(-1, cleanHoldFrames).isValid)
        assertFalse(SustainedHoldAnalyzer.analyze(targetMidi, listOf(PitchFrameResult.unvoiced())).isValid)
    }

    @Test
    fun strainGuardAnalyzerRejectsSharpDbSpikeAboveComfortableCleanTopNote() {
        assertFalse(StrainGuardAnalyzer.analyze(emptyList()).isValid)

        // Ascending scale C3..G4:
        // C3..E4 at comfortable ~-18 dB (amplitude 0.16), F4 & G4 pushed +12 dB louder (amplitude 0.64).
        val notesAndAmps = listOf(
            48 to 0.16, // C3
            50 to 0.16, // D3
            52 to 0.16, // E3
            53 to 0.16, // F3
            55 to 0.16, // G3
            57 to 0.17, // A3
            59 to 0.17, // B3
            60 to 0.17, // C4
            62 to 0.18, // D4
            64 to 0.18, // E4 -> clean top note
            65 to 0.72, // F4 -> +12 dB strain spike!
            67 to 0.80, // G4 -> +13 dB strain spike!
        )

        val frames = notesAndAmps.flatMap { (midi, amp) ->
            val hz = NoteMath.midiToHz(midi)
            List(3) {
                val wave = synthesizeHarmonicFrame(hz, amplitude = amp, frameLen = 2_048)
                TargetPitchFrame(midi, detector.detect(wave, sampleRate))
            }
        }

        val result = StrainGuardAnalyzer.analyze(frames)
        assertTrue(result.isValid)
        assertEquals(64, result.cleanTopMidi) // E4
        assertEquals("E4", result.cleanTopNoteName)
        assertEquals(65, result.strainedAtMidi) // F4
        assertEquals("F4", result.strainedAtNoteName)
        assertTrue("Expected comfortable baselineDb in -24..-19 dB, got ${result.baselineDb}", result.baselineDb in -24.0..-19.0)
        assertTrue(result.noteReports.first { it.targetMidi == 65 }.isStrained)
        assertFalse(result.noteReports.first { it.targetMidi == 64 }.isStrained)

        // Comfortable scale without strain spike picks highest note with strainedAtMidi == null.
        val cleanOnlyFrames = notesAndAmps.take(10).map { (midi, amp) ->
            val wave = synthesizeHarmonicFrame(NoteMath.midiToHz(midi), amplitude = amp, frameLen = 2_048)
            TargetPitchFrame(midi, detector.detect(wave, sampleRate))
        }
        val cleanOnlyResult = StrainGuardAnalyzer.analyze(cleanOnlyFrames)
        assertTrue(cleanOnlyResult.isValid)
        assertEquals(64, cleanOnlyResult.cleanTopMidi)
        assertNull(cleanOnlyResult.strainedAtMidi)

        // If E4 (64) strains (+12 dB) and F4 (65) drops quiet again, cleanTopMidi stays D4 (62).
        val strainThenQuiet = listOf(
            TargetPitchFrame(60, detector.detect(synthesizeHarmonicFrame(NoteMath.midiToHz(60), 0.16, 2_048), sampleRate)),
            TargetPitchFrame(62, detector.detect(synthesizeHarmonicFrame(NoteMath.midiToHz(62), 0.16, 2_048), sampleRate)),
            TargetPitchFrame(64, detector.detect(synthesizeHarmonicFrame(NoteMath.midiToHz(64), 0.72, 2_048), sampleRate)),
            TargetPitchFrame(65, detector.detect(synthesizeHarmonicFrame(NoteMath.midiToHz(65), 0.16, 2_048), sampleRate)),
        )
        val ceilingResult = StrainGuardAnalyzer.analyze(strainThenQuiet)
        assertTrue(ceilingResult.isValid)
        assertEquals(62, ceilingResult.cleanTopMidi)
        assertEquals(64, ceilingResult.strainedAtMidi)
    }

    private fun synthesizeHarmonicFrame(
        frequencyHz: Double,
        amplitude: Double,
        frameLen: Int,
    ): FloatArray {
        return FloatArray(frameLen) { i ->
            val t = i.toDouble() / sampleRate.toDouble()
            val norm = 1.0 + 0.35 + 0.15
            val raw = (sin(2.0 * PI * frequencyHz * t) +
                0.35 * sin(2.0 * PI * 2.0 * frequencyHz * t) +
                0.15 * sin(2.0 * PI * 3.0 * frequencyHz * t)) / norm
            (raw * amplitude).toFloat()
        }
    }
}
