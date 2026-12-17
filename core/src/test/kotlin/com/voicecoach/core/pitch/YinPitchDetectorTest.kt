package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.synth.WarmPianoSynth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YinPitchDetectorTest {
    private val detector = YinPitchDetector()

    @Test
    fun detectsWarmPianoSynthPcmAcrossVocalRangeE2ToC6WithinThreeCents() {
        val sampleRate = 44_100
        val vocalMidis = listOf(
            40, // E2 (82.41 Hz)
            45, // A2
            48, // C3
            52, // E3
            57, // A3
            60, // C4
            64, // E4
            69, // A4 (440 Hz)
            72, // C5
            76, // E5
            81, // A5
            84, // C6 (1046.50 Hz)
        )

        for (midi in vocalMidis) {
            val targetHz = NoteMath.midiToHz(midi)
            val pcm = WarmPianoSynth.synthesizeNotePcm(
                frequencyHz = targetHz,
                durationMs = 200,
                velocity = 0.85,
                sampleRateHz = sampleRate,
            )
            // Slice steady-state 2048-sample frame after the 10ms attack ramp.
            val frame = pcm.copyOfRange(1_000, 1_000 + 2_048)
            val result = detector.detect(frame, sampleRateHz = sampleRate)

            assertTrue("Expected voiced detection for MIDI $midi (${NoteMath.formatMidiNote(midi)})", result.isVoiced)
            assertEquals("Expected exact nearest MIDI for $midi", midi, result.nearestMidi)
            assertEquals(NoteMath.formatMidiNote(midi), result.noteName)
            assertTrue("Expected confidence >= 0.85 for MIDI $midi, got ${result.confidence}", result.confidence >= 0.85)
            assertTrue(
                "Expected |centsError| <= 3.0 for MIDI $midi, got ${result.centsError}",
                abs(result.centsError) <= 3.0,
            )
            assertTrue("Expected realistic vocal RMS dB, got ${result.rmsDb}", result.rmsDb in -30.0..-1.0)
        }
    }

    @Test
    fun supportsFloatAndShortBuffersAcross16k44k48kSampleRates() {
        val sampleRates = listOf(16_000, 44_100, 48_000)
        val midi = 62 // D4 (293.66 Hz)
        val targetHz = NoteMath.midiToHz(midi)

        for (sr in sampleRates) {
            val frameLen = if (sr <= 16_000) 1_024 else 2_048
            val floatBuf = FloatArray(frameLen) { i ->
                val t = i.toDouble() / sr.toDouble()
                (0.50 * sin(2.0 * PI * targetHz * t) + 0.18 * sin(2.0 * PI * 2.0 * targetHz * t)).toFloat()
            }
            val shortBuf = ShortArray(frameLen) { i ->
                (floatBuf[i] * Short.MAX_VALUE).toInt().toShort()
            }

            val floatRes = detector.detect(floatBuf, sampleRateHz = sr)
            val shortRes = detector.detect(shortBuf, sampleRateHz = sr)

            assertTrue(floatRes.isVoiced)
            assertTrue(shortRes.isVoiced)
            assertEquals(midi, floatRes.nearestMidi)
            assertEquals(midi, shortRes.nearestMidi)
            assertTrue(abs(floatRes.centsError) <= 2.0)
            assertTrue(abs(shortRes.centsError) <= 2.0)
        }
    }

    @Test
    fun failsClosedWithoutThrowingOnSilenceNanInfDcTooShortNoiseAndBadSampleRates() {
        // Silence
        assertUnvoicedStrict(detector.detect(ShortArray(2_048), 44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(FloatArray(2_048), 44_100), expectMinRms = true)

        // Constant DC offset
        assertUnvoicedStrict(detector.detect(FloatArray(2_048) { 0.45f }, 44_100), expectMinRms = true)

        // Below noise floor (-70 dB quiet sine)
        val quiet = FloatArray(2_048) { i ->
            (0.0003 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat()
        }
        val quietRes = detector.detect(quiet, 44_100)
        assertFalse(quietRes.isVoiced)
        assertEquals(0.0, quietRes.frequencyHz, 0.0)
        assertEquals(0.0, quietRes.confidence, 0.0)
        assertNull(quietRes.nearestMidi)

        // NaN / Infinity
        val nanBuf = FloatArray(2_048) { 0.2f }.also { it[512] = Float.NaN }
        val posInfBuf = FloatArray(2_048) { 0.2f }.also { it[100] = Float.POSITIVE_INFINITY }
        val negInfBuf = FloatArray(2_048) { 0.2f }.also { it[100] = Float.NEGATIVE_INFINITY }
        assertUnvoicedStrict(detector.detect(nanBuf, 44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(posInfBuf, 44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(negInfBuf, 44_100), expectMinRms = true)

        // Empty / too-short buffers
        assertUnvoicedStrict(detector.detect(ShortArray(0), 44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(FloatArray(0), 44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(FloatArray(256) { 0.5f }, 44_100), expectMinRms = true)

        // Invalid sample rates
        val validWave = FloatArray(2_048) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat() }
        assertUnvoicedStrict(detector.detect(validWave, 0), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(validWave, -44_100), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(validWave, 4_000), expectMinRms = true)
        assertUnvoicedStrict(detector.detect(validWave, 300_000), expectMinRms = true)

        // Deterministic aperiodic white noise at -15 dB must remain unvoiced
        var seed = 123456789L
        val noise = FloatArray(2_048) {
            seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
            val unit = (seed.toDouble() / 0xFFFFFFFFL.toDouble()) * 2.0 - 1.0
            (unit * 0.25).toFloat()
        }
        val noiseRes = detector.detect(noise, 44_100)
        assertFalse(noiseRes.isVoiced)
        assertEquals(0.0, noiseRes.frequencyHz, 0.0)
        assertEquals(0.0, noiseRes.confidence, 0.0)
    }

    private fun assertUnvoicedStrict(result: PitchFrameResult, expectMinRms: Boolean) {
        assertFalse(result.isVoiced)
        assertEquals(0.0, result.frequencyHz, 0.0)
        assertNull(result.nearestMidi)
        assertEquals("--", result.noteName)
        assertEquals(0.0, result.centsError, 0.0)
        assertEquals(0.0, result.confidence, 0.0)
        if (expectMinRms) {
            assertEquals(PitchFrameResult.MIN_RMS_DB, result.rmsDb, 1e-6)
        }
    }
}
