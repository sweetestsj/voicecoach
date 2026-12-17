package com.voicecoach.core.state

import com.voicecoach.core.music.DrillStep
import com.voicecoach.core.music.RoutinePlan
import com.voicecoach.core.music.VoiceFeel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lifecycle state of an eyes-free Drive Mode session.
 */
enum class DriveSessionStatus {
    IDLE,
    ACTIVE,
    PAUSED,
    COMPLETED,
}

/**
 * Immutable snapshot of the active Drive Mode routine session.
 */
data class DriveSessionState(
    val status: DriveSessionStatus = DriveSessionStatus.IDLE,
    val routine: RoutinePlan? = null,
    val currentStepIndex: Int = 0,
    val selectedVoiceFeel: VoiceFeel? = null,
    val sessionGeneration: Long = 0L,
    val stepGeneration: Long = 0L,
    val stateRevision: Long = 0L,
) {
    val currentStep: DrillStep?
        get() = routine?.steps?.getOrNull(currentStepIndex)

    val totalSteps: Int
        get() = routine?.steps?.size ?: 0

    val progressFraction: Float
        get() {
            val total = totalSteps
            if (total <= 0) return 0f
            if (status == DriveSessionStatus.COMPLETED) return 1f
            return (currentStepIndex.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
}

/**
 * Pure thread-safe state machine governing Drive Mode playback steps, pause/resume,
 * steering-wheel skips, and Post-Drive 1-Tap Check-In ([VoiceFeel]).
 *
 * Every session and step activation carries independent monotonic generation tokens
 * (`sessionGeneration` and `stepGeneration`, `gen++`) so stale async callbacks from
 * superseded sessions, `skipNext` → `skipPrev` ABA visits, or `pause` → `resume` cycles
 * are always rejected.
 */
class DriveSessionStateMachine {
    private val sessionGen = MonotonicGeneration(0L)
    private val stepGen = MonotonicGeneration(0L)
    private val revisionGen = MonotonicGeneration(0L)

    private val _state = MutableStateFlow(DriveSessionState())
    val state: StateFlow<DriveSessionState> = _state.asStateFlow()

    val current: DriveSessionState
        get() = _state.value

    /**
     * Starts a new Drive Mode session for [routine] and returns its monotonic session token.
     * Fails closed (returns `0L`, keeps current state) if [routine] has zero steps.
     */
    @Synchronized
    fun start(routine: RoutinePlan): Long {
        if (routine.steps.isEmpty()) return 0L
        val token = sessionGen.next()
        _state.value = DriveSessionState(
            status = DriveSessionStatus.ACTIVE,
            routine = routine,
            currentStepIndex = 0,
            selectedVoiceFeel = null,
            sessionGeneration = token,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return token
    }

    /**
     * Pauses an active session and advances [DriveSessionState.stepGeneration] so any in-flight
     * pre-pause step callback is invalidated. Ignores stale [expectedSessionGen] tokens.
     */
    @Synchronized
    fun pause(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (prev.status != DriveSessionStatus.ACTIVE) return false
        _state.value = prev.copy(
            status = DriveSessionStatus.PAUSED,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Resumes a paused session with a fresh [DriveSessionState.stepGeneration].
     * Ignores stale [expectedSessionGen] tokens and non-paused states.
     */
    @Synchronized
    fun resume(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (prev.status != DriveSessionStatus.PAUSED) return false
        _state.value = prev.copy(
            status = DriveSessionStatus.ACTIVE,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Toggles between [DriveSessionStatus.ACTIVE] and [DriveSessionStatus.PAUSED].
     */
    @Synchronized
    fun togglePauseResume(expectedSessionGen: Long? = null): Boolean {
        return when (_state.value.status) {
            DriveSessionStatus.ACTIVE -> pause(expectedSessionGen)
            DriveSessionStatus.PAUSED -> resume(expectedSessionGen)
            DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED -> false
        }
    }

    /**
     * Advances automatically when async playback of [expectedStepIndex] completes for
     * [expectedSessionGen] and [expectedStepGen].
     *
     * Rejects stale session tokens, stale step tokens (preventing `skipNext` → `skipPrev` and
     * `pause` → `resume` ABA races), mismatched step indices, or non-active states.
     * Completes the session when the final step finishes.
     */
    @Synchronized
    fun advanceStep(
        expectedSessionGen: Long,
        expectedStepGen: Long,
        expectedStepIndex: Int,
    ): Boolean {
        if (!sessionGen.isCurrent(expectedSessionGen)) return false
        if (!stepGen.isCurrent(expectedStepGen)) return false
        val prev = _state.value
        val plan = prev.routine ?: return false
        if (prev.status != DriveSessionStatus.ACTIVE) return false
        if (prev.currentStepIndex != expectedStepIndex) return false

        val nextIndex = prev.currentStepIndex + 1
        val nextStepToken = stepGen.next()
        _state.value = if (nextIndex < plan.steps.size) {
            prev.copy(
                currentStepIndex = nextIndex,
                stepGeneration = nextStepToken,
                stateRevision = revisionGen.next(),
            )
        } else {
            prev.copy(
                status = DriveSessionStatus.COMPLETED,
                stepGeneration = nextStepToken,
                stateRevision = revisionGen.next(),
            )
        }
        return true
    }

    /**
     * Skips to the next drill step, clamped safely within `[0, totalSteps - 1]`.
     */
    @Synchronized
    fun skipNext(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        val plan = prev.routine ?: return false
        if (prev.status != DriveSessionStatus.ACTIVE && prev.status != DriveSessionStatus.PAUSED) {
            return false
        }
        if (prev.currentStepIndex >= plan.steps.lastIndex) return false
        _state.value = prev.copy(
            currentStepIndex = prev.currentStepIndex + 1,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Skips to the previous drill step, clamped safely at `0`.
     */
    @Synchronized
    fun skipPrev(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (prev.status != DriveSessionStatus.ACTIVE && prev.status != DriveSessionStatus.PAUSED) {
            return false
        }
        if (prev.currentStepIndex <= 0) return false
        _state.value = prev.copy(
            currentStepIndex = prev.currentStepIndex - 1,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Marks an active or paused session as [DriveSessionStatus.COMPLETED].
     */
    @Synchronized
    fun complete(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (prev.status != DriveSessionStatus.ACTIVE && prev.status != DriveSessionStatus.PAUSED) {
            return false
        }
        _state.value = prev.copy(
            status = DriveSessionStatus.COMPLETED,
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Records Post-Drive 1-Tap Check-In ([VoiceFeel]) idempotently once a session has completed.
     */
    @Synchronized
    fun submitVoiceFeel(feel: VoiceFeel, expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (prev.status != DriveSessionStatus.COMPLETED) return false
        if (prev.selectedVoiceFeel == feel) return false
        _state.value = prev.copy(
            selectedVoiceFeel = feel,
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Resets the session back to [DriveSessionStatus.IDLE], invalidating any pending async callbacks.
     */
    @Synchronized
    fun reset(): Boolean {
        val prev = _state.value
        if (prev.status == DriveSessionStatus.IDLE && prev.routine == null) {
            return false
        }
        _state.value = DriveSessionState(
            status = DriveSessionStatus.IDLE,
            routine = null,
            currentStepIndex = 0,
            selectedVoiceFeel = null,
            sessionGeneration = sessionGen.next(),
            stepGeneration = stepGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }
}
