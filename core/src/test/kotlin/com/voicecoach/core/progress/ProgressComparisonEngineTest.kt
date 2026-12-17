package com.voicecoach.core.progress

import com.voicecoach.core.music.VoiceFeel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressComparisonEngineTest {
    private val dayMs = ProgressComparisonEngine.MILLIS_PER_DAY
    private val baseEpochMs = 1_766_000_000_000L // UTC day boundary anchor

    @Test
    fun handlesZeroAndSingleBenchmarkGracefullyWithoutNanOrThrows() {
        val emptySnapshot = ProgressComparisonEngine.compare(
            nowEpochMs = baseEpochMs,
            window = ComparisonWindow.DAYS_30,
            benchmarks = emptyList(),
            sessions = emptyList(),
        )
        assertFalse(emptySnapshot.hasBenchmarks)
        assertFalse(emptySnapshot.hasBaselineComparison)
        assertNull(emptySnapshot.currentPitchErrorCents)
        assertNull(emptySnapshot.baselinePitchErrorCents)
        assertNull(emptySnapshot.pitchErrorDeltaCents)
        assertEquals("--", emptySnapshot.currentRangeLabel)
        assertEquals("--", emptySnapshot.baselineRangeLabel)
        assertEquals(0.0, emptySnapshot.freeVoiceSessionRatePercent, 1e-6)
        assertEquals(0, emptySnapshot.currentStreakDays)

        val singleBench = BenchmarkHistoryRecord(
            id = "b1",
            timestampEpochMs = baseEpochMs - 2 * dayMs,
            avgPitchErrorCents = 22.5,
            holdStabilityPercent = 81.0,
            onsetScoopCents = 12.0,
            hasOnsetScoop = false,
            flatDriftCents = 6.0,
            hasFlatDrift = false,
            cleanLowMidi = 45,
            cleanTopMidi = 64,
            strainedAtMidi = 65,
            clipRelativePath = "voice_clips/clip_today.m4a",
        )
        val singleSnapshot = ProgressComparisonEngine.compare(
            nowEpochMs = baseEpochMs,
            window = ComparisonWindow.DAYS_30,
            benchmarks = listOf(singleBench),
            sessions = emptyList(),
        )
        assertTrue(singleSnapshot.hasBenchmarks)
        assertFalse(singleSnapshot.hasBaselineComparison)
        assertEquals(22.5, singleSnapshot.currentPitchErrorCents!!, 1e-6)
        assertEquals("A2–E4", singleSnapshot.currentRangeLabel)
        assertEquals("--", singleSnapshot.baselineRangeLabel)
        assertNull(singleSnapshot.baselineClipPath)
        assertEquals("voice_clips/clip_today.m4a", singleSnapshot.currentClipPath)
    }

    @Test
    fun selectsClosestBaselineFor30d90dAndAllTimeAndComputesExactDeltasAndUtcStreaks() {
        val nowMs = baseEpochMs + 100L * dayMs
        val bDay0 = BenchmarkHistoryRecord(
            id = "b_day0",
            timestampEpochMs = baseEpochMs, // 100 days ago
            avgPitchErrorCents = 34.0,
            holdStabilityPercent = 68.0,
            onsetScoopCents = 42.0,
            hasOnsetScoop = true,
            flatDriftCents = 28.0,
            hasFlatDrift = true,
            cleanLowMidi = 45, // A2
            cleanTopMidi = 62, // D4
            strainedAtMidi = 64,
            clipRelativePath = "voice_clips/clip_day0.m4a",
        )
        val bDay12 = BenchmarkHistoryRecord(
            id = "b_day12",
            timestampEpochMs = baseEpochMs + 12L * dayMs, // 88 days ago (closest to 90d!)
            avgPitchErrorCents = 30.0,
            holdStabilityPercent = 72.0,
            onsetScoopCents = 30.0,
            hasOnsetScoop = true,
            flatDriftCents = 20.0,
            hasFlatDrift = true,
            cleanLowMidi = 45,
            cleanTopMidi = 63, // D#4
            strainedAtMidi = 64,
            clipRelativePath = "voice_clips/clip_day12.m4a",
        )
        val bDay69 = BenchmarkHistoryRecord(
            id = "b_day69",
            timestampEpochMs = baseEpochMs + 69L * dayMs, // 31 days ago (closest to 30d!)
            avgPitchErrorCents = 28.0,
            holdStabilityPercent = 74.0,
            onsetScoopCents = 18.0,
            hasOnsetScoop = false,
            flatDriftCents = 14.0,
            hasFlatDrift = false,
            cleanLowMidi = 45,
            cleanTopMidi = 64, // E4
            strainedAtMidi = 65,
            clipRelativePath = "voice_clips/clip_day69.m4a",
        )
        val bToday = BenchmarkHistoryRecord(
            id = "b_today",
            timestampEpochMs = nowMs,
            avgPitchErrorCents = 15.0,
            holdStabilityPercent = 91.0,
            onsetScoopCents = 9.0,
            hasOnsetScoop = false,
            flatDriftCents = 4.0,
            hasFlatDrift = false,
            cleanLowMidi = 45,
            cleanTopMidi = 66, // F#4
            strainedAtMidi = 67,
            clipRelativePath = "voice_clips/clip_today.m4a",
        )

        // Sessions: 3 consecutive UTC days ending today (including two sessions on day 99 + 1 incomplete + 1 outside 30d)
        val utcDay98Start = (Math.floorDiv(nowMs, dayMs) - 2L) * dayMs + 3_600_000L
        val utcDay99Start = (Math.floorDiv(nowMs, dayMs) - 1L) * dayMs + 7_200_000L
        val utcTodayStart = Math.floorDiv(nowMs, dayMs) * dayMs + 1_800_000L
        val sessions = listOf(
            DailySessionRecord("s_old", nowMs - 45L * dayMs, 1, 45, 64, completed = true, voiceFeel = VoiceFeel.TIRED),
            DailySessionRecord("s_gap", nowMs - 10L * dayMs, 2, 45, 64, completed = true, voiceFeel = VoiceFeel.SLIGHT_TENSION),
            DailySessionRecord("s_incomplete", utcDay98Start - dayMs, 2, 45, 64, completed = false, voiceFeel = null),
            DailySessionRecord("s_d98", utcDay98Start, 2, 45, 64, completed = true, voiceFeel = VoiceFeel.FELT_FREE),
            DailySessionRecord("s_d99a", utcDay99Start, 3, 45, 64, completed = true, voiceFeel = VoiceFeel.FELT_FREE),
            DailySessionRecord("s_d99b", utcDay99Start + 3_600_000L, 3, 45, 64, completed = true, voiceFeel = VoiceFeel.FELT_FREE),
            DailySessionRecord("s_today", utcTodayStart, 3, 45, 65, completed = true, voiceFeel = VoiceFeel.FELT_FREE),
        )

        val snap30 = ProgressComparisonEngine.compare(
            nowEpochMs = nowMs,
            window = ComparisonWindow.DAYS_30,
            benchmarks = listOf(bToday, bDay0, bDay69, bDay12), // intentionally unsorted input
            sessions = sessions,
        )
        assertTrue(snap30.hasBaselineComparison)
        assertEquals(bDay69.timestampEpochMs, snap30.baselineBenchmarkTimestampMs)
        assertEquals(-13.0, snap30.pitchErrorDeltaCents!!, 1e-6) // 15 - 28 = -13 improved
        assertEquals(17.0, snap30.stabilityDeltaPercent!!, 1e-6) // 91 - 74 = +17 improved
        assertEquals("A2–E4", snap30.baselineRangeLabel)
        assertEquals("A2–F#4", snap30.currentRangeLabel)
        assertEquals(2, snap30.cleanTopDeltaSemitones)
        assertEquals(5, snap30.sessionsInWindow) // s_gap, s_d98, s_d99a, s_d99b, s_today
        assertEquals(80.0, snap30.freeVoiceSessionRatePercent, 1e-6) // 4/5 FELT_FREE
        assertEquals(3, snap30.currentStreakDays) // d98, d99 (counted once), today
        assertEquals(6, snap30.totalCompletedSessions)
        assertEquals("voice_clips/clip_day69.m4a", snap30.baselineClipPath)
        assertEquals("voice_clips/clip_today.m4a", snap30.currentClipPath)

        val snap90 = ProgressComparisonEngine.compare(
            nowEpochMs = nowMs,
            window = ComparisonWindow.DAYS_90,
            benchmarks = listOf(bDay0, bDay12, bDay69, bToday),
            sessions = sessions,
        )
        assertEquals(bDay12.timestampEpochMs, snap90.baselineBenchmarkTimestampMs)
        assertEquals("voice_clips/clip_day12.m4a", snap90.baselineClipPath)
        assertEquals(6, snap90.sessionsInWindow) // includes s_old (45d ago)

        val snapAll = ProgressComparisonEngine.compare(
            nowEpochMs = nowMs,
            window = ComparisonWindow.ALL_TIME,
            benchmarks = listOf(bDay0, bDay12, bDay69, bToday),
            sessions = sessions,
        )
        assertEquals(bDay0.timestampEpochMs, snapAll.baselineBenchmarkTimestampMs)
        assertEquals(-19.0, snapAll.pitchErrorDeltaCents!!, 1e-6)
        assertEquals("voice_clips/clip_day0.m4a", snapAll.baselineClipPath)
    }

    @Test
    fun streakStaysAliveFromYesterdayUntilGapDayBreaksIt() {
        val todayNoon = 1_766_000_000_000L + 43_200_000L
        val yesterday = todayNoon - dayMs
        val twoDaysAgo = todayNoon - 2L * dayMs
        val fourDaysAgo = todayNoon - 4L * dayMs

        val streakAlive = ProgressComparisonEngine.compare(
            nowEpochMs = todayNoon,
            window = ComparisonWindow.DAYS_30,
            benchmarks = emptyList(),
            sessions = listOf(
                DailySessionRecord("1", twoDaysAgo, 1, 45, 64, true, VoiceFeel.FELT_FREE),
                DailySessionRecord("2", yesterday, 1, 45, 64, true, VoiceFeel.FELT_FREE),
            ),
        )
        assertEquals(2, streakAlive.currentStreakDays)

        val streakBroken = ProgressComparisonEngine.compare(
            nowEpochMs = todayNoon,
            window = ComparisonWindow.DAYS_30,
            benchmarks = emptyList(),
            sessions = listOf(
                DailySessionRecord("1", fourDaysAgo, 1, 45, 64, true, VoiceFeel.FELT_FREE),
            ),
        )
        assertEquals(0, streakBroken.currentStreakDays)
    }
}
