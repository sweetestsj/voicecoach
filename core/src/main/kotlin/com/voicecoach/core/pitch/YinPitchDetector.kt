package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.synth.WarmPianoSynth
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/**
 * Single analyzed pitch frame produced by [YinPitchDetector].
 */
@Serializable
data class PitchFrameResult(
    val isVoiced: Boolean,
    val frequencyHz: Double,
    val nearestMidi: Int?,
    val noteName: String,
    val centsError: Double,
    val confidence: Double,
    val rmsDb: Double,
) {
    companion object {
        const val MIN_RMS_DB: Double = -120.0
        const val MAX_RMS_DB: Double = 0.0

        fun unvoiced(rmsDb: Double = MIN_RMS_DB): PitchFrameResult = PitchFrameResult(
            isVoiced = false,
            frequencyHz = 0.0,
            nearestMidi = null,
            noteName = "--",
            centsError = 0.0,
            confidence = 0.0,
            rmsDb = rmsDb.takeIf { it.isFinite() }?.coerceIn(MIN_RMS_DB, MAX_RMS_DB) ?: MIN_RMS_DB,
        )
    }
}

/**
 * Pure-Kotlin YIN pitch detector (difference function + cumulative mean normalized difference +
 * absolute threshold + parabolic interpolation) tuned for singing voice (`E2 ≈ 82.4 Hz` to `C6 ≈ 1046.5 Hz`).
 *
 * Strictly fail-closed: returns [PitchFrameResult.unvoiced] on silence, below-noise-floor RMS,
 * `NaN`/`Infinity` samples, empty/too-short buffers, or invalid sample rates without throwing.
 */
