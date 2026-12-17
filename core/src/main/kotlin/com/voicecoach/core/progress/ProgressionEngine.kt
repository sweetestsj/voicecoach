package com.voicecoach.core.progress

import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel

/**
 * Deterministic progression output governing tolerance tightening, drill level,
 * safe +1 semitone upward range nudges, and tension/fatigue SOVT safety trims.
 */
data class ProgressionDecision(
    val currentBaseRange: VocalRange,
    val recommendedBaseRange: VocalRange,
    val todayEffectiveRange: VocalRange,
    val recommendedLevel: Int,
    val pitchToleranceCents: Double,
    val toleranceTier: Int,
    val topNoteNudgeSemitones: Int,
    val isSovtRecovery: Boolean,
    val consecutiveFeltFreeSessions: Int,
    val reasonSummary: String,
)

/**
 * Rule-based vocal progression engine.
 *
 * Enforces deterministic, medically conservative rules:
 * - Tightens pitch tolerance `±35¢` (Tier 1) → `±20¢` (Tier 2) → `±12¢` (Tier 3) only after
 *   sustained benchmark accuracy & stability across consecutive checks.
 * - Unlocks drill levels `Lv. 1 → Lv. 5` monotonically from completed tension-free sessions +
 *   benchmark readiness (enabling Eyes-Free Ear Checks at `Lv. 3..5`).
 * - Nudges `recommendedBaseRange.highMidi` upward by **at most 1 semitone at a time** ONLY after
 *   `>= 3` consecutive `FELT_FREE` sessions with no recent tension/fatigue.
 * - Immediately trims 2 semitones off `todayEffectiveRange` and activates `isSovtRecovery` (while
 *   suppressing all upward nudges/level unlocks) when the latest check-in is `SLIGHT_TENSION` or `TIRED`.
 */
object ProgressionEngine {
    const val TOLERANCE_TIER_1_CENTS: Double = 35.0
    const val TOLERANCE_TIER_2_CENTS: Double = 20.0
    const val TOLERANCE_TIER_3_CENTS: Double = 12.0
    const val CONSECUTIVE_FREE_SESSIONS_FOR_NUDGE: Int = 3
    const val SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING: Int = 2

    fun evaluate(
        baseRange: VocalRange = VocalRange.DEFAULT,
        currentLevel: Int = DailyRoutineSequencer.MIN_LEVEL,
        currentToleranceCents: Double = TOLERANCE_TIER_1_CENTS,
        sessions: List<DailySessionRecord> = emptyList(),
        benchmarks: List<BenchmarkHistoryRecord> = emptyList(),
    ): ProgressionDecision {
        val safeBaseRange = VocalRange.sanitized(
            lowMidi = baseRange.lowMidi,
            highMidi = baseRange.highMidi,
            passaggioMidi = baseRange.passaggioMidi,
        )
        val safeCurrentLevel = currentLevel.coerceIn(
            DailyRoutineSequencer.MIN_LEVEL,
            DailyRoutineSequencer.MAX_LEVEL,
        )
        val currentTier = tierForTolerance(currentToleranceCents)

        val completedSessions = sessions
            .filter { it.completed && it.timestampEpochMs >= 0L }
            .sortedWith(compareBy<DailySessionRecord> { it.timestampEpochMs }.thenBy { it.id })

        val validBenchmarks = benchmarks
            .filter {
                it.timestampEpochMs >= 0L &&
                    it.avgPitchErrorCents.isFinite() &&
                    it.avgPitchErrorCents >= 0.0 &&
                    it.holdStabilityPercent.isFinite()
            }
            .sortedWith(compareBy<BenchmarkHistoryRecord> { it.timestampEpochMs }.thenBy { it.id })

        val latestFeel = completedSessions.lastOrNull()?.voiceFeel
        val isSovtRecovery = latestFeel?.requiresSafetyTrim == true

        var consecutiveFree = 0
        for (idx in completedSessions.indices.reversed()) {
            if (completedSessions[idx].voiceFeel == VoiceFeel.FELT_FREE) {
                consecutiveFree += 1
            } else {
                break
            }
        }

        // 1. Pitch tolerance tightening (stepwise Tier 1 -> Tier 2 -> Tier 3, never during SOVT recovery)
        val nextTier = if (isSovtRecovery) {
            currentTier
        } else {
            evaluateNextToleranceTier(currentTier, validBenchmarks)
        }
        val nextToleranceCents = toleranceForTier(nextTier)

        // 2. Drill level unlock (Lv 1..5 monotonic, paused during SOVT recovery)
        val nextLevel = if (isSovtRecovery) {
            safeCurrentLevel
        } else {
            evaluateLevel(safeCurrentLevel, completedSessions, validBenchmarks)
        }

        // 3. Safe +1 semitone upward range nudge ONLY after >= 3 consecutive FELT_FREE sessions
        val canNudgeUp = !isSovtRecovery &&
            consecutiveFree >= CONSECUTIVE_FREE_SESSIONS_FOR_NUDGE &&
            safeBaseRange.highMidi < VocalRange.MAX_SUPPORTED_MIDI
        val nudgeSemitones = if (canNudgeUp) 1 else 0
        val recommendedBaseRange = if (nudgeSemitones > 0) {
            VocalRange.sanitized(
                lowMidi = safeBaseRange.lowMidi,
                highMidi = safeBaseRange.highMidi + nudgeSemitones,
            )
        } else {
            safeBaseRange
        }

        // 4. Today's effective range (2-semitone trim in SOVT recovery mode)
        val todayEffectiveRange = if (isSovtRecovery) {
            recommendedBaseRange.adaptedFor(latestFeel)
        } else {
            recommendedBaseRange
        }

        val reason = buildString {
            if (isSovtRecovery) {
                append("Prior ${latestFeel?.label}: 2-semitone safety trim to ${NoteMath.formatMidiNote(todayEffectiveRange.highMidi)} with SOVT recovery.")
            } else {
                if (nudgeSemitones > 0) {
                    append("+1 semitone top-note nudge to ${NoteMath.formatMidiNote(recommendedBaseRange.highMidi)} after $consecutiveFree tension-free sessions. ")
                }
                if (nextTier > currentTier) {
                    append("Pitch tolerance tightened to ±${nextToleranceCents.toInt()}¢. ")
                }
                if (nextLevel > safeCurrentLevel) {
                    append("Unlocked Drill Level $nextLevel.")
                }
                if (isEmpty()) {
                    append("Maintaining Level $nextLevel up to ${NoteMath.formatMidiNote(todayEffectiveRange.highMidi)} (±${nextToleranceCents.toInt()}¢).")
                }
            }
        }.trim()

        return ProgressionDecision(
            currentBaseRange = safeBaseRange,
            recommendedBaseRange = recommendedBaseRange,
            todayEffectiveRange = todayEffectiveRange,
            recommendedLevel = nextLevel,
            pitchToleranceCents = nextToleranceCents,
            toleranceTier = nextTier,
            topNoteNudgeSemitones = nudgeSemitones,
            isSovtRecovery = isSovtRecovery,
            consecutiveFeltFreeSessions = consecutiveFree,
            reasonSummary = reason,
        )
    }

