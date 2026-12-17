package com.voicecoach.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRoutineSequencerTest {
    @Test
    fun buildRoutineIsDeterministicAndProducesFourRoundStructureWithinTwelveToFifteenMinutes() {
        val planA = DailyRoutineSequencer.buildRoutine(
            range = VocalRange.DEFAULT,
            level = 2,
            priorVoiceFeel = VoiceFeel.FELT_FREE,
            spokenIntroText = "Today's focus is clean onset.",
        )
        val planB = DailyRoutineSequencer.buildRoutine(
            range = VocalRange.DEFAULT,
            level = 2,
            priorVoiceFeel = VoiceFeel.FELT_FREE,
            spokenIntroText = "Today's focus is clean onset.",
        )
        assertEquals(planA, planB)

        // Exact 10s intro + all 4 rounds present in order.
        val roundsInOrder = planA.steps.map { it.round }.distinct()
        assertEquals(
            listOf(
                RoundType.INTRO,
                RoundType.ROUND_1_SOVT,
                RoundType.ROUND_2_RESONANCE,
                RoundType.ROUND_3_BRIDGE,
                RoundType.ROUND_4_COOLDOWN,
            ),
            roundsInOrder,
        )
        assertEquals(10_000L, planA.durationMsFor(RoundType.INTRO))
        assertEquals("Today's focus is clean onset.", planA.steps.first().spokenCue)

        // Total duration sits inside 12-15 minutes (720,000 - 900,000 ms).
        assertTrue(
            "Expected 12-15 min total, got ${planA.totalDurationMs} ms",
            planA.totalDurationMs in 720_000L..900_000L,
        )

        // Every pattern step duration matches the exact sum of its NoteEvents.
        for (step in planA.steps) {
            assertTrue(step.durationMs > 0)
            if (step.notes.isNotEmpty()) {
                assertEquals(step.durationMs, step.notes.sumOf { it.durationMs })
            }
        }
    }

    @Test
    fun earCheckAppearsOnlyOnLevelsThreeThroughFive() {
        for (lvl in 1..2) {
            val plan = DailyRoutineSequencer.buildRoutine(level = lvl)
            assertFalse("Lv $lvl must not contain Ear Checks", plan.hasEarChecks())
            assertTrue(plan.totalDurationMs in 720_000L..900_000L)
        }

        for (lvl in 3..5) {
            val plan = DailyRoutineSequencer.buildRoutine(level = lvl)
            assertTrue("Lv $lvl must contain Eyes-Free Ear Checks", plan.hasEarChecks())
            assertTrue(plan.totalDurationMs in 720_000L..900_000L)

            val earSteps = plan.steps.filter { it.kind == StepKind.EAR_CHECK }
            for (ear in earSteps) {
                // Must have root note, silence window, and target landing chime.
                assertTrue(ear.notes.any { it.midiNote != null && !it.isChime })
                assertTrue(ear.notes.any { it.midiNote == null && it.durationMs >= 2_000 })
                assertTrue(ear.notes.any { it.midiNote != null && it.isChime })
            }
        }
    }

    @Test
    fun tensionOrFatigueTrimsTwoSemitonesAndPrioritizesSovtRecovery() {
        val base = VocalRange.fromNoteNames("A2", "E4")
        val normalPlan = DailyRoutineSequencer.buildRoutine(
            range = base,
            level = 4,
            priorVoiceFeel = VoiceFeel.FELT_FREE,
        )
        val tensionPlan = DailyRoutineSequencer.buildRoutine(
            range = base,
            level = 4,
            priorVoiceFeel = VoiceFeel.SLIGHT_TENSION,
        )
        val tiredPlan = DailyRoutineSequencer.buildRoutine(
            range = base,
            level = 4,
            priorVoiceFeel = VoiceFeel.TIRED,
        )

        assertFalse(normalPlan.isSovtRecoveryMode)
        assertTrue(tensionPlan.isSovtRecoveryMode)
        assertTrue(tiredPlan.isSovtRecoveryMode)

        assertEquals(64, normalPlan.effectiveRange.highMidi)
        assertEquals(62, tensionPlan.effectiveRange.highMidi)
        assertEquals(62, tiredPlan.effectiveRange.highMidi)

        assertTrue(
            tensionPlan.durationMsFor(RoundType.ROUND_1_SOVT) > normalPlan.durationMsFor(RoundType.ROUND_1_SOVT),
        )
        assertTrue(tensionPlan.totalDurationMs in 720_000L..900_000L)
        assertTrue(tiredPlan.totalDurationMs in 720_000L..900_000L)

        // All notes and target notes stay strictly within adapted effectiveRange.
        for (plan in listOf(normalPlan, tensionPlan, tiredPlan)) {
            for (step in plan.steps) {
                assertTrue(step.targetMidi in plan.effectiveRange.lowMidi..plan.effectiveRange.highMidi)
                for (note in step.notes) {
                    val midi = note.midiNote ?: continue
                    assertTrue(midi in plan.effectiveRange.lowMidi..plan.effectiveRange.highMidi)
                }
            }
        }
    }

    @Test
    fun extremeRangesAndOutOfBoundsArgumentsFailSafelyInsideRangeAndDurationBudget() {
        val narrow = VocalRange.sanitized(lowMidi = 45, highMidi = 50)
        val wide = VocalRange.sanitized(lowMidi = 40, highMidi = 76)

        val narrowPlan = DailyRoutineSequencer.buildRoutine(
            range = narrow,
            level = -3,
            priorVoiceFeel = VoiceFeel.TIRED,
            spokenIntroText = "   ",
        )
        val widePlan = DailyRoutineSequencer.buildRoutine(
            range = wide,
            level = 99,
            priorVoiceFeel = null,
        )

        assertEquals(1, narrowPlan.level)
        assertEquals(5, widePlan.level)
        assertEquals(DailyRoutineSequencer.DEFAULT_SPOKEN_INTRO, narrowPlan.steps.first().spokenCue)
        assertEquals(50, narrowPlan.effectiveRange.highMidi) // minimum 5-semitone span preserved

        for (plan in listOf(narrowPlan, widePlan)) {
            assertTrue(plan.totalDurationMs in 720_000L..900_000L)
            for (step in plan.steps) {
                for (note in step.notes) {
                    val midi = note.midiNote ?: continue
                    assertTrue(midi in plan.effectiveRange.lowMidi..plan.effectiveRange.highMidi)
                }
            }
        }
    }
}
