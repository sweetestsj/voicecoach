package com.voicecoach.app.audio

import android.media.AudioManager
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.StepKind
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.state.DriveSessionStateMachine
import com.voicecoach.core.state.DriveSessionStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriveRoutinePlaybackCoordinatorTest {

    @Test
    fun fullRoutineAdvancesFromIntroThroughPcmStepsToCompletionAndAbandonsFocus() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val pcmPlayer = FakePcmAudioPlayer()
        val ttsSpeaker = FakeCoachTtsSpeaker()
        lateinit var focusController: FakeDriveAudioFocusController

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayer,
            ttsSpeaker = ttsSpeaker,
            focusControllerFactory = { listener ->
                FakeDriveAudioFocusController(listener).also { focusController = it }
            },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val plan = DailyRoutineSequencer.buildRoutine(level = 3)
        // Use a compact 3-step subset so test executes in milliseconds while covering Intro + Pattern + EarCheck.
        val compactPlan = plan.copy(
            steps = listOf(
                plan.steps[0], // INTRO spoken cue
                plan.steps[2], // PATTERN
                plan.steps.first { it.kind == StepKind.EAR_CHECK },
            ),
        )

        assertTrue(coordinator.startRoutine(compactPlan))
        assertTrue(focusController.focusRequested)

        scope.advanceUntilIdle()

        assertEquals(DriveSessionStatus.COMPLETED, coordinator.state.value.status)
        assertTrue(focusController.focusAbandoned)
        assertTrue(ttsSpeaker.spokenTexts.isNotEmpty())
        assertEquals(2, pcmPlayer.playCount)
    }

    @Test
    fun emptyPlanFailsClosedAndSkipBoundsDoNotInterruptActiveAudio() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val pcmPlayer = FakePcmAudioPlayer(blockPlayDeferred = CompletableDeferred())
        val ttsSpeaker = FakeCoachTtsSpeaker()
        lateinit var focusController: FakeDriveAudioFocusController

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayer,
            ttsSpeaker = ttsSpeaker,
            focusControllerFactory = { listener ->
                FakeDriveAudioFocusController(listener).also { focusController = it }
            },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val emptyPlan = com.voicecoach.core.music.RoutinePlan(
            baseRange = VocalRange.DEFAULT,
            effectiveRange = VocalRange.DEFAULT,
            level = 1,
            priorVoiceFeel = null,
            isSovtRecoveryMode = false,
            steps = emptyList(),
        )
        assertFalse(coordinator.startRoutine(emptyPlan))
        assertFalse(focusController.focusRequested)
        assertEquals(DriveSessionStatus.IDLE, coordinator.state.value.status)

        val plan = DailyRoutineSequencer.buildRoutine(level = 1)
        val twoSteps = plan.copy(steps = listOf(plan.steps[2], plan.steps[3]))
        assertTrue(coordinator.startRoutine(twoSteps))
        scope.runCurrent()

        val stopCountAtStart = pcmPlayer.stopCount
        assertFalse(coordinator.skipPrev()) // Already at index 0
        assertEquals(stopCountAtStart, pcmPlayer.stopCount)

        assertTrue(coordinator.skipNext())
        assertEquals(1, coordinator.state.value.currentStepIndex)
        val stopCountAtEnd = pcmPlayer.stopCount
        assertFalse(coordinator.skipNext()) // Already at lastIndex
        assertEquals(stopCountAtEnd, pcmPlayer.stopCount)

        coordinator.release()
        assertFalse(coordinator.startRoutine(twoSteps))
    }

    @Test
    fun startRoutineWithEmptyPlanWhileActiveFailsClosedWithoutInterruptingAudio() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val step0Gate = CompletableDeferred<Unit>()
        val pcmPlayer = FakePcmAudioPlayer(blockPlayDeferred = step0Gate)
        val ttsSpeaker = FakeCoachTtsSpeaker()

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayer,
            ttsSpeaker = ttsSpeaker,
            focusControllerFactory = { FakeDriveAudioFocusController(it) },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val fullPlan = DailyRoutineSequencer.buildRoutine(level = 1)
        val twoSteps = fullPlan.copy(steps = listOf(fullPlan.steps[2], fullPlan.steps[3]))
        assertTrue(coordinator.startRoutine(twoSteps))
        scope.runCurrent()

        val activeState = coordinator.state.value
        assertEquals(DriveSessionStatus.ACTIVE, activeState.status)
        assertEquals(0, activeState.currentStepIndex)
        assertEquals(1, pcmPlayer.playStartCount)
        val pcmStopsBefore = pcmPlayer.stopCount
        val ttsStopsBefore = ttsSpeaker.stopCount

        val emptyPlan = fullPlan.copy(steps = emptyList())
        assertFalse(coordinator.startRoutine(emptyPlan))

        // Active playback state, tokens, and in-flight step job must remain completely untouched.
        assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)
        assertEquals(activeState.sessionGeneration, coordinator.state.value.sessionGeneration)
        assertEquals(activeState.stepGeneration, coordinator.state.value.stepGeneration)
        assertEquals(pcmStopsBefore, pcmPlayer.stopCount)
        assertEquals(ttsStopsBefore, ttsSpeaker.stopCount)

        // Completing step 0's PCM gate still advances naturally to step 1 (job was not cancelled).
        pcmPlayer.blockPlayDeferred = CompletableDeferred()
        step0Gate.complete(Unit)
        scope.runCurrent()
        assertEquals(1, coordinator.state.value.currentStepIndex)
        assertEquals(2, pcmPlayer.playStartCount)

        coordinator.release()
    }

    @Test
    fun pauseSkipNextAndSkipPrevCancelInFlightAudioAndRejectStaleAdvances() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val gate = CompletableDeferred<Unit>()
        val pcmPlayer = FakePcmAudioPlayer(blockPlayDeferred = gate)
        val ttsSpeaker = FakeCoachTtsSpeaker()
        val stateMachine = DriveSessionStateMachine()

        val coordinator = DriveRoutinePlaybackCoordinator(
            stateMachine = stateMachine,
            pcmPlayer = pcmPlayer,
            ttsSpeaker = ttsSpeaker,
            focusControllerFactory = { FakeDriveAudioFocusController(it) },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val fullPlan = DailyRoutineSequencer.buildRoutine(level = 1)
        val compactPlan = fullPlan.copy(
            steps = listOf(
                fullPlan.steps[2], // pattern step 0
                fullPlan.steps[3], // pattern step 1
                fullPlan.steps[4], // pattern step 2
            ),
        )

        assertTrue(coordinator.startRoutine(compactPlan))
        scope.runCurrent()
        assertEquals(0, coordinator.state.value.currentStepIndex)
        assertEquals(1, pcmPlayer.playStartCount)

        // Pause mid-step: audio must stop immediately, and completing old deferred must NOT advance.
        assertTrue(coordinator.pause())
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
        assertTrue(pcmPlayer.stopCount >= 1)
        assertTrue(ttsSpeaker.stopCount >= 1)

        // Resume, then execute skipNext -> skipPrev ABA while step 0 is playing.
        pcmPlayer.blockPlayDeferred = CompletableDeferred()
        assertTrue(coordinator.resume())
        scope.runCurrent()
        val step0GenBeforeSkip = coordinator.state.value.stepGeneration

        assertTrue(coordinator.skipNext())
        assertEquals(1, coordinator.state.value.currentStepIndex)
        assertTrue(coordinator.skipPrev())
        assertEquals(0, coordinator.state.value.currentStepIndex)
        assertTrue(coordinator.state.value.stepGeneration > step0GenBeforeSkip)

        // Any stale step callback captured prior to skipNext->skipPrev is rejected.
        assertFalse(
            stateMachine.advanceStep(
                expectedSessionGen = coordinator.state.value.sessionGeneration,
                expectedStepGen = step0GenBeforeSkip,
                expectedStepIndex = 0,
            ),
        )
        assertEquals(0, coordinator.state.value.currentStepIndex)

        coordinator.release()
    }

    @Test
    fun audioFocusHandlesDuckTransientPauseAutoResumeManualPauseAndPermanentLoss() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val pcmPlayer = FakePcmAudioPlayer(blockPlayDeferred = CompletableDeferred())
        val ttsSpeaker = FakeCoachTtsSpeaker()
        lateinit var focusController: FakeDriveAudioFocusController

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayer,
            ttsSpeaker = ttsSpeaker,
            focusControllerFactory = { listener ->
                FakeDriveAudioFocusController(listener).also { focusController = it }
            },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val plan = DailyRoutineSequencer.buildRoutine(level = 1)
        val compactPlan = plan.copy(steps = plan.steps.take(3))
        assertTrue(coordinator.startRoutine(compactPlan))
        scope.runCurrent()

        // 1. Duck for navigation cue -> 0.25f on both PCM & TTS, session remains ACTIVE.
        focusController.dispatch(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0.25f, pcmPlayer.currentVolume, 1e-4f)
        assertEquals(0.25f, ttsSpeaker.currentVolume, 1e-4f)
        assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)

        // Gain restores 1.0f.
        focusController.dispatch(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1.0f, pcmPlayer.currentVolume, 1e-4f)
        assertEquals(1.0f, ttsSpeaker.currentVolume, 1e-4f)

        // 2. Transient focus loss (phone call) pauses and auto-resumes on AUDIOFOCUS_GAIN.
        focusController.dispatch(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
        focusController.dispatch(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(DriveSessionStatus.ACTIVE, coordinator.state.value.status)

        // 3. Transient focus loss followed by manual user pause MUST NOT auto-resume on gain.
        focusController.dispatch(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
        assertFalse(coordinator.pause()) // already paused, clears transient flag
        focusController.dispatch(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)

        // 4. Manual user pause followed by transient focus loss + gain MUST NOT auto-resume.
        assertTrue(coordinator.resume())
        assertTrue(coordinator.pause())
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
        focusController.dispatch(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focusController.dispatch(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)

        // 5. Resume manually, then permanent AUDIOFOCUS_LOSS pauses without auto-resume.
        assertTrue(coordinator.resume())
        focusController.dispatch(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)
        assertTrue(focusController.focusAbandoned)
        focusController.dispatch(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(DriveSessionStatus.PAUSED, coordinator.state.value.status)

        // End session & record Post-Drive check-in.
        assertTrue(coordinator.completeSession())
        assertTrue(coordinator.submitVoiceFeel(VoiceFeel.TIRED))
        assertEquals(VoiceFeel.TIRED, coordinator.state.value.selectedVoiceFeel)

        coordinator.release()
    }

    @Test
    fun ttsFallbackFailureStillProgressesRoutineCleanly() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val pcmPlayer = FakePcmAudioPlayer()
        val failingTts = object : CoachTtsSpeaker {
            override fun setVolume(volume: Float) = Unit
            override suspend fun speak(text: String, fallbackDurationMs: Long) {
                kotlinx.coroutines.delay(100L)
            }

            override fun stopImmediately() = Unit
            override fun release() = Unit
        }

        val coordinator = DriveRoutinePlaybackCoordinator(
            pcmPlayer = pcmPlayer,
            ttsSpeaker = failingTts,
            focusControllerFactory = { FakeDriveAudioFocusController(it) },
            scope = scope,
            synthDispatcher = dispatcher,
            sampleRateHz = 8_000,
        )

        val plan = DailyRoutineSequencer.buildRoutine(level = 1)
        val twoStepPlan = plan.copy(steps = listOf(plan.steps[0], plan.steps[2]))
        assertTrue(coordinator.startRoutine(twoStepPlan))

        scope.advanceTimeBy(150L)
        scope.advanceUntilIdle()

        assertEquals(DriveSessionStatus.COMPLETED, coordinator.state.value.status)
        assertEquals(1, pcmPlayer.playCount)
    }

    private class FakePcmAudioPlayer(
        var blockPlayDeferred: CompletableDeferred<Unit>? = null,
    ) : PcmAudioPlayer {
        override val sampleRateHz: Int = 8_000
        var currentVolume: Float = 1.0f
            private set
        var playStartCount: Int = 0
        var playCount: Int = 0
        var stopCount: Int = 0

        override fun setVolume(volume: Float) {
            this.currentVolume = volume
        }

        override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
            playStartCount += 1
            blockPlayDeferred?.await()
            playCount += 1
        }

        override fun stopImmediately() {
            stopCount += 1
        }

        override fun release() = Unit
    }

    private class FakeCoachTtsSpeaker : CoachTtsSpeaker {
        var currentVolume: Float = 1.0f
            private set
        val spokenTexts = mutableListOf<String>()
        var stopCount: Int = 0

        override fun setVolume(volume: Float) {
            this.currentVolume = volume
        }

        override suspend fun speak(text: String, fallbackDurationMs: Long) {
            spokenTexts += text
        }

        override fun stopImmediately() {
            stopCount += 1
        }

        override fun release() = Unit
    }

    private class FakeDriveAudioFocusController(
        private val listener: DriveAudioFocusListener,
    ) : DriveAudioFocusController {
        var focusRequested: Boolean = false
        var focusAbandoned: Boolean = false

        override fun requestFocus(): Boolean {
            focusRequested = true
            focusAbandoned = false
            return true
        }

        override fun abandonFocus() {
            focusAbandoned = true
        }

        override fun onAudioFocusChange(focusChange: Int) {
            dispatch(focusChange)
        }

        fun dispatch(focusChange: Int) {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    listener.onDuckVolumeChanged(1.0f)
                    listener.onTransientFocusRegainedResume()
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    listener.onDuckVolumeChanged(0.25f)
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    listener.onTransientFocusLossPause()
                }

                AudioManager.AUDIOFOCUS_LOSS -> {
                    listener.onDuckVolumeChanged(1.0f)
                    listener.onPermanentFocusLossPause()
                    abandonFocus()
                }
            }
        }
    }
}
