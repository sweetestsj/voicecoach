package com.voicecoach.core.state

import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.ScaleAccuracyAnalyzer
import com.voicecoach.core.pitch.StrainGuardAnalyzer
import com.voicecoach.core.pitch.SustainedHoldAnalyzer
import com.voicecoach.core.pitch.TargetPitchFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * 4-stage lifecycle of the 2-minute Weekly Benchmark Check.
 */
enum class BenchmarkStage {
    IDLE,
    STAGE_1_SCALE_ACCURACY,
    STAGE_2_SUSTAINED_HOLD,
    STAGE_3_STRAIN_GUARD,
    STAGE_4_TIME_MACHINE_CLIP,
    COMPLETED,
    CANCELLED,
    ;

    val isActive: Boolean
        get() = this == STAGE_1_SCALE_ACCURACY ||
            this == STAGE_2_SUSTAINED_HOLD ||
            this == STAGE_3_STRAIN_GUARD ||
            this == STAGE_4_TIME_MACHINE_CLIP
}

/**
 * Immutable summary produced upon completing all 4 Weekly Benchmark Check stages.
 */
@Serializable
data class BenchmarkSummary(
    val avgPitchErrorCents: Double,
    val holdStabilityPercent: Double,
    val onsetScoopCents: Double,
    val hasOnsetScoop: Boolean,
    val flatDriftCents: Double,
    val hasFlatDrift: Boolean,
    val cleanTopMidi: Int?,
    val strainedAtMidi: Int?,
    val clipPitchTrace: List<PitchFrameResult>,
    val timestampEpochMs: Long,
)

/**
 * Immutable UI/engine snapshot for [BenchmarkCheckStateMachine].
 */
data class BenchmarkCheckState(
    val stage: BenchmarkStage = BenchmarkStage.IDLE,
    val range: VocalRange = VocalRange.DEFAULT,
    val currentTargetMidi: Int? = null,
    val latestFrame: PitchFrameResult? = null,
    val stageFrameCount: Int = 0,
    val summary: BenchmarkSummary? = null,
    val sessionGeneration: Long = 0L,
    val stageGeneration: Long = 0L,
    val stateRevision: Long = 0L,
)

/**
 * Pure thread-safe (`@Synchronized`) state machine governing the 4-stage Weekly Benchmark Check.
 *
 * Every active stage carries dual monotonic tokens (`sessionGeneration` and `stageGeneration`, `gen++`)
 * so delayed mic/YIN frames from cancelled sessions or previous stages (including ABA rapid restarts)
 * can never pollute active stage metrics or the final [BenchmarkSummary].
 */
