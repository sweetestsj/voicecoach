package com.voicecoach.core.progress

import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.state.BenchmarkSummary
import kotlinx.serialization.Serializable

/**
 * Completed or attempted Drive Mode vocal session record.
 */
@Serializable
data class DailySessionRecord(
    val id: String,
    val timestampEpochMs: Long,
    val level: Int,
    val effectiveLowMidi: Int,
    val effectiveHighMidi: Int,
    val completed: Boolean,
    val voiceFeel: VoiceFeel? = null,
    val wasSovtRecovery: Boolean = false,
)

/**
 * Persisted Weekly Benchmark measurement record.
 */
@Serializable
data class BenchmarkHistoryRecord(
    val id: String,
    val timestampEpochMs: Long,
    val avgPitchErrorCents: Double,
    val holdStabilityPercent: Double,
    val onsetScoopCents: Double,
    val hasOnsetScoop: Boolean,
    val flatDriftCents: Double,
    val hasFlatDrift: Boolean,
    val cleanLowMidi: Int?,
    val cleanTopMidi: Int?,
    val strainedAtMidi: Int?,
    val clipRelativePath: String? = null,
    val clipPitchTrace: List<PitchFrameResult> = emptyList(),
) {
    companion object {
        fun fromSummary(
            id: String,
            summary: BenchmarkSummary,
            cleanLowMidi: Int?,
            clipRelativePath: String? = null,
        ): BenchmarkHistoryRecord = BenchmarkHistoryRecord(
            id = id,
            timestampEpochMs = summary.timestampEpochMs,
            avgPitchErrorCents = summary.avgPitchErrorCents,
            holdStabilityPercent = summary.holdStabilityPercent,
            onsetScoopCents = summary.onsetScoopCents,
            hasOnsetScoop = summary.hasOnsetScoop,
            flatDriftCents = summary.flatDriftCents,
            hasFlatDrift = summary.hasFlatDrift,
            cleanLowMidi = cleanLowMidi,
            cleanTopMidi = summary.cleanTopMidi,
            strainedAtMidi = summary.strainedAtMidi,
            clipRelativePath = clipRelativePath,
            clipPitchTrace = summary.clipPitchTrace,
        )
    }
}

/**
 * Historical comparison windows supported by [ProgressComparisonEngine].
 */
enum class ComparisonWindow(val windowDays: Int?) {
    DAYS_30(30),
    DAYS_90(90),
    ALL_TIME(null),
}
