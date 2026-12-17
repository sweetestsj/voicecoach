package com.voicecoach.core.state

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.synth.WarmPianoSynth
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkCheckStateMachineTest {
    private val detector = YinPitchDetector()
    private val sampleRate = 44_100

    @Test
    fun fullFourStageRealPcmPipelineProducesExpectedBenchmarkSummary() {
        val fixedTimestamp = 1_766_000_000_000L
        val machine = BenchmarkCheckStateMachine(clockEpochMs = { fixedTimestamp })
        val range = VocalRange(lowMidi = 48, highMidi = 67) // C3..G4

        assertEquals(BenchmarkStage.IDLE, machine.current.stage)
        val sessionGen = machine.start(range)
        assertTrue(sessionGen > 0L)
        assertEquals(BenchmarkStage.STAGE_1_SCALE_ACCURACY, machine.current.stage)

        // Stage 1: 5-tone scale real WarmPianoSynth PCM piped through real YinPitchDetector.
        val scaleStageGen = machine.current.stageGeneration
        for (midi in listOf(48, 50, 52, 53, 55)) {
            assertTrue(machine.setTargetMidi(midi, sessionGen, scaleStageGen))
            val pcm = WarmPianoSynth.synthesizeNotePcm(NoteMath.midiToHz(midi), durationMs = 160, sampleRateHz = sampleRate)
            val frame = detector.detect(pcm.copyOfRange(800, 800 + 2_048), sampleRate)
            assertTrue(machine.ingestFrame(frame, targetMidi = midi, expectedSessionGen = sessionGen, expectedStageGen = scaleStageGen))
        }
        assertEquals(5, machine.current.stageFrameCount)

        // Stage 2: 5s sustained hold at A3 (57) with simulated onset scoop + clean middle + flat drift.
        assertTrue(machine.advanceStage(sessionGen, scaleStageGen, nextTargetMidi = 57))
        assertEquals(BenchmarkStage.STAGE_2_SUSTAINED_HOLD, machine.current.stage)
        val holdStageGen = machine.current.stageGeneration
        val holdTargetHz = NoteMath.midiToHz(57)
        for (idx in 0 until 40) {
            val centsOffset = when {
                idx < 5 -> -80.0
                idx >= 28 -> -40.0
                else -> 0.0
            }
            val wave = synthesizeHarmonicWave(holdTargetHz * 2.0.pow(centsOffset / 1200.0), amplitude = 0.35)
            val frame = detector.detect(wave, sampleRate)
            assertTrue(machine.ingestFrame(frame, expectedSessionGen = sessionGen, expectedStageGen = holdStageGen))
        }
        assertEquals(40, machine.current.stageFrameCount)

        // Stage 3: Clean Top Note (RMS dB Strain Guard) — C4..E4 clean (-18 dB), F4 strained (+12 dB).
        assertTrue(machine.advanceStage(sessionGen, holdStageGen, nextTargetMidi = 60))
        assertEquals(BenchmarkStage.STAGE_3_STRAIN_GUARD, machine.current.stage)
        val strainStageGen = machine.current.stageGeneration
        val strainNotes = listOf(
            60 to 0.16, // C4
            62 to 0.16, // D4
            64 to 0.17, // E4 -> expected clean top note
            65 to 0.72, // F4 -> +12 dB spike
        )
        for ((midi, amp) in strainNotes) {
            val wave = synthesizeHarmonicWave(NoteMath.midiToHz(midi), amplitude = amp)
            val frame = detector.detect(wave, sampleRate)
            assertTrue(machine.ingestFrame(frame, targetMidi = midi, expectedSessionGen = sessionGen, expectedStageGen = strainStageGen))
        }

        // Stage 4: 30s Voice Time Machine clip pitch trace.
        assertTrue(machine.advanceStage(sessionGen, strainStageGen))
        assertEquals(BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP, machine.current.stage)
        val clipStageGen = machine.current.stageGeneration
        repeat(6) {
            val frame = detector.detect(synthesizeHarmonicWave(NoteMath.midiToHz(60), amplitude = 0.30), sampleRate)
            assertTrue(machine.ingestFrame(frame, expectedSessionGen = sessionGen, expectedStageGen = clipStageGen))
        }

        assertTrue(machine.advanceStage(sessionGen, clipStageGen))
        assertEquals(BenchmarkStage.COMPLETED, machine.current.stage)

        val summary = machine.current.summary
        assertNotNull(summary)
        summary!!
        assertEquals(fixedTimestamp, summary.timestampEpochMs)
        assertTrue("Expected scale avgPitchErrorCents <= 3.0, got ${summary.avgPitchErrorCents}", summary.avgPitchErrorCents <= 3.0)
        assertTrue(summary.hasOnsetScoop)
        assertTrue(summary.hasFlatDrift)
        assertEquals(64, summary.cleanTopMidi)
        assertEquals(65, summary.strainedAtMidi)
        assertEquals(6, summary.clipPitchTrace.size)
    }

    @Test
    fun generationGuardsRejectStaleStageFramesAndCancelRestartAbaRaces() {
        val machine = BenchmarkCheckStateMachine(clockEpochMs = { 42L })
        val gen1 = machine.start(VocalRange.DEFAULT)
        val stage1Gen = machine.current.stageGeneration
        val sampleFrame = PitchFrameResult(
            isVoiced = true,
            frequencyHz = 261.63,
            nearestMidi = 60,
            noteName = "C4",
            centsError = 0.0,
            confidence = 0.98,
            rmsDb = -18.0,
        )

        assertTrue(machine.ingestFrame(sampleFrame, targetMidi = 60, expectedSessionGen = gen1, expectedStageGen = stage1Gen))
        assertTrue(machine.advanceStage(gen1, stage1Gen))
        assertEquals(BenchmarkStage.STAGE_2_SUSTAINED_HOLD, machine.current.stage)
        val stage2Gen = machine.current.stageGeneration

        // Stale frame tagged with stage1Gen must be rejected now that stage 2 is active.
        assertFalse(machine.ingestFrame(sampleFrame, targetMidi = 60, expectedSessionGen = gen1, expectedStageGen = stage1Gen))
        assertFalse(machine.advanceStage(gen1, stage1Gen))
        assertEquals(0, machine.current.stageFrameCount)

        // Cancel active session: stale tokens from gen1/stage2Gen cannot mutate CANCELLED or restarted session.
        assertTrue(machine.cancel(gen1))
        assertEquals(BenchmarkStage.CANCELLED, machine.current.stage)
        assertFalse(machine.cancel(gen1)) // idempotent
        assertFalse(machine.ingestFrame(sampleFrame, expectedSessionGen = gen1, expectedStageGen = stage2Gen))
        assertFalse(machine.advanceStage(gen1, stage2Gen))

        // Restart session -> ABA stale stage/session tokens from gen1 still fail.
        val gen2 = machine.start(VocalRange.DEFAULT)
        assertTrue(gen2 > gen1)
        assertFalse(machine.ingestFrame(sampleFrame, expectedSessionGen = gen1, expectedStageGen = machine.current.stageGeneration))
        assertFalse(machine.ingestFrame(sampleFrame, expectedSessionGen = gen2, expectedStageGen = stage2Gen))

        // Reset clears back to IDLE and is idempotent.
        assertTrue(machine.reset())
        assertEquals(BenchmarkStage.IDLE, machine.current.stage)
        assertNull(machine.current.summary)
        assertFalse(machine.reset())

        // Invalid constructor params fail closed; unvoiced 4-stage run yields safe empty summary & JSON round-trips.
        val failClosedMachine = BenchmarkCheckStateMachine(
            clockEpochMs = { 999L },
            holdToleranceCents = Double.NaN,
            strainToleranceCents = -10.0,
            maxCleanDbJump = 0.0,
        )
        val genEmpty = failClosedMachine.start(VocalRange.sanitized(999, -5))
        assertFalse(failClosedMachine.setTargetMidi(-1, genEmpty, failClosedMachine.current.stageGeneration))
        assertTrue(failClosedMachine.ingestFrame(PitchFrameResult.unvoiced(), expectedSessionGen = genEmpty, expectedStageGen = failClosedMachine.current.stageGeneration))
        repeat(4) {
            assertTrue(failClosedMachine.advanceStage(genEmpty, failClosedMachine.current.stageGeneration))
        }
        assertEquals(BenchmarkStage.COMPLETED, failClosedMachine.current.stage)
        val emptySummary = failClosedMachine.current.summary!!
        assertEquals(0.0, emptySummary.avgPitchErrorCents, 0.0)
        assertEquals(0.0, emptySummary.holdStabilityPercent, 0.0)
        assertNull(emptySummary.cleanTopMidi)
        assertNull(emptySummary.strainedAtMidi)
        assertTrue(emptySummary.clipPitchTrace.isEmpty())

        val encoded = kotlinx.serialization.json.Json.encodeToString(BenchmarkSummary.serializer(), emptySummary)
        val decoded = kotlinx.serialization.json.Json.decodeFromString(BenchmarkSummary.serializer(), encoded)
        assertEquals(emptySummary, decoded)
    }

    private fun synthesizeHarmonicWave(frequencyHz: Double, amplitude: Double): FloatArray {
        return FloatArray(2_048) { i ->
            val t = i.toDouble() / sampleRate.toDouble()
            val raw = (sin(2.0 * PI * frequencyHz * t) +
                0.35 * sin(2.0 * PI * 2.0 * frequencyHz * t) +
                0.15 * sin(2.0 * PI * 3.0 * frequencyHz * t)) / 1.5
            (raw * amplitude).toFloat()
        }
    }
}