class BenchmarkCheckStateMachine(
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    holdToleranceCents: Double = SustainedHoldAnalyzer.DEFAULT_TOLERANCE_CENTS,
    strainToleranceCents: Double = StrainGuardAnalyzer.DEFAULT_TOLERANCE_CENTS,
    maxCleanDbJump: Double = StrainGuardAnalyzer.DEFAULT_MAX_CLEAN_DB_JUMP,
) {
    private val holdToleranceCents: Double = holdToleranceCents
        .takeIf { it.isFinite() && it > 0.0 }
        ?.coerceIn(1.0, 200.0)
        ?: SustainedHoldAnalyzer.DEFAULT_TOLERANCE_CENTS
    private val strainToleranceCents: Double = strainToleranceCents
        .takeIf { it.isFinite() && it > 0.0 }
        ?.coerceIn(1.0, 200.0)
        ?: StrainGuardAnalyzer.DEFAULT_TOLERANCE_CENTS
    private val maxCleanDbJump: Double = maxCleanDbJump
        .takeIf { it.isFinite() && it > 0.0 }
        ?.coerceIn(1.0, 40.0)
        ?: StrainGuardAnalyzer.DEFAULT_MAX_CLEAN_DB_JUMP

    private val sessionGen = MonotonicGeneration(0L)
    private val stageGen = MonotonicGeneration(0L)
    private val revisionGen = MonotonicGeneration(0L)

    private val scaleFrames = mutableListOf<TargetPitchFrame>()
    private val holdFrames = mutableListOf<PitchFrameResult>()
    private val strainFrames = mutableListOf<TargetPitchFrame>()
    private val clipTrace = mutableListOf<PitchFrameResult>()
    private var holdTargetMidi: Int = VocalRange.DEFAULT.passaggioMidi

    private val _state = MutableStateFlow(BenchmarkCheckState())
    val state: StateFlow<BenchmarkCheckState> = _state.asStateFlow()

    val current: BenchmarkCheckState
        get() = _state.value

    /**
     * Starts a new 4-stage Benchmark Check session and returns its monotonic `sessionGeneration`.
     */
    @Synchronized
    fun start(
        range: VocalRange = VocalRange.DEFAULT,
        initialTargetMidi: Int? = null,
    ): Long {
        val safeRange = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        clearStageBuffers()
        holdTargetMidi = safeRange.passaggioMidi

        val initialTarget = initialTargetMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
            ?: safeRange.lowMidi
        val sessionToken = sessionGen.next()
        _state.value = BenchmarkCheckState(
            stage = BenchmarkStage.STAGE_1_SCALE_ACCURACY,
            range = safeRange,
            currentTargetMidi = initialTarget,
            latestFrame = null,
            stageFrameCount = 0,
            summary = null,
            sessionGeneration = sessionToken,
            stageGeneration = stageGen.next(),
            stateRevision = revisionGen.next(),
        )
        return sessionToken
    }

    /**
     * Updates the current prompt target MIDI note within an active stage, guarded by
     * `(expectedSessionGen, expectedStageGen)`.
     */
    @Synchronized
    fun setTargetMidi(
        targetMidi: Int,
        expectedSessionGen: Long,
        expectedStageGen: Long,
    ): Boolean {
        if (targetMidi !in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI) return false
        if (!sessionGen.isCurrent(expectedSessionGen)) return false
        if (!stageGen.isCurrent(expectedStageGen)) return false

        val prev = _state.value
        if (!prev.stage.isActive) return false
        if (prev.stage == BenchmarkStage.STAGE_2_SUSTAINED_HOLD) {
            holdTargetMidi = targetMidi
        }
        if (prev.currentTargetMidi == targetMidi) return true

        _state.value = prev.copy(
            currentTargetMidi = targetMidi,
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Ingests a live [PitchFrameResult] guarded by `(expectedSessionGen, expectedStageGen)`.
     * Stale frames from cancelled or superseded stages/sessions are rejected cleanly.
     */
    @Synchronized
    fun ingestFrame(
        frame: PitchFrameResult,
        targetMidi: Int? = null,
        expectedSessionGen: Long,
        expectedStageGen: Long,
    ): Boolean {
        if (!sessionGen.isCurrent(expectedSessionGen)) return false
        if (!stageGen.isCurrent(expectedStageGen)) return false

        val prev = _state.value
        if (!prev.stage.isActive) return false

        val explicitTarget = targetMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        val resolvedTarget = when (prev.stage) {
            BenchmarkStage.STAGE_1_SCALE_ACCURACY,
            BenchmarkStage.STAGE_3_STRAIN_GUARD,
            -> explicitTarget ?: prev.currentTargetMidi ?: prev.range.lowMidi

            BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> {
                if (explicitTarget != null) {
                    holdTargetMidi = explicitTarget
                }
                explicitTarget ?: prev.currentTargetMidi ?: holdTargetMidi
            }

            BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> null
            else -> return false
        }

        val newStageCount = when (prev.stage) {
            BenchmarkStage.STAGE_1_SCALE_ACCURACY -> {
                if (scaleFrames.size < MAX_STAGE_FRAMES && resolvedTarget != null) {
                    scaleFrames += TargetPitchFrame(targetMidi = resolvedTarget, frame = frame)
                }
                scaleFrames.size
            }

            BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> {
                if (holdFrames.size < MAX_STAGE_FRAMES) {
                    holdFrames += frame
                }
                holdFrames.size
            }

            BenchmarkStage.STAGE_3_STRAIN_GUARD -> {
                if (strainFrames.size < MAX_STAGE_FRAMES && resolvedTarget != null) {
                    strainFrames += TargetPitchFrame(targetMidi = resolvedTarget, frame = frame)
                }
                strainFrames.size
            }

            BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> {
                if (clipTrace.size < MAX_CLIP_TRACE_FRAMES) {
                    clipTrace += frame
                }
                clipTrace.size
            }

            else -> return false
        }

        _state.value = prev.copy(
            currentTargetMidi = resolvedTarget,
            latestFrame = frame,
            stageFrameCount = newStageCount,
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Advances from the current active stage to the next stage (or [BenchmarkStage.COMPLETED]
     * after Stage 4), producing an immutable [BenchmarkSummary] upon completion.
     */
    @Synchronized
    fun advanceStage(
        expectedSessionGen: Long,
        expectedStageGen: Long,
        nextTargetMidi: Int? = null,
    ): Boolean {
        if (!sessionGen.isCurrent(expectedSessionGen)) return false
        if (!stageGen.isCurrent(expectedStageGen)) return false

        val prev = _state.value
        val validNextTarget = nextTargetMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
        return when (prev.stage) {
            BenchmarkStage.STAGE_1_SCALE_ACCURACY -> {
                val target = validNextTarget ?: prev.range.passaggioMidi
                holdTargetMidi = target
                _state.value = prev.copy(
                    stage = BenchmarkStage.STAGE_2_SUSTAINED_HOLD,
                    currentTargetMidi = target,
                    latestFrame = null,
                    stageFrameCount = 0,
                    stageGeneration = stageGen.next(),
                    stateRevision = revisionGen.next(),
                )
                true
            }

            BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> {
                val target = validNextTarget ?: prev.range.lowMidi
                _state.value = prev.copy(
                    stage = BenchmarkStage.STAGE_3_STRAIN_GUARD,
                    currentTargetMidi = target,
                    latestFrame = null,
                    stageFrameCount = 0,
                    stageGeneration = stageGen.next(),
                    stateRevision = revisionGen.next(),
                )
                true
            }

            BenchmarkStage.STAGE_3_STRAIN_GUARD -> {
                _state.value = prev.copy(
                    stage = BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP,
                    currentTargetMidi = null,
                    latestFrame = null,
                    stageFrameCount = 0,
                    stageGeneration = stageGen.next(),
                    stateRevision = revisionGen.next(),
                )
                true
            }

            BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> {
                val summary = buildSummary()
                clearStageBuffers()
                _state.value = prev.copy(
                    stage = BenchmarkStage.COMPLETED,
                    currentTargetMidi = null,
                    latestFrame = null,
                    stageFrameCount = 0,
                    summary = summary,
                    stageGeneration = stageGen.next(),
                    stateRevision = revisionGen.next(),
                )
                true
            }

            else -> false
        }
    }

    /**
     * Cancels an active Benchmark Check session, clearing buffered in-progress frames and
     * advancing both `sessionGeneration` and `stageGeneration` so stale frames cannot leak.
     */
    @Synchronized
    fun cancel(expectedSessionGen: Long? = null): Boolean {
        if (expectedSessionGen != null && !sessionGen.isCurrent(expectedSessionGen)) return false
        val prev = _state.value
        if (!prev.stage.isActive) return false

        clearStageBuffers()
        _state.value = prev.copy(
            stage = BenchmarkStage.CANCELLED,
            currentTargetMidi = null,
            latestFrame = null,
            stageFrameCount = 0,
            summary = null,
            sessionGeneration = sessionGen.next(),
            stageGeneration = stageGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    /**
     * Resets the machine back to [BenchmarkStage.IDLE], invalidating all previous generation tokens.
     */
    @Synchronized
    fun reset(): Boolean {
        val prev = _state.value
        if (prev.stage == BenchmarkStage.IDLE &&
            prev.summary == null &&
            prev.latestFrame == null &&
            prev.stageFrameCount == 0
        ) {
            return false
        }
        clearStageBuffers()
        holdTargetMidi = VocalRange.DEFAULT.passaggioMidi
        _state.value = BenchmarkCheckState(
            stage = BenchmarkStage.IDLE,
            range = VocalRange.DEFAULT,
            currentTargetMidi = null,
            latestFrame = null,
            stageFrameCount = 0,
            summary = null,
            sessionGeneration = sessionGen.next(),
            stageGeneration = stageGen.next(),
            stateRevision = revisionGen.next(),
        )
        return true
    }

    private fun buildSummary(): BenchmarkSummary {
        val scaleResult = ScaleAccuracyAnalyzer.analyze(scaleFrames)
        val holdResult = SustainedHoldAnalyzer.analyze(
            targetMidi = holdTargetMidi,
            frames = holdFrames,
            toleranceCents = holdToleranceCents,
        )
        val strainResult = StrainGuardAnalyzer.analyze(
            frames = strainFrames,
            toleranceCents = strainToleranceCents,
            maxCleanDbJump = maxCleanDbJump,
        )
        return BenchmarkSummary(
            avgPitchErrorCents = scaleResult.avgAbsCentsError,
            holdStabilityPercent = holdResult.stabilityPercent,
            onsetScoopCents = holdResult.onsetScoopCents,
            hasOnsetScoop = holdResult.hasOnsetScoop,
            flatDriftCents = holdResult.flatDriftCents,
            hasFlatDrift = holdResult.hasFlatDrift,
            cleanTopMidi = strainResult.cleanTopMidi,
            strainedAtMidi = strainResult.strainedAtMidi,
            clipPitchTrace = clipTrace.toList(),
            timestampEpochMs = clockEpochMs(),
        )
    }

    private fun clearStageBuffers() {
        scaleFrames.clear()
        holdFrames.clear()
        strainFrames.clear()
        clipTrace.clear()
    }

    companion object {
        const val MAX_STAGE_FRAMES: Int = 2_000
        const val MAX_CLIP_TRACE_FRAMES: Int = 600
    }
}
