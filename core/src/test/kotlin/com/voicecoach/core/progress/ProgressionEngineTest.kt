package com.voicecoach.core.progress

import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressionEngineTest {

    @Test
    fun tightensPitchToleranceStepwiseFrom35To20To12OnSustainedBenchmarks() {
        val tier2Benchmarks = listOf(
            benchmark("b1", ts = 1_000L, err = 19.0, stab = 82.0),
            benchmark("b2", ts = 2_000L, err = 18.0, stab = 84.0),
        )
        val tier1To2 = ProgressionEngine.evaluate(
            currentToleranceCents = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            benchmarks = tier2Benchmarks,
        )
        assertEquals(ProgressionEngine.TOLERANCE_TIER_2_CENTS, tier1To2.pitchToleranceCents, 1e-6)
        assertEquals(2, tier1To2.toleranceTier)

        // Even with elite scores, Tier 1 steps stepwise to Tier 2 before Tier 3.
        val eliteBenchmarks = listOf(
            benchmark("b3", ts = 3_000L, err = 10.0, stab = 91.0),
            benchmark("b4", ts = 4_000L, err = 9.5, stab = 93.0),
        )
        val stillStepwiseTo2 = ProgressionEngine.evaluate(
            currentToleranceCents = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            benchmarks = eliteBenchmarks,
        )
        assertEquals(2, stillStepwiseTo2.toleranceTier)

        // From Tier 2 with sustained <=12¢ & >=88% stability -> tightens to ±12¢ (Tier 3).
        val tier2To3 = ProgressionEngine.evaluate(
            currentToleranceCents = ProgressionEngine.TOLERANCE_TIER_2_CENTS,
            benchmarks = eliteBenchmarks,
        )
        assertEquals(ProgressionEngine.TOLERANCE_TIER_3_CENTS, tier2To3.pitchToleranceCents, 1e-6)
        assertEquals(3, tier2To3.toleranceTier)

        // Single benchmark alone does NOT tighten tolerance.
        val singleElite = ProgressionEngine.evaluate(
            currentToleranceCents = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            benchmarks = listOf(eliteBenchmarks.first()),
        )
        assertEquals(ProgressionEngine.TOLERANCE_TIER_1_CENTS, singleElite.pitchToleranceCents, 1e-6)
    }

    @Test
    fun unlocksDrillLevelsFrom1To5Monotonically() {
        val sessions3 = List(3) { i -> freeSession(i) }
        val lv2 = ProgressionEngine.evaluate(currentLevel = 1, sessions = sessions3)
        assertEquals(2, lv2.recommendedLevel)

        val sessions6 = List(6) { i -> freeSession(i) }
        val benchLv3 = listOf(benchmark("b3", 1_000L, err = 24.0, stab = 78.0))
        val lv3 = ProgressionEngine.evaluate(currentLevel = 2, sessions = sessions6, benchmarks = benchLv3)
        assertEquals(3, lv3.recommendedLevel)

        val sessions12 = List(12) { i -> freeSession(i) }
        val benchLv4 = listOf(benchmark("b4", 2_000L, err = 17.0, stab = 85.0))
        val lv4 = ProgressionEngine.evaluate(currentLevel = 3, sessions = sessions12, benchmarks = benchLv4)
        assertEquals(4, lv4.recommendedLevel)

        val sessions20 = List(20) { i -> freeSession(i) }
        val benchLv5 = listOf(benchmark("b5", 3_000L, err = 11.0, stab = 90.0))
        val lv5 = ProgressionEngine.evaluate(currentLevel = 4, sessions = sessions20, benchmarks = benchLv5)
        assertEquals(5, lv5.recommendedLevel)

        // Never demotes an already unlocked level even with sparse history.
        val monotonic = ProgressionEngine.evaluate(currentLevel = 4, sessions = emptyList(), benchmarks = emptyList())
        assertEquals(4, monotonic.recommendedLevel)
    }

    @Test
    fun nudgesTopNoteByAtMostOneSemitoneOnlyAfterConsecutiveFeltFreeSessionsAndSafetyTrimsOnTension() {
        val base = VocalRange(lowMidi = 45, highMidi = 64) // A2..E4

        // Only 2 consecutive FELT_FREE -> no upward nudge yet.
        val twoFree = listOf(freeSession(0), freeSession(1))
        val d2 = ProgressionEngine.evaluate(baseRange = base, sessions = twoFree)
        assertEquals(0, d2.topNoteNudgeSemitones)
        assertEquals(64, d2.recommendedBaseRange.highMidi)

        // Broken streak (FELT_FREE, FELT_FREE, SLIGHT_TENSION, FELT_FREE, FELT_FREE) -> no nudge.
        val broken = listOf(
            freeSession(0),
            freeSession(1),
            DailySessionRecord("t", 3_000L, 1, 45, 64, true, VoiceFeel.SLIGHT_TENSION),
            freeSession(3),
            freeSession(4),
        )
        val dBroken = ProgressionEngine.evaluate(baseRange = base, sessions = broken)
        assertEquals(0, dBroken.topNoteNudgeSemitones)
        assertEquals(2, dBroken.consecutiveFeltFreeSessions)

        // 6 consecutive FELT_FREE sessions -> nudges up by strictly +1 semitone (E4 -> F4, never +2).
        val sixFree = List(6) { i -> freeSession(i) }
        val dNudge = ProgressionEngine.evaluate(baseRange = base, sessions = sixFree)
        assertEquals(1, dNudge.topNoteNudgeSemitones)
        assertEquals(65, dNudge.recommendedBaseRange.highMidi) // F4
        assertEquals(65, dNudge.todayEffectiveRange.highMidi)
        assertFalse(dNudge.isSovtRecovery)

        // Latest check-in TIRED suppresses nudge + tolerance/level increases and applies -2 semitone SOVT recovery!
        val tiredAfterFree = sixFree + DailySessionRecord(
            id = "tired_last",
            timestampEpochMs = 99_000L,
            level = 2,
            effectiveLowMidi = 45,
            effectiveHighMidi = 64,
            completed = true,
            voiceFeel = VoiceFeel.TIRED,
        )
        val dRecovery = ProgressionEngine.evaluate(
            baseRange = base,
            currentLevel = 2,
            currentToleranceCents = 35.0,
            sessions = tiredAfterFree,
            benchmarks = listOf(
                benchmark("b1", 1_000L, 10.0, 95.0),
                benchmark("b2", 2_000L, 10.0, 95.0),
            ),
        )
        assertTrue(dRecovery.isSovtRecovery)
        assertEquals(0, dRecovery.topNoteNudgeSemitones)
        assertEquals(64, dRecovery.recommendedBaseRange.highMidi)
        assertEquals(62, dRecovery.todayEffectiveRange.highMidi) // D4 (-2 semitones)
        assertEquals(2, dRecovery.recommendedLevel) // paused during recovery
        assertEquals(35.0, dRecovery.pitchToleranceCents, 1e-6) // paused during recovery
    }

    private fun freeSession(index: Int): DailySessionRecord = DailySessionRecord(
        id = "s_$index",
        timestampEpochMs = (index + 1) * 1_000L,
        level = 1,
        effectiveLowMidi = 45,
        effectiveHighMidi = 64,
        completed = true,
        voiceFeel = VoiceFeel.FELT_FREE,
    )

    private fun benchmark(id: String, ts: Long, err: Double, stab: Double): BenchmarkHistoryRecord =
        BenchmarkHistoryRecord(
            id = id,
            timestampEpochMs = ts,
            avgPitchErrorCents = err,
            holdStabilityPercent = stab,
            onsetScoopCents = 5.0,
            hasOnsetScoop = false,
            flatDriftCents = 3.0,
            hasFlatDrift = false,
            cleanLowMidi = 45,
            cleanTopMidi = 64,
            strainedAtMidi = null,
        )
}
