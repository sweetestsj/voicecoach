package com.voicecoach.core.progress

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VoiceFeel
import kotlin.math.abs

/**
 * Immutable Today vs. Baseline comparison snapshot produced by [ProgressComparisonEngine].
 */
data class ProgressComparisonSnapshot(
    val window: ComparisonWindow,
    val hasBenchmarks: Boolean,
    val hasBaselineComparison: Boolean,
    val currentBenchmarkTimestampMs: Long?,
    val baselineBenchmarkTimestampMs: Long?,
    val currentPitchErrorCents: Double?,
    val baselinePitchErrorCents: Double?,
    val pitchErrorDeltaCents: Double?,
    val currentStabilityPercent: Double?,
    val baselineStabilityPercent: Double?,
    val stabilityDeltaPercent: Double?,
    val currentRangeLabel: String,
    val baselineRangeLabel: String,
    val cleanTopDeltaSemitones: Int?,
    val freeVoiceSessionRatePercent: Double,
    val sessionsInWindow: Int,
    val currentStreakDays: Int,
    val totalCompletedSessions: Int,
    val baselineClipPath: String?,
    val baselineClipTimestampMs: Long?,
    val currentClipPath: String?,
    val currentClipTimestampMs: Long?,
)

/**
 * Pure deterministic Progress Coach comparison engine comparing Today (latest benchmark) against
 * 30 Days Ago, 90 Days Ago, or All-Time earliest using an explicit [nowEpochMs] timestamp.
 */
object ProgressComparisonEngine {
    const val MILLIS_PER_DAY: Long = 86_400_000L

    fun compare(
        nowEpochMs: Long,
        window: ComparisonWindow,
        benchmarks: List<BenchmarkHistoryRecord>,
        sessions: List<DailySessionRecord>,
    ): ProgressComparisonSnapshot {
        val safeNowMs = nowEpochMs.coerceAtLeast(0L)
        val sortedBenchmarks = benchmarks
            .filter { it.timestampEpochMs in 0L..safeNowMs }
            .sortedWith(compareBy<BenchmarkHistoryRecord> { it.timestampEpochMs }.thenBy { it.id })

        val current = sortedBenchmarks.lastOrNull()
        val baseline = selectBaseline(
            nowEpochMs = safeNowMs,
            window = window,
            sortedBenchmarks = sortedBenchmarks,
        )

        val currentPitch = current?.avgPitchErrorCents?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
        val baselinePitch = baseline?.avgPitchErrorCents?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
        val pitchDelta = if (currentPitch != null && baselinePitch != null) {
            currentPitch - baselinePitch
        } else {
            null
        }

        val currentStability = current?.holdStabilityPercent?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        val baselineStability = baseline?.holdStabilityPercent?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        val stabilityDelta = if (currentStability != null && baselineStability != null) {
            currentStability - baselineStability
        } else {
            null
        }

        val currentTop = current?.cleanTopMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        val baselineTop = baseline?.cleanTopMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        val cleanTopDelta = if (currentTop != null && baselineTop != null) {
            currentTop - baselineTop
        } else {
            null
        }

        val completedSessions = sessions
            .filter { it.completed && it.timestampEpochMs in 0L..safeNowMs }
        val windowDays = window.windowDays
        val windowStartMs = if (windowDays == null) {
            0L
        } else {
            (safeNowMs - windowDays.toLong() * MILLIS_PER_DAY).coerceAtLeast(0L)
        }
        val sessionsInWindowList = completedSessions.filter { it.timestampEpochMs >= windowStartMs }
        val checkInSessions = sessionsInWindowList.filter { it.voiceFeel != null }
        val freeRate = if (checkInSessions.isEmpty()) {
            0.0
        } else {
            (checkInSessions.count { it.voiceFeel == VoiceFeel.FELT_FREE }.toDouble() /
                checkInSessions.size.toDouble()) * 100.0
        }

        val streakDays = computeUtcStreakDays(
            nowEpochMs = safeNowMs,
            completedSessions = completedSessions,
        )

        val currentClip = current?.clipRelativePath?.takeIf { it.isNotBlank() }
        val baselineClip = baseline?.clipRelativePath?.takeIf { it.isNotBlank() }

        return ProgressComparisonSnapshot(
            window = window,
            hasBenchmarks = current != null,
            hasBaselineComparison = current != null && baseline != null,
            currentBenchmarkTimestampMs = current?.timestampEpochMs,
            baselineBenchmarkTimestampMs = baseline?.timestampEpochMs,
            currentPitchErrorCents = currentPitch,
            baselinePitchErrorCents = baselinePitch,
            pitchErrorDeltaCents = pitchDelta,
            currentStabilityPercent = currentStability,
            baselineStabilityPercent = baselineStability,
            stabilityDeltaPercent = stabilityDelta,
            currentRangeLabel = formatRangeLabel(current?.cleanLowMidi, currentTop),
            baselineRangeLabel = formatRangeLabel(baseline?.cleanLowMidi, baselineTop),
            cleanTopDeltaSemitones = cleanTopDelta,
            freeVoiceSessionRatePercent = freeRate,
            sessionsInWindow = sessionsInWindowList.size,
            currentStreakDays = streakDays,
            totalCompletedSessions = completedSessions.size,
            baselineClipPath = baselineClip,
            baselineClipTimestampMs = if (baselineClip != null) baseline?.timestampEpochMs else null,
            currentClipPath = currentClip,
            currentClipTimestampMs = if (currentClip != null) current?.timestampEpochMs else null,
        )
    }

    private fun selectBaseline(
        nowEpochMs: Long,
        window: ComparisonWindow,
        sortedBenchmarks: List<BenchmarkHistoryRecord>,
    ): BenchmarkHistoryRecord? {
        if (sortedBenchmarks.size < 2) return null
        val candidates = sortedBenchmarks.dropLast(1)
        val windowDays = window.windowDays ?: return candidates.first()

        val targetAnchorMs = (nowEpochMs - windowDays.toLong() * MILLIS_PER_DAY).coerceAtLeast(0L)
        return candidates.minWithOrNull(
            compareBy<BenchmarkHistoryRecord> { abs(it.timestampEpochMs - targetAnchorMs) }
                .thenBy { it.timestampEpochMs }
                .thenBy { it.id },
        )
    }

    private fun computeUtcStreakDays(
        nowEpochMs: Long,
        completedSessions: List<DailySessionRecord>,
    ): Int {
        if (completedSessions.isEmpty()) return 0
        val completedDays = HashSet<Long>(completedSessions.size)
        for (session in completedSessions) {
            completedDays += Math.floorDiv(session.timestampEpochMs, MILLIS_PER_DAY)
        }
        val todayDay = Math.floorDiv(nowEpochMs, MILLIS_PER_DAY)
        var cursorDay = when {
            completedDays.contains(todayDay) -> todayDay
            completedDays.contains(todayDay - 1L) -> todayDay - 1L
            else -> return 0
        }
        var streak = 0
        while (completedDays.contains(cursorDay)) {
            streak += 1
            cursorDay -= 1L
        }
        return streak
    }

    private fun formatRangeLabel(lowMidi: Int?, highMidi: Int?): String {
        val safeLow = lowMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        val safeHigh = highMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        return when {
            safeLow != null && safeHigh != null && safeLow <= safeHigh ->
                "${NoteMath.formatMidiNote(safeLow)}–${NoteMath.formatMidiNote(safeHigh)}"
            safeHigh != null -> "Top ${NoteMath.formatMidiNote(safeHigh)}"
            else -> "--"
        }
    }
}
