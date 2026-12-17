package com.voicecoach.core.state

import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.VoiceFeel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSessionStateMachineTest {
    private val sampleRoutine = DailyRoutineSequencer.buildRoutine(level = 3)

    @Test
    fun startAdvancesThroughLifecycleAndSupportsPostDriveVoiceFeelCheckIn() {
        val machine = DriveSessionStateMachine()
        assertEquals(DriveSessionStatus.IDLE, machine.current.status)
        assertNull(machine.current.currentStep)

        // Cannot submit check-in before completion.
        assertFalse(machine.submitVoiceFeel(VoiceFeel.FELT_FREE))

        val gen = machine.start(sampleRoutine)
        assertTrue(gen > 0L)
        assertTrue(machine.current.stepGeneration > 0L)
        assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)
        assertEquals(0, machine.current.currentStepIndex)
        assertEquals(sampleRoutine.steps.first(), machine.current.currentStep)

        assertTrue(machine.pause(gen))
        assertEquals(DriveSessionStatus.PAUSED, machine.current.status)
        assertFalse(machine.pause(gen)) // idempotent

        assertTrue(machine.resume(gen))
        assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)

        assertTrue(machine.togglePauseResume(gen))
        assertEquals(DriveSessionStatus.PAUSED, machine.current.status)
        assertTrue(machine.togglePauseResume(gen))
        assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)

        // Advance step-by-step until completion.
        val total = sampleRoutine.steps.size
        for (idx in 0 until total - 1) {
            val stepGen = machine.current.stepGeneration
            assertTrue(
                machine.advanceStep(
                    expectedSessionGen = gen,
                    expectedStepGen = stepGen,
                    expectedStepIndex = idx,
                ),
            )
            assertEquals(idx + 1, machine.current.currentStepIndex)
            assertTrue(machine.current.stepGeneration > stepGen)
            assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)
        }
        assertTrue(
            machine.advanceStep(
                expectedSessionGen = gen,
                expectedStepGen = machine.current.stepGeneration,
                expectedStepIndex = total - 1,
            ),
        )
        assertEquals(DriveSessionStatus.COMPLETED, machine.current.status)
        assertEquals(1f, machine.current.progressFraction, 1e-6f)

        assertTrue(machine.submitVoiceFeel(VoiceFeel.SLIGHT_TENSION, expectedSessionGen = gen))
        assertEquals(VoiceFeel.SLIGHT_TENSION, machine.current.selectedVoiceFeel)
        // Idempotent duplicate check-in.
        assertFalse(machine.submitVoiceFeel(VoiceFeel.SLIGHT_TENSION, expectedSessionGen = gen))
    }

    @Test
    fun skipNextAndSkipPrevClampSafelyAtStepBoundaries() {
        val machine = DriveSessionStateMachine()
        assertFalse(machine.skipNext())
        assertFalse(machine.skipPrev())

        val gen = machine.start(sampleRoutine)
        assertFalse(machine.skipPrev(gen))
        assertEquals(0, machine.current.currentStepIndex)

        assertTrue(machine.skipNext(gen))
        assertEquals(1, machine.current.currentStepIndex)

        assertTrue(machine.skipPrev(gen))
        assertEquals(0, machine.current.currentStepIndex)

        // Skip all the way to the last step; further skipNext is clamped.
        val lastIdx = sampleRoutine.steps.lastIndex
        repeat(lastIdx) {
            assertTrue(machine.skipNext(gen))
        }
        assertEquals(lastIdx, machine.current.currentStepIndex)
        assertFalse(machine.skipNext(gen))
        assertEquals(lastIdx, machine.current.currentStepIndex)

        assertTrue(machine.complete(gen))
        assertEquals(DriveSessionStatus.COMPLETED, machine.current.status)
        assertFalse(machine.complete(gen)) // already completed
    }

    @Test
    fun staleGenerationTokensAndSkippedStepCallbacksAreRejected() {
        val machine = DriveSessionStateMachine()
        val gen1 = machine.start(sampleRoutine)
        val initialStepGen = machine.current.stepGeneration

        // User skips step 0 -> step 1 while async callback for (gen1, step 0) is still in flight.
        assertTrue(machine.skipNext(gen1))
        assertEquals(1, machine.current.currentStepIndex)
        assertFalse(
            machine.advanceStep(
                expectedSessionGen = gen1,
                expectedStepGen = initialStepGen,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(1, machine.current.currentStepIndex)

        // While paused, async advanceStep must be ignored even with the pre-pause stepGen.
        val step1Gen = machine.current.stepGeneration
        assertTrue(machine.pause(gen1))
        assertFalse(
            machine.advanceStep(
                expectedSessionGen = gen1,
                expectedStepGen = step1Gen,
                expectedStepIndex = 1,
            ),
        )

        // Reset invalidates gen1 and stepGen completely.
        assertTrue(machine.reset())
        assertEquals(DriveSessionStatus.IDLE, machine.current.status)
        assertFalse(machine.reset()) // idempotent
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepGen = step1Gen, expectedStepIndex = 0))
        assertFalse(machine.pause(gen1))
        assertFalse(machine.resume(gen1))
        assertFalse(machine.submitVoiceFeel(VoiceFeel.TIRED, gen1))

        // Starting a new session produces strictly newer session and step generation tokens.
        val gen2 = machine.start(sampleRoutine)
        val gen2Step0 = machine.current.stepGeneration
        assertTrue(gen2 > gen1)
        assertTrue(gen2Step0 > step1Gen)
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepGen = gen2Step0, expectedStepIndex = 0))
        assertFalse(machine.skipNext(expectedSessionGen = gen1))
        assertTrue(machine.advanceStep(expectedSessionGen = gen2, expectedStepGen = gen2Step0, expectedStepIndex = 0))
        assertEquals(1, machine.current.currentStepIndex)
    }

    @Test
    fun skipNextThenSkipPrevAbaStaleCallbackIsRejected() {
        val machine = DriveSessionStateMachine()
        val sessionGen = machine.start(sampleRoutine)
        val staleStep0Gen = machine.current.stepGeneration

        // Driver skips forward 0 -> 1 and immediately back 1 -> 0 (ABA step index).
        assertTrue(machine.skipNext(sessionGen))
        assertEquals(1, machine.current.currentStepIndex)
        assertTrue(machine.skipPrev(sessionGen))
        assertEquals(0, machine.current.currentStepIndex)

        val restartedStep0Gen = machine.current.stepGeneration
        assertTrue(restartedStep0Gen > staleStep0Gen)

        // Stale async completion from the first visit to step 0 must be rejected.
        assertFalse(
            machine.advanceStep(
                expectedSessionGen = sessionGen,
                expectedStepGen = staleStep0Gen,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(0, machine.current.currentStepIndex)

        // Only the restarted visit's stepGeneration can advance step 0 -> step 1.
        assertTrue(
            machine.advanceStep(
                expectedSessionGen = sessionGen,
                expectedStepGen = restartedStep0Gen,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(1, machine.current.currentStepIndex)
    }

    @Test
    fun pauseThenResumeInvalidatesPrePauseStepPlaybackCallback() {
        val machine = DriveSessionStateMachine()
        val sessionGen = machine.start(sampleRoutine)
        val prePauseStepGen = machine.current.stepGeneration

        assertTrue(machine.pause(sessionGen))
        assertTrue(machine.resume(sessionGen))
        assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)
        assertEquals(0, machine.current.currentStepIndex)

        val postResumeStepGen = machine.current.stepGeneration
        assertTrue(postResumeStepGen > prePauseStepGen)

        // Late callback from playback scheduled prior to pause must not advance the resumed step.
        assertFalse(
            machine.advanceStep(
                expectedSessionGen = sessionGen,
                expectedStepGen = prePauseStepGen,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(0, machine.current.currentStepIndex)

        assertTrue(
            machine.advanceStep(
                expectedSessionGen = sessionGen,
                expectedStepGen = postResumeStepGen,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(1, machine.current.currentStepIndex)
    }

    @Test
    fun emptyRoutineStartFailsClosed() {
        val machine = DriveSessionStateMachine()
        val emptyPlan = sampleRoutine.copy(steps = emptyList())
        assertEquals(0L, machine.start(emptyPlan))
        assertEquals(DriveSessionStatus.IDLE, machine.current.status)
        assertNull(machine.current.routine)
    }
}