    private fun tierForTolerance(toleranceCents: Double): Int {
        if (!toleranceCents.isFinite() || toleranceCents <= 0.0) return 1
        return when {
            toleranceCents <= TOLERANCE_TIER_3_CENTS + 0.5 -> 3
            toleranceCents <= TOLERANCE_TIER_2_CENTS + 0.5 -> 2
            else -> 1
        }
    }

    private fun toleranceForTier(tier: Int): Double = when (tier) {
        3 -> TOLERANCE_TIER_3_CENTS
        2 -> TOLERANCE_TIER_2_CENTS
        else -> TOLERANCE_TIER_1_CENTS
    }

    private fun evaluateNextToleranceTier(
        currentTier: Int,
        validBenchmarks: List<BenchmarkHistoryRecord>,
    ): Int {
        if (currentTier >= 3 || validBenchmarks.size < SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING) {
            return currentTier
        }
        val recent = validBenchmarks.takeLast(SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING)
        return when (currentTier) {
            1 -> {
                val meetsTier2 = recent.all {
                    it.avgPitchErrorCents <= TOLERANCE_TIER_2_CENTS &&
                        it.holdStabilityPercent >= 80.0
                }
                if (meetsTier2) 2 else 1
            }

            2 -> {
                val meetsTier3 = recent.all {
                    it.avgPitchErrorCents <= TOLERANCE_TIER_3_CENTS &&
                        it.holdStabilityPercent >= 88.0
                }
                if (meetsTier3) 3 else 2
            }

            else -> currentTier
        }
    }

    private fun evaluateLevel(
        currentLevel: Int,
        completedSessions: List<DailySessionRecord>,
        validBenchmarks: List<BenchmarkHistoryRecord>,
    ): Int {
        val totalCompleted = completedSessions.size
        val totalFree = completedSessions.count { it.voiceFeel == VoiceFeel.FELT_FREE }
        val latestBench = validBenchmarks.lastOrNull()

        var earned = 1
        if (totalCompleted >= 3 && totalFree >= 2) {
            earned = 2
        }
        if (totalCompleted >= 6 &&
            totalFree >= 4 &&
            latestBench != null &&
            latestBench.avgPitchErrorCents <= 28.0 &&
            latestBench.holdStabilityPercent >= 75.0
        ) {
            earned = 3
        }
        if (totalCompleted >= 12 &&
            totalFree >= 8 &&
            latestBench != null &&
            latestBench.avgPitchErrorCents <= 20.0 &&
            latestBench.holdStabilityPercent >= 82.0
        ) {
            earned = 4
        }
        if (totalCompleted >= 20 &&
            totalFree >= 14 &&
            latestBench != null &&
            latestBench.avgPitchErrorCents <= 14.0 &&
            latestBench.holdStabilityPercent >= 88.0
        ) {
            earned = 5
        }
        return maxOf(currentLevel, earned).coerceIn(
            DailyRoutineSequencer.MIN_LEVEL,
            DailyRoutineSequencer.MAX_LEVEL,
        )
    }
}
