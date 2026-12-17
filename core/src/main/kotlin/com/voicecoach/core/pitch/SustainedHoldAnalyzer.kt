package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Result of the 5-second sustained note hold benchmark stage.
 */
data class SustainedHoldResult(
    val targetMidi: Int,
    val targetNoteName: String,
    val stabilityPercent: Double,
    val onsetScoopCents: Double,
    val hasOnsetScoop: Boolean,
    val flatDriftCents: Double,
    val hasFlatDrift: Boolean,
    val voicedFrameCount: Int,
    val totalFrameCount: Int,
    val isValid: Boolean,
)

/**
 * Evaluates a sustained note hold for pitch stability, onset scoop (starting flat during the
 * initial onset before pulling up to pitch), and late flat drift (gradual downward pitch sag).
 */
object SustainedHoldAnalyzer {
    const val DEFAULT_TOLERANCE_CENTS: Double = 25.0
    const val DEFAULT_SCOOP_THRESHOLD_CENTS: Double = 25.0
    const val DEFAULT_DRIFT_THRESHOLD_CENTS: Double = 20.0
    private const val MIN_FRAMES_FOR_TREND: Int = 6

    fun analyze(
        targetMidi: Int,
        frames: List<PitchFrameResult>,
        toleranceCents: Double = DEFAULT_TOLERANCE_CENTS,
        scoopThresholdCents: Double = DEFAULT_SCOOP_THRESHOLD_CENTS,
        driftThresholdCents: Double = DEFAULT_DRIFT_THRESHOLD_CENTS,
    ): SustainedHoldResult {
        if (targetMidi !in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI || frames.isEmpty()) {
            return invalidResult(targetMidi, frames.size)
        }

        val safeTolerance = toleranceCents
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(1.0, 200.0)
            ?: DEFAULT_TOLERANCE_CENTS
        val safeScoopThreshold = scoopThresholdCents
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(5.0, 200.0)
            ?: DEFAULT_SCOOP_THRESHOLD_CENTS
        val safeDriftThreshold = driftThresholdCents
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(5.0, 200.0)
            ?: DEFAULT_DRIFT_THRESHOLD_CENTS

        val targetHz = NoteMath.midiToHz(targetMidi)
        val voicedCents = ArrayList<Double>(frames.size)
        var onPitchCount = 0

        for (frame in frames) {
            if (!frame.isVoiced || !frame.frequencyHz.isFinite() || frame.frequencyHz <= 0.0) continue
            val cents = NoteMath.centsBetween(actualHz = frame.frequencyHz, referenceHz = targetHz)
                ?: continue
            voicedCents += cents
            if (abs(cents) <= safeTolerance) {
                onPitchCount += 1
            }
        }

        val voicedCount = voicedCents.size
        if (voicedCount == 0) {
            return invalidResult(targetMidi, frames.size)
        }

        val stabilityPercent = ((onPitchCount.toDouble() / voicedCount.toDouble()) * 100.0)
            .coerceIn(0.0, 100.0)

        if (voicedCount < MIN_FRAMES_FOR_TREND) {
            return SustainedHoldResult(
                targetMidi = targetMidi,
                targetNoteName = NoteMath.formatMidiNote(targetMidi),
                stabilityPercent = stabilityPercent,
                onsetScoopCents = 0.0,
                hasOnsetScoop = false,
                flatDriftCents = 0.0,
                hasFlatDrift = false,
                voicedFrameCount = voicedCount,
                totalFrameCount = frames.size,
                isValid = true,
            )
        }

        // Onset scoop: compare initial onset window (~15%) against settled middle body (~20%..70%).
        val onsetEnd = (voicedCount * 0.15).roundToInt().coerceIn(2, voicedCount / 3)
        val bodyStart = (voicedCount * 0.20).roundToInt().coerceIn(onsetEnd, voicedCount - 2)
        val bodyEnd = (voicedCount * 0.70).roundToInt().coerceIn(bodyStart + 1, voicedCount)
        val onsetMean = voicedCents.subList(0, onsetEnd).average()
        val settledBodyMean = voicedCents.subList(bodyStart, bodyEnd).average()
        val onsetScoopCents = (settledBodyMean - onsetMean).coerceAtLeast(0.0)
        val hasOnsetScoop = onsetScoopCents >= safeScoopThreshold && onsetMean < -10.0

        // Flat drift: compare settled early/mid hold (~20%..60%) against late hold (~70%..100%).
        val earlyMidEnd = (voicedCount * 0.60).roundToInt().coerceIn(bodyStart + 1, voicedCount - 1)
        val lateStart = (voicedCount * 0.70).roundToInt().coerceIn(earlyMidEnd, voicedCount - 1)
        val earlyMidMean = voicedCents.subList(bodyStart, earlyMidEnd).average()
        val lateMean = voicedCents.subList(lateStart, voicedCount).average()
        val flatDriftCents = (earlyMidMean - lateMean).coerceAtLeast(0.0)
        val hasFlatDrift = flatDriftCents >= safeDriftThreshold

        return SustainedHoldResult(
            targetMidi = targetMidi,
            targetNoteName = NoteMath.formatMidiNote(targetMidi),
            stabilityPercent = stabilityPercent,
            onsetScoopCents = onsetScoopCents,
            hasOnsetScoop = hasOnsetScoop,
            flatDriftCents = flatDriftCents,
            hasFlatDrift = hasFlatDrift,
            voicedFrameCount = voicedCount,
            totalFrameCount = frames.size,
            isValid = true,
        )
    }

    private fun invalidResult(targetMidi: Int, totalCount: Int): SustainedHoldResult = SustainedHoldResult(
        targetMidi = targetMidi,
        targetNoteName = NoteMath.formatMidiNote(targetMidi),
        stabilityPercent = 0.0,
        onsetScoopCents = 0.0,
        hasOnsetScoop = false,
        flatDriftCents = 0.0,
        hasFlatDrift = false,
        voicedFrameCount = 0,
        totalFrameCount = totalCount,
        isValid = false,
    )
}
