package com.voicecoach.core.synth

import com.voicecoach.core.music.NoteEvent
import com.voicecoach.core.music.NoteMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Deterministic pure-Kotlin warm electric-piano PCM synthesizer.
 *
 * Generates anti-click, zero-clipping float (`[-1.0, 1.0]`) and 16-bit signed PCM (`ShortArray`)
 * waveforms with warm decaying harmonic overtones and smooth ADSR envelopes. Fails closed to
 * empty arrays on invalid/non-finite/zero/negative inputs without throwing.
 */
object WarmPianoSynth {
    const val DEFAULT_SAMPLE_RATE_HZ: Int = 44_100
    const val MIN_SAMPLE_RATE_HZ: Int = 8_000
    const val MAX_SAMPLE_RATE_HZ: Int = 192_000
    const val MAX_BUFFER_DURATION_MS: Int = 300_000

    private const val MASTER_HEADROOM: Double = 0.78
    private const val TWO_PI: Double = 2.0 * PI

    // Electric piano partial weights and exponential damping rates (higher harmonics decay faster).
    private val PIANO_HARMONICS = doubleArrayOf(1.00, 0.36, 0.16, 0.07, 0.03)
    private val PIANO_DECAY_RATES = doubleArrayOf(1.15, 2.20, 3.60, 5.20, 7.00)

    // Bell-like harmonic profile for Eyes-Free Ear Check target chimes.
    private val CHIME_HARMONICS = doubleArrayOf(1.00, 0.42, 0.14)
    private val CHIME_DECAY_RATES = doubleArrayOf(2.40, 4.20, 6.50)

    fun synthesizeNoteFloat(
        frequencyHz: Double,
        durationMs: Int,
        velocity: Double = 0.85,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): FloatArray {
        return synthesizeVoice(
            frequencyHz = frequencyHz,
            durationMs = durationMs,
            velocity = velocity,
            sampleRateHz = sampleRateHz,
            harmonics = PIANO_HARMONICS,
            decayRates = PIANO_DECAY_RATES,
            attackMs = 10.0,
            releaseMs = 30.0,
            sustainFloor = 0.42,
        )
    }

    fun synthesizeNotePcm(
        frequencyHz: Double,
        durationMs: Int,
        velocity: Double = 0.85,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): ShortArray = floatToPcm16(
        synthesizeNoteFloat(
            frequencyHz = frequencyHz,
            durationMs = durationMs,
            velocity = velocity,
            sampleRateHz = sampleRateHz,
        ),
    )

    fun synthesizeChimeFloat(
        frequencyHz: Double,
        durationMs: Int = 900,
        velocity: Double = 0.85,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): FloatArray {
        return synthesizeVoice(
            frequencyHz = frequencyHz,
            durationMs = durationMs,
            velocity = velocity,
            sampleRateHz = sampleRateHz,
            harmonics = CHIME_HARMONICS,
            decayRates = CHIME_DECAY_RATES,
            attackMs = 6.0,
            releaseMs = 45.0,
            sustainFloor = 0.15,
        )
    }

    fun synthesizeChimePcm(
        frequencyHz: Double,
        durationMs: Int = 900,
        velocity: Double = 0.85,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): ShortArray = floatToPcm16(
        synthesizeChimeFloat(
            frequencyHz = frequencyHz,
            durationMs = durationMs,
            velocity = velocity,
            sampleRateHz = sampleRateHz,
        ),
    )

    fun synthesizeSilencePcm(
        durationMs: Int,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): ShortArray {
        val count = computeSampleCount(durationMs, sampleRateHz)
        return ShortArray(count)
    }