class YinPitchDetector(
    minFrequencyHz: Double = DEFAULT_MIN_FREQUENCY_HZ,
    maxFrequencyHz: Double = DEFAULT_MAX_FREQUENCY_HZ,
    threshold: Double = DEFAULT_THRESHOLD,
    noiseFloorRmsDb: Double = DEFAULT_NOISE_FLOOR_RMS_DB,
) {
    val minFrequencyHz: Double = minFrequencyHz
        .takeIf { it.isFinite() && it > 10.0 }
        ?.coerceIn(20.0, 500.0)
        ?: DEFAULT_MIN_FREQUENCY_HZ

    val maxFrequencyHz: Double = maxFrequencyHz
        .takeIf { it.isFinite() && it > this.minFrequencyHz }
        ?.coerceIn(this.minFrequencyHz + 10.0, 4_000.0)
        ?: DEFAULT_MAX_FREQUENCY_HZ

    val threshold: Double = threshold
        .takeIf { it.isFinite() }
        ?.coerceIn(0.01, 0.99)
        ?: DEFAULT_THRESHOLD

    val noiseFloorRmsDb: Double = noiseFloorRmsDb
        .takeIf { it.isFinite() }
        ?.coerceIn(PitchFrameResult.MIN_RMS_DB, -5.0)
        ?: DEFAULT_NOISE_FLOOR_RMS_DB

    fun detect(
        samples: ShortArray,
        sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
    ): PitchFrameResult {
        if (samples.isEmpty() || sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
            return PitchFrameResult.unvoiced()
        }
        val normalized = DoubleArray(samples.size) { i -> samples[i].toDouble() / SHORT_SCALE }
        return detectNormalized(normalized, sampleRateHz)
    }

    fun detect(
        samples: FloatArray,
        sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
    ): PitchFrameResult {
        if (samples.isEmpty() || sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
            return PitchFrameResult.unvoiced()
        }
        val normalized = DoubleArray(samples.size)
        for (i in samples.indices) {
            val v = samples[i].toDouble()
            if (!v.isFinite()) {
                return PitchFrameResult.unvoiced()
            }
            normalized[i] = v
        }
        return detectNormalized(normalized, sampleRateHz)
    }

    private fun detectNormalized(
        samples: DoubleArray,
        sampleRateHz: Int,
    ): PitchFrameResult {
        val minSamplesForWindow = maxOf(MIN_SAMPLES_FLOOR, (sampleRateHz * MIN_WINDOW_SECONDS).roundToInt())
        if (samples.size < minSamplesForWindow) {
            return PitchFrameResult.unvoiced()
        }

        val minPeriod = floor(sampleRateHz.toDouble() / maxFrequencyHz).toInt().coerceAtLeast(2)
        val maxPeriod = ceil(sampleRateHz.toDouble() / minFrequencyHz).toInt()
        val halfWindow = samples.size / 2
        val tauMax = minOf(maxPeriod, halfWindow - 1)
        if (tauMax < minPeriod + 2) {
            return PitchFrameResult.unvoiced()
        }

        // Mean-centered AC RMS so constant DC bias fails closed as unvoiced silence (-120 dB).
        var sum = 0.0
        for (v in samples) {
            sum += v
        }
        val mean = sum / samples.size.toDouble()
        var sumSq = 0.0
        for (v in samples) {
            val centered = v - mean
            sumSq += centered * centered
        }
        val rms = sqrt(sumSq / samples.size.toDouble())
        if (!rms.isFinite() || rms <= 1e-6) {
            return PitchFrameResult.unvoiced()
        }
        val rmsDb = (20.0 * log10(rms)).coerceIn(PitchFrameResult.MIN_RMS_DB, PitchFrameResult.MAX_RMS_DB)
        if (rmsDb < noiseFloorRmsDb) {
            return PitchFrameResult.unvoiced(rmsDb)
        }

        // Step 1 & 2: Difference function + Cumulative Mean Normalized Difference (CMND).
        val cmnd = DoubleArray(tauMax + 1)
        cmnd[0] = 1.0
        var runningSum = 0.0
        for (tau in 1..tauMax) {
            var diffSum = 0.0
            for (j in 0 until halfWindow) {
                val delta = samples[j] - samples[j + tau]
                diffSum += delta * delta
            }
            runningSum += diffSum
            cmnd[tau] = if (runningSum <= 0.0) {
                1.0
            } else {
                (diffSum * tau.toDouble()) / runningSum
            }
        }

        // Step 3: First valley below absolute threshold within [minPeriod, tauMax - 1].
        var tauEstimate = -1
        var tau = minPeriod
        while (tau < tauMax) {
            if (cmnd[tau] < threshold) {
                while (tau + 1 < tauMax && cmnd[tau + 1] < cmnd[tau]) {
                    tau += 1
                }
                tauEstimate = tau
                break
            }
            tau += 1
        }
        if (tauEstimate < minPeriod || tauEstimate >= tauMax) {
            return PitchFrameResult.unvoiced(rmsDb)
        }

        val confidence = (1.0 - cmnd[tauEstimate]).coerceIn(0.0, 1.0)

        // Step 4: Parabolic interpolation around cmnd[tauEstimate].
        val s0 = cmnd[tauEstimate - 1]
        val s1 = cmnd[tauEstimate]
        val s2 = cmnd[tauEstimate + 1]
        val denominator = 2.0 * (s0 - 2.0 * s1 + s2)
        val shift = if (denominator > 1e-12) {
            ((s0 - s2) / denominator).coerceIn(-0.5, 0.5)
        } else {
            0.0
        }
        val betterTau = tauEstimate.toDouble() + shift
        if (!betterTau.isFinite() || betterTau <= 0.0) {
            return PitchFrameResult.unvoiced(rmsDb)
        }

        val frequencyHz = sampleRateHz.toDouble() / betterTau
        if (!frequencyHz.isFinite() || frequencyHz < minFrequencyHz || frequencyHz > maxFrequencyHz) {
            return PitchFrameResult.unvoiced(rmsDb)
        }

        val nearest = NoteMath.nearestNote(frequencyHz) ?: return PitchFrameResult.unvoiced(rmsDb)
        return PitchFrameResult(
            isVoiced = true,
            frequencyHz = frequencyHz,
            nearestMidi = nearest.midi,
            noteName = nearest.noteName,
            centsError = nearest.centsError,
            confidence = confidence,
            rmsDb = rmsDb,
        )
    }

    companion object {
        const val MIN_SAMPLE_RATE_HZ: Int = WarmPianoSynth.MIN_SAMPLE_RATE_HZ
        const val MAX_SAMPLE_RATE_HZ: Int = WarmPianoSynth.MAX_SAMPLE_RATE_HZ
        const val DEFAULT_MIN_FREQUENCY_HZ: Double = 70.0
        const val DEFAULT_MAX_FREQUENCY_HZ: Double = 1_200.0
        const val DEFAULT_THRESHOLD: Double = 0.15
        const val DEFAULT_NOISE_FLOOR_RMS_DB: Double = -55.0

        private const val SHORT_SCALE: Double = 32_768.0
        private const val MIN_SAMPLES_FLOOR: Int = 64
        private const val MIN_WINDOW_SECONDS: Double = 0.010
    }
}
