package com.voicecoach.core.progress

import com.voicecoach.core.music.NoteMath
import kotlin.math.roundToInt

/**
 * Generates deterministic, ~10-second spoken coach intros (`<= ~35 words`, zero LLM/network)
 * summarizing 30-day vocal progress and today's level, top note, and vocal focus.
 */
object SpokenCoachIntroGenerator {
    const val MAX_SPOKEN_WORDS: Int = 35

    fun generate(
        decision: ProgressionDecision,
        comparison: ProgressComparisonSnapshot? = null,
    ): String {
        val level = decision.recommendedLevel
        val topNote = NoteMath.formatMidiNote(decision.todayEffectiveRange.highMidi)

        val rawPitchCurr = comparison?.currentPitchErrorCents?.takeIf { it.isFinite() }?.roundToInt()
        val rawPitchBase = comparison?.baselinePitchErrorCents?.takeIf { it.isFinite() }?.roundToInt()
        val pitchDelta = comparison?.pitchErrorDeltaCents?.takeIf { it.isFinite() }

        val rawStabCurr = comparison?.currentStabilityPercent?.takeIf { it.isFinite() }?.roundToInt()
        val rawStabBase = comparison?.baselineStabilityPercent?.takeIf { it.isFinite() }?.roundToInt()
        val stabDelta = comparison?.stabilityDeltaPercent?.takeIf { it.isFinite() }

        val rangeDelta = comparison?.cleanTopDeltaSemitones

        if (decision.isSovtRecovery) {
            return if (comparison?.hasBaselineComparison == true &&
                rawPitchBase != null &&
                rawPitchCurr != null &&
                pitchDelta != null &&
                pitchDelta <= -1.0
            ) {
                "Easy recovery day at level $level, topping out at $topNote. Over 30 days your pitch tightened from $rawPitchBase to $rawPitchCurr cents. Stay relaxed on SOVT airflow."
            } else {
                "Welcome back. Today is an easy SOVT recovery session at level $level, topping gently at $topNote. Breathe low, keep your throat effortless, and stay tension free."
            }
        }

        if (comparison?.hasBaselineComparison == true) {
            return when {
                rawPitchBase != null && rawPitchCurr != null && pitchDelta != null && pitchDelta <= -1.0 ->
                    "Welcome back to level $level, aiming up to $topNote. Your 30-day pitch error tightened from $rawPitchBase to $rawPitchCurr cents. Eyes on the road, sing clean."

                rawStabBase != null && rawStabCurr != null && stabDelta != null && stabDelta >= 1.0 ->
                    "Welcome back to level $level, aiming up to $topNote. Your 30-day hold stability climbed from $rawStabBase% to $rawStabCurr%. Eyes on the road, stay steady."

                rangeDelta != null && rangeDelta > 0 ->
                    "Welcome back to level $level, aiming up to $topNote. Your clean range grew by $rangeDelta semitones over 30 days. Eyes on the road, breathe low."

                rawStabCurr != null ->
                    "Welcome back to level $level, topping out at $topNote with $rawStabCurr% hold stability. Keep your eyes on the road and breathe easy."

                else ->
                    "Welcome back to level $level, topping out at $topNote. Keep your eyes on the road, breathe low, and stay free of tension."
            }
        }

        if (comparison?.hasBenchmarks == true && rawStabCurr != null) {
            return "Welcome back to level $level, topping out at $topNote. Your latest hold stability is $rawStabCurr%. Eyes on the road, keep every vowel relaxed."
        }

        return "Welcome to VoiceCoach level $level, building your fundamentals up to $topNote. Keep your eyes on the road, breathe low, and stay free of tension."
    }
}
