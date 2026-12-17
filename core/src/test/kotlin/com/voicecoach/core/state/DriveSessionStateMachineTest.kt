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
            assertTrue(machine.advanceStep(expectedSessionGen = gen, expectedStepIndex = idx))
            assertEquals(idx + 1, machine.current.currentStepIndex)
            assertEquals(DriveSessionStatus.ACTIVE, machine.current.status)
        }
        assertTrue(machine.advanceStep(expectedSessionGen = gen, expectedStepIndex = total - 1))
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

        // User skips step 0 -> step 1 while async callback for (gen1, step 0) is still in flight.
        assertTrue(machine.skipNext(gen1))
        assertEquals(1, machine.current.currentStepIndex)
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepIndex = 0))
        assertEquals(1, machine.current.currentStepIndex)

        // While paused, async advanceStep must be ignored.
        assertTrue(machine.pause(gen1))
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepIndex = 1))

        // Reset invalidates gen1 completely.
        assertTrue(machine.reset())
        assertEquals(DriveSessionStatus.IDLE, machine.current.status)
        assertFalse(machine.reset()) // idempotent
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepIndex = 0))
        assertFalse(machine.pause(gen1))
        assertFalse(machine.resume(gen1))
        assertFalse(machine.submitVoiceFeel(VoiceFeel.TIRED, gen1))

        // Starting a new session produces a strictly newer generation token.
        val gen2 = machine.start(sampleRoutine)
        assertTrue(gen2 > gen1)
        assertFalse(machine.advanceStep(expectedSessionGen = gen1, expectedStepIndex = 0))
        assertFalse(machine.skipNext(expectedSessionGen = gen1))
        assertTrue(machine.advanceStep(expectedSessionGen = gen2, expectedStepIndex = 0))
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
