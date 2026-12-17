package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import kotlin.math.abs

/**
 * Pairs a target MIDI note with the detected [PitchFrameResult] captured while singing it.
 */
data class TargetPitchFrame(
    val targetMidi: Int,
    val frame: PitchFrameResult,
)

/**
 * Per-note accuracy summary inside a [ScaleAccuracyResult].
 */
data class NoteAccuracyResult(
    val targetMidi: Int,
    val noteName: String,
    val avgAbsCentsError: Double,
    val signedMeanCentsError: Double,
    val voicedFrameCount: Int,
)

/**
 * Result of the 5-tone scale pitch accuracy benchmark stage.
 */
data class ScaleAccuracyResult(
    val avgAbsCentsError: Double,
    val voicedFrameCount: Int,
    val totalFrameCount: Int,
    val perNoteBreakdown: List<NoteAccuracyResult>,
    val isValid: Boolean,
)

/**
 * Evaluates pitch accuracy across the 5-tone scale stage of the Weekly Benchmark Check.
 * Computes signed/absolute error against each frame's `targetMidi` and fails closed on
 * empty or completely unvoiced input.
 */
object ScaleAccuracyAnalyzer {
    fun analyze(frames: List<TargetPitchFrame>): ScaleAccuracyResult {
        if (frames.isEmpty()) {
            return ScaleAccuracyResult(
                avgAbsCentsError = 0.0,
                voicedFrameCount = 0,
                totalFrameCount = 0,
                perNoteBreakdown = emptyList(),
                isValid = false,
            )
        }

        val perNoteErrors = LinkedHashMap<Int, MutableList<Double>>()
        var totalAbsError = 0.0
        var voicedCount = 0

        for (entry in frames) {
            val targetMidi = entry.targetMidi
            val frame = entry.frame
            if (targetMidi !in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI) continue
            if (!frame.isVoiced || !frame.frequencyHz.isFinite() || frame.frequencyHz <= 0.0) continue

            val targetHz = NoteMath.midiToHz(targetMidi)
            val signedCents = NoteMath.centsBetween(actualHz = frame.frequencyHz, referenceHz = targetHz)
                ?: continue

            voicedCount += 1
            totalAbsError += abs(signedCents)
            perNoteErrors.getOrPut(targetMidi) { mutableListOf() }.add(signedCents)
        }

        if (voicedCount == 0) {
            return ScaleAccuracyResult(
                avgAbsCentsError = 0.0,
                voicedFrameCount = 0,
                totalFrameCount = frames.size,
                perNoteBreakdown = emptyList(),
                isValid = false,
            )
        }

        val breakdown = perNoteErrors.entries.map { (midi, errors) ->
            val count = errors.size
            NoteAccuracyResult(
                targetMidi = midi,
                noteName = NoteMath.formatMidiNote(midi),
                avgAbsCentsError = errors.sumOf { abs(it) } / count.toDouble(),
                signedMeanCentsError = errors.sum() / count.toDouble(),
                voicedFrameCount = count,
            )
        }

        return ScaleAccuracyResult(
            avgAbsCentsError = totalAbsError / voicedCount.toDouble(),
            voicedFrameCount = voicedCount,
            totalFrameCount = frames.size,
            perNoteBreakdown = breakdown,
            isValid = true,
        )
    }
}
