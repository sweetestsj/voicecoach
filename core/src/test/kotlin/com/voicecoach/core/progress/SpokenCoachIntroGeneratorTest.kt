package com.voicecoach.core.progress

import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenCoachIntroGeneratorTest {

    @Test
    fun generatesConciseTenSecondIntroFor30DayDeltaFreshUserAndSovtRecovery() {
        val base = VocalRange(lowMidi = 45, highMidi = 64) // A2..E4

        // 1. 30-day pitch improvement delta
        val decisionStandard = ProgressionEngine.evaluate(
            baseRange = base,
            currentLevel = 3,
            sessions = List(3) {
                DailySessionRecord("s$it", (it + 1) * 1000L, 3, 45, 64, true, VoiceFeel.FELT_FREE)
            },
        )
        val comparisonDelta = ProgressComparisonSnapshot(
            window = ComparisonWindow.DAYS_30,
            hasBenchmarks = true,
            hasBaselineComparison = true,
            currentBenchmarkTimestampMs = 30L * 86_400_000L,
            baselineBenchmarkTimestampMs = 0L,
            currentPitchErrorCents = 15.0,
            baselinePitchErrorCents = 28.0,
            pitchErrorDeltaCents = -13.0,
            currentStabilityPercent = 91.0,
            baselineStabilityPercent = 74.0,
            stabilityDeltaPercent = 17.0,
            currentRangeLabel = "A2–F4",
            baselineRangeLabel = "A2–E4",
            cleanTopDeltaSemitones = 1,
            freeVoiceSessionRatePercent = 100.0,
            sessionsInWindow = 3,
            currentStreakDays = 3,
            totalCompletedSessions = 3,
            baselineClipPath = null,
            baselineClipTimestampMs = null,
            currentClipPath = null,
            currentClipTimestampMs = null,
        )

        val deltaScript = SpokenCoachIntroGenerator.generate(decisionStandard, comparisonDelta)
        assertValidSpokenBudget(deltaScript)
        assertTrue(deltaScript.contains("28 to 15 cents"))
        assertTrue(deltaScript.contains("F4"))
        assertTrue(deltaScript.contains("level 3"))

        // 2. Fresh first-time baseline (no benchmarks)
        val decisionFresh = ProgressionEngine.evaluate(baseRange = base, currentLevel = 1)
        val comparisonFresh = ProgressComparisonEngine.compare(
            nowEpochMs = 1_000L,
            window = ComparisonWindow.DAYS_30,
            benchmarks = emptyList(),
            sessions = emptyList(),
        )
        val freshScript = SpokenCoachIntroGenerator.generate(decisionFresh, comparisonFresh)
        assertValidSpokenBudget(freshScript)
        assertTrue(freshScript.contains("E4"))
        assertTrue(freshScript.contains("level 1"))

        // 3. SOVT Recovery mode after TIRED check-in
        val decisionRecovery = ProgressionEngine.evaluate(
            baseRange = base,
            currentLevel = 2,
            sessions = listOf(
                DailySessionRecord("tired", 1_000L, 2, 45, 64, true, VoiceFeel.TIRED),
            ),
        )
        val recoveryScript = SpokenCoachIntroGenerator.generate(decisionRecovery, comparisonFresh)
        assertValidSpokenBudget(recoveryScript)
        assertTrue(recoveryScript.contains("SOVT recovery"))
        assertTrue(recoveryScript.contains("D4"))
    }

    private fun assertValidSpokenBudget(script: String) {
        val words = script.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        assertTrue("Expected spoken intro <= ${SpokenCoachIntroGenerator.MAX_SPOKEN_WORDS} words, got ${words.size}: $script", words.size in 12..SpokenCoachIntroGenerator.MAX_SPOKEN_WORDS)
        assertTrue(!script.contains("±") && !script.contains("→"))
    }
}
