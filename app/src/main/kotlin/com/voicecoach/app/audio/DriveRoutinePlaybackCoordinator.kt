package com.voicecoach.app.audio

import com.voicecoach.core.music.RoutinePlan
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.state.DriveSessionState
import com.voicecoach.core.state.DriveSessionStateMachine
import com.voicecoach.core.state.DriveSessionStatus
import com.voicecoach.core.synth.WarmPianoSynth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates [DriveSessionStateMachine], [PcmAudioPlayer], [CoachTtsSpeaker], and
 * [DriveAudioFocusController] on cancellable coroutines.
 *
 * Drive Mode is strictly audio-out ONLY (zero microphone/AudioRecord usage).
 * Every step completion validates `(sessionGeneration, stepGeneration, stepIndex)` atomically
 * so rapid Play/Pause/Skip or AudioFocus events cannot double-advance or leave orphaned audio.
 */
class DriveRoutinePlaybackCoordinator(
    private val stateMachine: DriveSessionStateMachine = DriveSessionStateMachine(),
    private val pcmPlayer: PcmAudioPlayer,
    private val ttsSpeaker: CoachTtsSpeaker,
    focusControllerFactory: (DriveAudioFocusListener) -> DriveAudioFocusController,
    private val scope: CoroutineScope,
    private val synthDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
) : DriveAudioFocusListener {

    private val lock = Any()
    private val focusController: DriveAudioFocusController = focusControllerFactory(this)

    private var stepPlaybackJob: Job? = null
    private var pausedByTransientFocusLoss: Boolean = false
    private var currentVolume: Float = 1.0f
    private var released: Boolean = false

    val state: StateFlow<DriveSessionState> = stateMachine.state

    fun startRoutine(plan: RoutinePlan): Boolean {
        val snapshotToPlay: DriveSessionState = synchronized(lock) {
            if (released || plan.steps.isEmpty()) return false
            stepPlaybackJob?.cancel()
            stepPlaybackJob = null
            pcmPlayer.stopImmediately()
            ttsSpeaker.stopImmediately()
            pausedByTransientFocusLoss = false

            val token = stateMachine.start(plan)
            if (token == 0L) return false
            stateMachine.current
        }

        focusController.requestFocus()

        synchronized(lock) {
            val latest = stateMachine.current
            if (!released &&
                latest.status == DriveSessionStatus.ACTIVE &&
                latest.sessionGeneration == snapshotToPlay.sessionGeneration &&
                latest.stepGeneration == snapshotToPlay.stepGeneration
            ) {
                stepPlaybackJob = launchStepPlayback(latest)
            }
        }
        return true
    }

    fun pause(): Boolean {
        return synchronized(lock) {
            pausedByTransientFocusLoss = false
            val paused = stateMachine.pause()
            if (paused) {
                stepPlaybackJob?.cancel()
                stepPlaybackJob = null
                pcmPlayer.stopImmediately()
                ttsSpeaker.stopImmediately()
            }
            paused
        }
    }

    fun resume(): Boolean {
        val resumedSnapshot: DriveSessionState? = synchronized(lock) {
            if (released) return false
            pausedByTransientFocusLoss = false
            val resumed = stateMachine.resume()
            if (!resumed) return false
            stateMachine.current
        }

        if (resumedSnapshot == null) return false
        focusController.requestFocus()

        synchronized(lock) {
            val latest = stateMachine.current
            if (!released &&
                latest.status == DriveSessionStatus.ACTIVE &&
                latest.sessionGeneration == resumedSnapshot.sessionGeneration &&
                latest.stepGeneration == resumedSnapshot.stepGeneration
            ) {
                stepPlaybackJob?.cancel()
                stepPlaybackJob = launchStepPlayback(latest)
            }
        }
        return true
    }

    fun togglePauseResume(): Boolean {
        return when (stateMachine.current.status) {
            DriveSessionStatus.ACTIVE -> pause()
            DriveSessionStatus.PAUSED -> resume()
            DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED -> false
        }
    }

    fun skipNext(): Boolean {
        return synchronized(lock) {
            if (released) return false
            val skipped = stateMachine.skipNext()
            if (!skipped) return false
            stepPlaybackJob?.cancel()
            stepPlaybackJob = null
            pcmPlayer.stopImmediately()
            ttsSpeaker.stopImmediately()
            val latest = stateMachine.current
            if (latest.status == DriveSessionStatus.ACTIVE) {
                stepPlaybackJob = launchStepPlayback(latest)
            }
            true
        }
    }

    fun skipPrev(): Boolean {
        return synchronized(lock) {
            if (released) return false
            val skipped = stateMachine.skipPrev()
            if (!skipped) return false
            stepPlaybackJob?.cancel()
            stepPlaybackJob = null
            pcmPlayer.stopImmediately()
            ttsSpeaker.stopImmediately()
            val latest = stateMachine.current
            if (latest.status == DriveSessionStatus.ACTIVE) {
                stepPlaybackJob = launchStepPlayback(latest)
            }
            true
        }
    }

    fun completeSession(): Boolean {
        val completed = synchronized(lock) {
            pausedByTransientFocusLoss = false
            val didComplete = stateMachine.complete()
            if (didComplete) {
                stepPlaybackJob?.cancel()
                stepPlaybackJob = null
                pcmPlayer.stopImmediately()
                ttsSpeaker.stopImmediately()
            }
            didComplete
        }
        if (completed) {
            focusController.abandonFocus()
        }
        return completed
    }

    fun submitVoiceFeel(feel: VoiceFeel): Boolean {
        return stateMachine.submitVoiceFeel(feel)
    }

    fun reset(): Boolean {
        val didReset = synchronized(lock) {
            pausedByTransientFocusLoss = false
            stepPlaybackJob?.cancel()
            stepPlaybackJob = null
            pcmPlayer.stopImmediately()
            ttsSpeaker.stopImmediately()
            stateMachine.reset()
        }
        focusController.abandonFocus()
        return didReset
    }

    fun simulateAudioFocusChange(focusChange: Int) {
        focusController.onAudioFocusChange(focusChange)
    }

    fun release() {
        synchronized(lock) {
            released = true
            pausedByTransientFocusLoss = false
            stepPlaybackJob?.cancel()
            stepPlaybackJob = null
            stateMachine.reset()
            pcmPlayer.stopImmediately()
            ttsSpeaker.stopImmediately()
        }
        focusController.abandonFocus()
        pcmPlayer.release()
        ttsSpeaker.release()
    }

    override fun onDuckVolumeChanged(volume: Float) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0.0f, 1.0f)
        synchronized(lock) {
            currentVolume = clamped
            pcmPlayer.setVolume(clamped)
            ttsSpeaker.setVolume(clamped)
        }
    }

    override fun onTransientFocusLossPause() {
        synchronized(lock) {
            if (released) return
            val paused = stateMachine.pause()
            if (paused) {
                pausedByTransientFocusLoss = true
                stepPlaybackJob?.cancel()
                stepPlaybackJob = null
                pcmPlayer.stopImmediately()
                ttsSpeaker.stopImmediately()
            }
        }
    }

    override fun onTransientFocusRegainedResume() {
        synchronized(lock) {
            if (released || !pausedByTransientFocusLoss) return
            pausedByTransientFocusLoss = false
            val resumed = stateMachine.resume()
            if (resumed) {
                stepPlaybackJob?.cancel()
                stepPlaybackJob = launchStepPlayback(stateMachine.current)
            }
        }
    }

    override fun onPermanentFocusLossPause() {
        synchronized(lock) {
            pausedByTransientFocusLoss = false
            val paused = stateMachine.pause()
            if (paused) {
                stepPlaybackJob?.cancel()
                stepPlaybackJob = null
                pcmPlayer.stopImmediately()
                ttsSpeaker.stopImmediately()
            }
        }
    }

    private fun launchStepPlayback(snapshot: DriveSessionState): Job {
        val step = snapshot.currentStep ?: return Job().apply { complete() }
        val sessionGen = snapshot.sessionGeneration
        val stepGen = snapshot.stepGeneration
        val stepIndex = snapshot.currentStepIndex

        return scope.launch {
            try {
                val cue = step.spokenCue
                if (!cue.isNullOrBlank()) {
                    ttsSpeaker.speak(
                        text = cue,
                        fallbackDurationMs = if (step.notes.isEmpty()) {
                            step.durationMs.toLong()
                        } else {
                            3_500L
                        },
                    )
                }

                if (step.notes.isNotEmpty()) {
                    val pcm = withContext(synthDispatcher) {
                        WarmPianoSynth.synthesizeSequencePcm(
                            events = step.notes,
                            sampleRateHz = sampleRateHz,
                        )
                    }
                    if (pcm.isNotEmpty()) {
                        pcmPlayer.playPcm(pcm, sampleRateHz)
                    }
                }

                onStepFinished(sessionGen, stepGen, stepIndex)
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun onStepFinished(sessionGen: Long, stepGen: Long, stepIndex: Int) {
        val completed = synchronized(lock) {
            if (released) return
            val advanced = stateMachine.advanceStep(
                expectedSessionGen = sessionGen,
                expectedStepGen = stepGen,
                expectedStepIndex = stepIndex,
            )
            if (!advanced) return

            val latest = stateMachine.current
            if (latest.status == DriveSessionStatus.ACTIVE) {
                stepPlaybackJob = launchStepPlayback(latest)
                false
            } else {
                stepPlaybackJob = null
                latest.status == DriveSessionStatus.COMPLETED
            }
        }
        if (completed) {
            focusController.abandonFocus()
        }
    }
}