    fun synthesizeSequencePcm(
        events: List<NoteEvent>,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    ): ShortArray {
        if (events.isEmpty() || sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
            return ShortArray(0)
        }
        val chunks = ArrayList<ShortArray>(events.size)
        var totalSamples = 0L
        for (event in events) {
            val chunk = when {
                event.durationMs <= 0 -> ShortArray(0)
                event.midiNote == null -> synthesizeSilencePcm(event.durationMs, sampleRateHz)
                event.isChime -> synthesizeChimePcm(
                    frequencyHz = NoteMath.midiToHz(event.midiNote),
                    durationMs = event.durationMs,
                    velocity = event.velocity,
                    sampleRateHz = sampleRateHz,
                )
                else -> synthesizeNotePcm(
                    frequencyHz = NoteMath.midiToHz(event.midiNote),
                    durationMs = event.durationMs,
                    velocity = event.velocity,
                    sampleRateHz = sampleRateHz,
                )
            }
            if (chunk.isNotEmpty()) {
                if (totalSamples + chunk.size > MAX_BUFFER_DURATION_MS.toLong() * sampleRateHz / 1000L) {
                    break
                }
                chunks += chunk
                totalSamples += chunk.size
            }
        }
        val output = ShortArray(totalSamples.toInt())
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(output, destinationOffset = offset)
            offset += chunk.size
        }
        return output
    }

    fun floatToPcm16(samples: FloatArray): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val v = samples[i]
            val clamped = if (v.isFinite()) v.coerceIn(-1.0f, 1.0f) else 0.0f
            out[i] = (clamped * Short.MAX_VALUE.toFloat())
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    private fun synthesizeVoice(
        frequencyHz: Double,
        durationMs: Int,
        velocity: Double,
        sampleRateHz: Int,
        harmonics: DoubleArray,
        decayRates: DoubleArray,
        attackMs: Double,
        releaseMs: Double,
        sustainFloor: Double,
    ): FloatArray {
        if (!frequencyHz.isFinite() || frequencyHz <= 0.0) return FloatArray(0)
        if (!velocity.isFinite() || velocity <= 0.0) return FloatArray(0)
        if (sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) return FloatArray(0)
        if (frequencyHz >= sampleRateHz * 0.5) return FloatArray(0)

        val totalSamples = computeSampleCount(durationMs, sampleRateHz)
        if (totalSamples <= 0) return FloatArray(0)
        if (totalSamples == 1) return FloatArray(1)

        val safeVelocity = velocity.coerceIn(0.0, 1.0)
        val nyquistLimit = sampleRateHz * 0.48
        var activeWeightSum = 0.0
        for (h in harmonics.indices) {
            val harmonicHz = frequencyHz * (h + 1)
            if (harmonicHz < nyquistLimit) {
                activeWeightSum += harmonics[h]
            }
        }
        if (activeWeightSum <= 0.0) return FloatArray(totalSamples)

        val normFactor = (MASTER_HEADROOM * safeVelocity) / activeWeightSum
        val attackSamples = minOf((attackMs * sampleRateHz / 1000.0).roundToInt().coerceAtLeast(1), totalSamples / 3)
        val releaseSamples = minOf((releaseMs * sampleRateHz / 1000.0).roundToInt().coerceAtLeast(1), totalSamples / 3)

        val out = FloatArray(totalSamples)
        val invSampleRate = 1.0 / sampleRateHz.toDouble()

        for (i in 0 until totalSamples) {
            val t = i * invSampleRate

            // Raised-cosine anti-click attack (starts strictly at 0.0) and release (ends strictly at 0.0).
            val attackGain = if (attackSamples > 0 && i < attackSamples) {
                0.5 * (1.0 - cos(PI * i.toDouble() / attackSamples.toDouble()))
            } else {
                1.0
            }
            val distFromEnd = totalSamples - 1 - i
            val releaseGain = if (releaseSamples > 0 && distFromEnd < releaseSamples) {
                0.5 * (1.0 - cos(PI * distFromEnd.toDouble() / releaseSamples.toDouble()))
            } else {
                1.0
            }

            var sum = 0.0
            for (h in harmonics.indices) {
                val harmonicNumber = h + 1
                val harmonicHz = frequencyHz * harmonicNumber
                if (harmonicHz >= nyquistLimit) break

                val bodyDecay = sustainFloor + (1.0 - sustainFloor) * exp(-decayRates[h] * t)
                val phase = TWO_PI * harmonicHz * t
                sum += harmonics[h] * bodyDecay * sin(phase)
            }

            val sample = (sum * normFactor * attackGain * releaseGain).coerceIn(-1.0, 1.0)
            out[i] = sample.toFloat()
        }
        return out
    }

    private fun computeSampleCount(durationMs: Int, sampleRateHz: Int): Int {
        if (durationMs <= 0 || durationMs > MAX_BUFFER_DURATION_MS) return 0
        if (sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) return 0
        val count = (durationMs.toLong() * sampleRateHz.toLong()) / 1000L
        return if (count in 1L..Int.MAX_VALUE.toLong()) count.toInt() else 0
    }
}
