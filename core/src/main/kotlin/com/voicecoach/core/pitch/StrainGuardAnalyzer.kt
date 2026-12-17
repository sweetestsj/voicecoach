package com.voicecoach.core.pitch

import com.voicecoach.core.music.NoteMath
import kotlin.math.abs

/**
 * Per-note acoustic + pitch evaluation for the RMS dB Strain Guard stage.
 */
data class StrainGuardNoteReport(
    val targetMidi: Int,
    val noteName: String,
    val rmsDb: Double,
    val deltaFromBaselineDb: Double,
    val onPitchRatio: Double,
    val isOnPitch: Boolean,
    val isStrained: Boolean,
)

/**
 * Result of the Clean Top Note (RMS dB Strain Guard) ascending scale benchmark stage.
 */
data class StrainGuardResult(
    val baselineDb: Double,
    val cleanTopMidi: Int?,
    val cleanTopNoteName: String,
    val strainedAtMidi: Int?,
    val strainedAtNoteName: String?,
    val noteReports: List<StrainGuardNoteReport>,
    val isValid: Boolean,
)

/**
 * Evaluates ascending scale frames for the highest on-pitch note sung comfortably without a
 * sharp RMS dB spike (`rmsDb - baselineDb > maxCleanDbJump`) indicating vocal pushing/strain.
 */
object StrainGuardAnalyzer {
    const val DEFAULT_TOLERANCE_CENTS: Double = 35.0
    const val DEFAULT_MAX_CLEAN_DB_JUMP: Double = 8.0
    private const val MIN_ON_PITCH_RATIO: Double = 0.5

    fun analyze(
        frames: List<TargetPitchFrame>,
        toleranceCents: Double = DEFAULT_TOLERANCE_CENTS,
        maxCleanDbJump: Double = DEFAULT_MAX_CLEAN_DB_JUMP,
    ): StrainGuardResult {
        if (frames.isEmpty()) {
            return invalidResult()
        }

        val safeTolerance = toleranceCents
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(1.0, 200.0)
            ?: DEFAULT_TOLERANCE_CENTS
        val safeMaxJumpDb = maxCleanDbJump
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(1.0, 40.0)
            ?: DEFAULT_MAX_CLEAN_DB_JUMP

        val grouped = LinkedHashMap<Int, MutableList<PitchFrameResult>>()
        for (entry in frames) {
            val midi = entry.targetMidi
            val frame = entry.frame
            if (midi !in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI) continue
            if (!frame.isVoiced || !frame.frequencyHz.isFinite() || frame.frequencyHz <= 0.0) continue
            if (!frame.rmsDb.isFinite()) continue
            grouped.getOrPut(midi) { mutableListOf() }.add(frame)
        }

        if (grouped.isEmpty()) {
            return invalidResult()
        }

        val sortedNotes = grouped.entries
            .sortedBy { it.key }
            .map { (midi, noteFrames) ->
                val targetHz = NoteMath.midiToHz(midi)
                var onPitchCount = 0
                val rmsValues = ArrayList<Double>(noteFrames.size)
                for (f in noteFrames) {
                    val cents = NoteMath.centsBetween(actualHz = f.frequencyHz, referenceHz = targetHz)
                    if (cents != null && abs(cents) <= safeTolerance) {
                        onPitchCount += 1
                    }
                    rmsValues += f.rmsDb
                }
                val onPitchRatio = onPitchCount.toDouble() / noteFrames.size.toDouble()
                NoteAggregate(
                    midi = midi,
                    rmsDb = median(rmsValues),
                    onPitchRatio = onPitchRatio,
                    isOnPitch = onPitchRatio >= MIN_ON_PITCH_RATIO,
                )
            }

        val baselinePoolSource = sortedNotes.filter { it.isOnPitch }.ifEmpty { sortedNotes }
        val baselineCount = maxOf(1, baselinePoolSource.size / 2)
        val baselineDb = median(baselinePoolSource.take(baselineCount).map { it.rmsDb })

        var cleanTopMidi: Int? = null
        var strainedAtMidi: Int? = null
        var hitStrainCeiling = false
        val reports = ArrayList<StrainGuardNoteReport>(sortedNotes.size)

        for (note in sortedNotes) {
            val deltaDb = note.rmsDb - baselineDb
            val isStrained = deltaDb > safeMaxJumpDb
            if (isStrained) {
                if (strainedAtMidi == null) {
                    strainedAtMidi = note.midi
                }
                hitStrainCeiling = true
            } else if (!hitStrainCeiling && note.isOnPitch) {
                cleanTopMidi = note.midi
            }

            reports += StrainGuardNoteReport(
                targetMidi = note.midi,
                noteName = NoteMath.formatMidiNote(note.midi),
                rmsDb = note.rmsDb,
                deltaFromBaselineDb = deltaDb,
                onPitchRatio = note.onPitchRatio,
                isOnPitch = note.isOnPitch,
                isStrained = isStrained,
            )
        }

        return StrainGuardResult(
            baselineDb = baselineDb,
            cleanTopMidi = cleanTopMidi,
            cleanTopNoteName = cleanTopMidi?.let { NoteMath.formatMidiNote(it) } ?: "--",
            strainedAtMidi = strainedAtMidi,
            strainedAtNoteName = strainedAtMidi?.let { NoteMath.formatMidiNote(it) },
            noteReports = reports,
            isValid = cleanTopMidi != null,
        )
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return PitchFrameResult.MIN_RMS_DB
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    private fun invalidResult(): StrainGuardResult = StrainGuardResult(
        baselineDb = PitchFrameResult.MIN_RMS_DB,
        cleanTopMidi = null,
        cleanTopNoteName = "--",
        strainedAtMidi = null,
        strainedAtNoteName = null,
        noteReports = emptyList(),
        isValid = false,
    )

    private data class NoteAggregate(
        val midi: Int,
        val rmsDb: Double,
        val onPitchRatio: Double,
        val isOnPitch: Boolean,
    )
}
