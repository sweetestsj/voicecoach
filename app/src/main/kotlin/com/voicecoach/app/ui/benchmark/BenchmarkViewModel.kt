package com.voicecoach.app.ui.benchmark

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfileSnapshot
import com.voicecoach.app.data.db.RoomVoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachRepository
import com.voicecoach.app.mic.ClipRecordingResult
import com.voicecoach.app.mic.MicPitchSource
import com.voicecoach.app.mic.VoiceClipRecorder
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.state.BenchmarkCheckState
import com.voicecoach.core.state.BenchmarkCheckStateMachine
import com.voicecoach.core.state.BenchmarkStage
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.state.MonotonicGeneration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class BenchmarkMode {
    CALIBRATION,
    WEEKLY_CHECK,
}

enum class CalibrationPhase {
    IDLE,
    CAPTURING_LOW,
    CAPTURING_HIGH,
    SAVED,
}

data class BenchmarkUiState(
    val mode: BenchmarkMode = BenchmarkMode.CALIBRATION,
    val hasMicPermission: Boolean = false,
    val isListening: Boolean = false,
    val isRecordingClip: Boolean = false,
    val calibrationPhase: CalibrationPhase = CalibrationPhase.IDLE,
    val capturedLowMidi: Int? = null,
    val capturedHighMidi: Int? = null,
    val calibratedRange: VocalRange = VocalRange.DEFAULT,
    val hasCalibratedRange: Boolean = false,
    val checkState: BenchmarkCheckState = BenchmarkCheckState(),
    val latestFrame: PitchFrameResult? = null,
    val pitchTrace: List<PitchFrameResult> = emptyList(),
    val latestSavedSummary: BenchmarkSummary? = null,
    val savedClipPath: String? = null,
    val promptStepIndex: Int = 0,
    val promptStepCount: Int = 0,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isLoaded: Boolean = false,
)

/**
 * ViewModel for Parked/Home Range Calibration and the 4-stage 2-Minute Weekly Benchmark Check.
 *
 * Mic capture (`AudioRecord`) and Voice Time Machine recording (`MediaRecorder`) are strictly
 * gated to parked mode, serialized with [Mutex] + [MonotonicGeneration] (`gen++`), never run
 * simultaneously in Stage 4 (preventing HAL contention), and immediately release all mic
 * resources when leaving the screen or backgrounding.
 */
class BenchmarkViewModel(
    private val micPitchSource: MicPitchSource,
    private val voiceClipRecorder: VoiceClipRecorder,
    private val vocalProfileStore: VocalProfilePreferenceStore = InMemoryVocalProfilePreferenceStore(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    initialHasMicPermission: Boolean = false,
    private val repository: VoiceCoachRepository? = null,
) : ViewModel() {

    private data class PendingRangeWrite(
        val token: Long,
        val range: VocalRange,
    )

    private data class PendingBenchmarkWrite(
        val token: Long,
        val summary: BenchmarkSummary,
        val clipPath: String?,
        val cleanLowMidi: Int,
    )

    private val storageMutex = Mutex()
    private val clipLifecycleMutex = Mutex()
    private val transitionLock = Any()
    private val loadGeneration = MonotonicGeneration(0L)
    private val rangeWriteGen = MonotonicGeneration(0L)
    private val benchmarkWriteGen = MonotonicGeneration(0L)
    private val captureGeneration = MonotonicGeneration(0L)
    private val clipOpGeneration = MonotonicGeneration(0L)

    private val stateMachine = BenchmarkCheckStateMachine(clockEpochMs = clockEpochMs)
    private val calibrationMidis = mutableListOf<Int>()

    private var latestPendingRangeWrite: PendingRangeWrite? = null
    private var latestPendingBenchmarkWrite: PendingBenchmarkWrite? = null
    private var micJob: Job? = null
    private var clipLaunchJob: Job? = null
    private var activeRecordingToken: Long = 0L
    private var isFinalizingStage4: Boolean = false
    private var activePromptTargets: List<Int> = emptyList()
    private var activePromptIndex: Int = 0

    private val _uiState = MutableStateFlow(
        BenchmarkUiState(
            hasMicPermission = initialHasMicPermission,
            checkState = stateMachine.current,
        ),
    )
    val uiState: StateFlow<BenchmarkUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            stateMachine.state.collect { check ->
                _uiState.update { current ->
                    if (current.checkState == check) current else current.copy(checkState = check)
                }
            }
        }
        if (repository != null) {
            viewModelScope.launch {
                repository.restoreCounter
                    .drop(1)
                    .collect {
                        val repoSnap = repository.state.value
                        if (!repoSnap.profile.isLoaded) return@collect
                        val hasPending = synchronized(transitionLock) {
                            latestPendingRangeWrite != null || latestPendingBenchmarkWrite != null
                        }
                        if (!hasPending && _uiState.value.isLoaded) {
                            val latestBench = repoSnap.benchmarks.lastOrNull()
                            val latestSummary = latestBench?.let { b ->
                                BenchmarkSummary(
                                    avgPitchErrorCents = b.avgPitchErrorCents,
                                    holdStabilityPercent = b.holdStabilityPercent,
                                    onsetScoopCents = b.onsetScoopCents,
                                    hasOnsetScoop = b.hasOnsetScoop,
                                    flatDriftCents = b.flatDriftCents,
                                    hasFlatDrift = b.hasFlatDrift,
                                    cleanTopMidi = b.cleanTopMidi,
                                    strainedAtMidi = b.strainedAtMidi,
                                    clipPitchTrace = b.clipPitchTrace,
                                    timestampEpochMs = b.timestampEpochMs,
                                )
                            }
                            val restoredRange = repoSnap.profile.calibratedRange
                            _uiState.update { current ->
                                current.copy(
                                    calibratedRange = restoredRange ?: VocalRange.DEFAULT,
                                    hasCalibratedRange = restoredRange != null,
                                    latestSavedSummary = latestSummary,
                                    savedClipPath = latestBench?.clipRelativePath,
                                )
                            }
                        }
                    }
            }
        }
        reloadProfile()
    }

    fun reloadProfile() {
        val token = synchronized(transitionLock) { loadGeneration.next() }
        viewModelScope.launch {
            val snapshot = withContext(ioDispatcher) {
                storageMutex.withLock {
                    flushPendingWritesUnderLock()
                    val repoSnap = repository?.let { runCatching { it.ensureLoaded() }.getOrNull() }
                    if (repoSnap != null && repoSnap.profile.isLoaded) {
                        val latestBench = repoSnap.benchmarks.lastOrNull()
                        val latestSummary = latestBench?.let { b ->
                            BenchmarkSummary(
                                avgPitchErrorCents = b.avgPitchErrorCents,
                                holdStabilityPercent = b.holdStabilityPercent,
                                onsetScoopCents = b.onsetScoopCents,
                                hasOnsetScoop = b.hasOnsetScoop,
                                flatDriftCents = b.flatDriftCents,
                                hasFlatDrift = b.hasFlatDrift,
                                cleanTopMidi = b.cleanTopMidi,
                                strainedAtMidi = b.strainedAtMidi,
                                clipPitchTrace = b.clipPitchTrace,
                                timestampEpochMs = b.timestampEpochMs,
                            )
                        }
                        VocalProfileSnapshot(
                            calibratedRange = repoSnap.profile.calibratedRange,
                            latestBenchmarkSummary = latestSummary,
                            latestClipPath = latestBench?.clipRelativePath,
                        )
                    } else {
                        runCatching { vocalProfileStore.readSnapshot() }
                            .getOrDefault(VocalProfileSnapshot())
                    }
                }
            }
            synchronized(transitionLock) {
                if (loadGeneration.isCurrent(token)) {
                    _uiState.update { current ->
                        current.copy(
                            calibratedRange = snapshot.calibratedRange ?: VocalRange.DEFAULT,
                            hasCalibratedRange = snapshot.calibratedRange != null,
                            latestSavedSummary = snapshot.latestBenchmarkSummary,
                            savedClipPath = snapshot.latestClipPath,
                            isLoaded = true,
                        )
                    }
                }
            }
        }
    }

    fun updateMicPermission(granted: Boolean) {
        _uiState.update { current ->
            if (current.hasMicPermission == granted) {
                current
            } else {
                current.copy(
                    hasMicPermission = granted,
                    errorMessage = if (granted) null else current.errorMessage,
                )
            }
        }
        if (!granted) {
            cancelActiveWork(status = "Microphone permission is required while parked on Benchmark.")
        }
    }

    fun selectMode(mode: BenchmarkMode) {
        if (_uiState.value.mode == mode) return
        cancelActiveWork()
        _uiState.update {
            it.copy(
                mode = mode,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun startRangeCalibration() {
        val current = _uiState.value
        if (!current.isLoaded) return
        if (!current.hasMicPermission) {
            _uiState.update {
                it.copy(errorMessage = "Enable microphone access while parked to calibrate your range.")
            }
            return
        }
        cancelActiveWork()
        synchronized(transitionLock) {
            calibrationMidis.clear()
        }
        _uiState.update {
            it.copy(
                mode = BenchmarkMode.CALIBRATION,
                calibrationPhase = CalibrationPhase.CAPTURING_LOW,
                capturedLowMidi = null,
                capturedHighMidi = null,
                latestFrame = null,
                pitchTrace = emptyList(),
                errorMessage = null,
                statusMessage = "Sing your lowest comfortable note, then tap Lock Low Note.",
            )
        }
        launchCalibrationMicStream()
    }

    fun lockLowNote() {
        val current = _uiState.value
        if (current.calibrationPhase != CalibrationPhase.CAPTURING_LOW) return

        val lowMidi = synchronized(transitionLock) {
            val picked = pickStableMidiLocked()
                ?: current.latestFrame?.takeIf {
                    it.isVoiced && it.confidence >= MIN_CALIBRATION_CONFIDENCE
                }?.nearestMidi
            if (picked == null || picked !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI) {
                null
            } else {
                calibrationMidis.clear()
                picked
            }
        }

        if (lowMidi == null) {
            _uiState.update {
                it.copy(errorMessage = "No steady low note detected yet — sing comfortably and try again.")
            }
            return
        }

        _uiState.update {
            it.copy(
                calibrationPhase = CalibrationPhase.CAPTURING_HIGH,
                capturedLowMidi = lowMidi,
                latestFrame = null,
                pitchTrace = emptyList(),
                errorMessage = null,
                statusMessage = "Low note ${NoteMath.formatMidiNote(lowMidi)} locked. Now sing your highest comfortable note.",
            )
        }
    }

    fun lockHighNoteAndSave() {
        val current = _uiState.value
        if (current.calibrationPhase != CalibrationPhase.CAPTURING_HIGH) return
        val lowMidi = current.capturedLowMidi ?: return

        val highMidi = synchronized(transitionLock) {
            pickStableMidiLocked() ?: current.latestFrame?.takeIf {
                it.isVoiced && it.confidence >= MIN_CALIBRATION_CONFIDENCE
            }?.nearestMidi
        }
        if (highMidi == null || highMidi !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI) {
            _uiState.update {
                it.copy(errorMessage = "No steady high note detected yet — sing comfortably and try again.")
            }
            return
        }
        if (highMidi - lowMidi < VocalRange.MIN_SPAN_SEMITONES) {
            _uiState.update {
                it.copy(
                    errorMessage = "Sing at least ${VocalRange.MIN_SPAN_SEMITONES} semitones above ${NoteMath.formatMidiNote(lowMidi)}.",
                )
            }
            return
        }

        stopMicCaptureOnly()
        val sanitized = VocalRange.sanitized(lowMidi = lowMidi, highMidi = highMidi)
        val pending = synchronized(transitionLock) {
            loadGeneration.next()
            calibrationMidis.clear()
            val token = rangeWriteGen.next()
            PendingRangeWrite(token = token, range = sanitized).also {
                latestPendingRangeWrite = it
            }
        }
        _uiState.update {
            it.copy(
                calibrationPhase = CalibrationPhase.SAVED,
                capturedHighMidi = sanitized.highMidi,
                calibratedRange = sanitized,
                hasCalibratedRange = true,
                isListening = false,
                errorMessage = null,
                statusMessage = "Saved ${NoteMath.formatMidiNote(sanitized.lowMidi)} – ${NoteMath.formatMidiNote(sanitized.highMidi)} (Passaggio ${NoteMath.formatMidiNote(sanitized.passaggioMidi)}).",
            )
        }
        persistRangeAsync(pending)
    }

    fun startWeeklyBenchmark() {
        val current = _uiState.value
        if (!current.isLoaded) return
        if (!current.hasMicPermission) {
            _uiState.update {
                it.copy(errorMessage = "Enable microphone access while parked to run the Weekly Benchmark.")
            }
            return
        }
        cancelActiveWork()

        val range = _uiState.value.calibratedRange
        val scaleTargets = buildFiveToneScaleTargets(range)
        synchronized(transitionLock) {
            activePromptTargets = scaleTargets
            activePromptIndex = 0
        }

        val sessionGen = stateMachine.start(
            range = range,
            initialTargetMidi = scaleTargets.first(),
        )
        _uiState.update {
            it.copy(
                mode = BenchmarkMode.WEEKLY_CHECK,
                calibrationPhase = if (it.hasCalibratedRange) CalibrationPhase.SAVED else CalibrationPhase.IDLE,
                latestFrame = null,
                pitchTrace = emptyList(),
                promptStepIndex = 0,
                promptStepCount = scaleTargets.size,
                errorMessage = null,
                statusMessage = "Stage 1/4: Sing the 5-tone scale accurately.",
            )
        }
        launchWeeklyMicStream(sessionGen)
    }

    fun advancePromptNote() {
        val snap = stateMachine.current
        if (snap.stage != BenchmarkStage.STAGE_1_SCALE_ACCURACY &&
            snap.stage != BenchmarkStage.STAGE_3_STRAIN_GUARD
        ) {
            return
        }
        val nextPair = synchronized(transitionLock) {
            if (activePromptTargets.isEmpty() || activePromptIndex >= activePromptTargets.lastIndex) {
                null
            } else {
                activePromptIndex += 1
                activePromptIndex to activePromptTargets[activePromptIndex]
            }
        } ?: return

        if (stateMachine.setTargetMidi(nextPair.second, snap.sessionGeneration, snap.stageGeneration)) {
            _uiState.update {
                it.copy(promptStepIndex = nextPair.first)
            }
        }
    }

    fun advanceWeeklyStage() {
        val snap = stateMachine.current
        if (!snap.stage.isActive) return

        when (snap.stage) {
            BenchmarkStage.STAGE_1_SCALE_ACCURACY -> {
                val holdMidi = snap.range.passaggioMidi
                if (stateMachine.advanceStage(snap.sessionGeneration, snap.stageGeneration, nextTargetMidi = holdMidi)) {
                    synchronized(transitionLock) {
                        activePromptTargets = listOf(holdMidi)
                        activePromptIndex = 0
                    }
                    _uiState.update {
                        it.copy(
                            pitchTrace = emptyList(),
                            promptStepIndex = 0,
                            promptStepCount = 1,
                            errorMessage = null,
                            statusMessage = "Stage 2/4: Hold ${NoteMath.formatMidiNote(holdMidi)} steady for 5 seconds.",
                        )
                    }
                }
            }

            BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> {
                val strainTargets = buildStrainGuardTargets(snap.range)
                if (stateMachine.advanceStage(
                        snap.sessionGeneration,
                        snap.stageGeneration,
                        nextTargetMidi = strainTargets.first(),
                    )
                ) {
                    synchronized(transitionLock) {
                        activePromptTargets = strainTargets
                        activePromptIndex = 0
                    }
                    _uiState.update {
                        it.copy(
                            pitchTrace = emptyList(),
                            promptStepIndex = 0,
                            promptStepCount = strainTargets.size,
                            errorMessage = null,
                            statusMessage = "Stage 3/4: Ascend comfortably without pushing volume.",
                        )
                    }
                }
            }

            BenchmarkStage.STAGE_3_STRAIN_GUARD -> {
                // Stop AudioRecord cleanly BEFORE opening MediaRecorder so Android HAL mic
                // contention never crashes or drops Stage 4 clip capture.
                stopMicCaptureOnly()
                if (stateMachine.advanceStage(snap.sessionGeneration, snap.stageGeneration)) {
                    val stage4Gen = stateMachine.current.stageGeneration
                    synchronized(transitionLock) {
                        activePromptTargets = emptyList()
                        activePromptIndex = 0
                    }
                    _uiState.update {
                        it.copy(
                            isListening = false,
                            promptStepIndex = 0,
                            promptStepCount = 0,
                            errorMessage = null,
                            statusMessage = "Stage 4/4: Record 10–15s Voice Time Machine clip.",
                        )
                    }
                    startStage4ClipRecording(
                        expectedSessionGen = snap.sessionGeneration,
                        expectedStageGen = stage4Gen,
                    )
                }
            }

            BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> {
                finishStage4AndComplete(snap.sessionGeneration, snap.stageGeneration)
            }

            else -> Unit
        }
    }

    fun cancelActiveWork(status: String? = null) {
        synchronized(transitionLock) {
            captureGeneration.next()
            clipOpGeneration.next()
            isFinalizingStage4 = false
            calibrationMidis.clear()
            activePromptTargets = emptyList()
            activePromptIndex = 0
        }
        micJob?.cancel()
        micJob = null
        clipLaunchJob?.cancel()
        clipLaunchJob = null
        micPitchSource.stop()
        stateMachine.cancel()
        cleanupStaleClipAsync()

        _uiState.update { current ->
            current.copy(
                isListening = false,
                isRecordingClip = false,
                calibrationPhase = if (current.hasCalibratedRange && current.calibrationPhase == CalibrationPhase.SAVED) {
                    CalibrationPhase.SAVED
                } else if (current.calibrationPhase == CalibrationPhase.CAPTURING_LOW ||
                    current.calibrationPhase == CalibrationPhase.CAPTURING_HIGH
                ) {
                    CalibrationPhase.IDLE
                } else {
                    current.calibrationPhase
                },
                promptStepIndex = 0,
                promptStepCount = 0,
                statusMessage = status ?: current.statusMessage,
            )
        }
    }

    fun onScreenStopOrLeave() {
        cancelActiveWork()
    }

    override fun onCleared() {
        synchronized(transitionLock) {
            captureGeneration.next()
            clipOpGeneration.next()
            isFinalizingStage4 = false
        }
        micJob?.cancel()
        clipLaunchJob?.cancel()
        micPitchSource.stop()
        stateMachine.cancel()
        cleanupStaleClipAsync()
        super.onCleared()
    }

    private fun launchCalibrationMicStream() {
        val token = captureGeneration.next()
        _uiState.update { it.copy(isListening = true) }
        micJob = viewModelScope.launch {
            try {
                micPitchSource.pitchFrames()
                    .catch {
                        if (captureGeneration.isCurrent(token)) {
                            _uiState.update {
                                it.copy(
                                    isListening = false,
                                    errorMessage = "Microphone capture unavailable.",
                                )
                            }
                        }
                    }
                    .collect { frame ->
                        if (!captureGeneration.isCurrent(token)) return@collect
                        val phase = _uiState.value.calibrationPhase
                        if (phase != CalibrationPhase.CAPTURING_LOW && phase != CalibrationPhase.CAPTURING_HIGH) {
                            return@collect
                        }
                        if (frame.isVoiced && frame.confidence >= MIN_CALIBRATION_CONFIDENCE) {
                            val midi = frame.nearestMidi
                            if (midi != null && midi in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI) {
                                synchronized(transitionLock) {
                                    if (calibrationMidis.size < MAX_CALIBRATION_SAMPLES) {
                                        calibrationMidis += midi
                                    }
                                }
                            }
                        }
                        _uiState.update { current ->
                            current.copy(
                                latestFrame = frame,
                                pitchTrace = appendTrace(current.pitchTrace, frame),
                            )
                        }
                    }
            } finally {
                if (captureGeneration.isCurrent(token)) {
                    _uiState.update { it.copy(isListening = false) }
                }
            }
        }
    }

    private fun launchWeeklyMicStream(expectedSessionGen: Long) {
        val token = captureGeneration.next()
        _uiState.update { it.copy(isListening = true) }
        micJob = viewModelScope.launch {
            try {
                micPitchSource.pitchFrames()
                    .catch {
                        if (captureGeneration.isCurrent(token)) {
                            _uiState.update {
                                it.copy(
                                    isListening = false,
                                    errorMessage = "Microphone capture unavailable.",
                                )
                            }
                        }
                    }
                    .collect { frame ->
                        if (!captureGeneration.isCurrent(token)) return@collect
                        val latestState = stateMachine.current
                        if (latestState.sessionGeneration != expectedSessionGen ||
                            !latestState.stage.isActive ||
                            latestState.stage == BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
                        ) {
                            return@collect
                        }
                        val accepted = stateMachine.ingestFrame(
                            frame = frame,
                            expectedSessionGen = expectedSessionGen,
                            expectedStageGen = latestState.stageGeneration,
                        )
                        if (accepted) {
                            _uiState.update { current ->
                                current.copy(
                                    latestFrame = frame,
                                    pitchTrace = appendTrace(current.pitchTrace, frame),
                                )
                            }
                        }
                    }
            } finally {
                if (captureGeneration.isCurrent(token)) {
                    _uiState.update { it.copy(isListening = false) }
                }
            }
        }
    }

    private fun startStage4ClipRecording(
        expectedSessionGen: Long,
        expectedStageGen: Long,
    ) {
        val (captureToken, clipToken) = synchronized(transitionLock) {
            captureGeneration.current() to clipOpGeneration.next()
        }
        clipLaunchJob = viewModelScope.launch {
            clipLifecycleMutex.withLock {
                // Clean up any stale prior recording before checking validity of this new Stage 4 start.
                cleanupStaleActiveClipUnderLock()

                val snapBefore = stateMachine.current
                val stillCurrentBeforeStart = synchronized(transitionLock) {
                    captureGeneration.isCurrent(captureToken) &&
                        clipOpGeneration.isCurrent(clipToken)
                }
                if (!stillCurrentBeforeStart ||
                    snapBefore.sessionGeneration != expectedSessionGen ||
                    snapBefore.stageGeneration != expectedStageGen ||
                    snapBefore.stage != BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
                ) {
                    return@withLock
                }

                val clipId = "bench_${expectedSessionGen}_${clockEpochMs()}"
                val started = withContext(NonCancellable) {
                    val ok = try {
                        voiceClipRecorder.startRecording(clipId)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (!ok) {
                        false
                    } else {
                        val snapAfter = stateMachine.current
                        val stillValid = synchronized(transitionLock) {
                            captureGeneration.isCurrent(captureToken) &&
                                clipOpGeneration.isCurrent(clipToken)
                        } &&
                            snapAfter.sessionGeneration == expectedSessionGen &&
                            snapAfter.stageGeneration == expectedStageGen &&
                            snapAfter.stage == BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP

                        if (!stillValid) {
                            // Session was cancelled or superseded while startRecording() was in flight:
                            // immediately cancel & delete so MediaRecorder never leaks.
                            runCatching { voiceClipRecorder.cancelAndDelete() }
                            false
                        } else {
                            synchronized(transitionLock) {
                                activeRecordingToken = clipToken
                            }
                            true
                        }
                    }
                }

                val stillActive = synchronized(transitionLock) {
                    captureGeneration.isCurrent(captureToken) &&
                        clipOpGeneration.isCurrent(clipToken)
                } &&
                    stateMachine.current.let {
                        it.sessionGeneration == expectedSessionGen &&
                            it.stageGeneration == expectedStageGen &&
                            it.stage == BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
                    }

                if (stillActive) {
                    _uiState.update { current ->
                        current.copy(
                            isRecordingClip = started,
                            errorMessage = if (started) null else "Audio clip recorder unavailable; you can still finish summary.",
                        )
                    }
                }
            }
        }
    }

    private fun finishStage4AndComplete(
        expectedSessionGen: Long,
        expectedStageGen: Long,
    ) {
        val pendingLaunch = clipLaunchJob
        val finishCaptureToken = synchronized(transitionLock) {
            if (isFinalizingStage4) return
            isFinalizingStage4 = true
            captureGeneration.current()
        }
        clipLaunchJob = viewModelScope.launch {
            try {
                pendingLaunch?.join()
                clipLifecycleMutex.withLock {
                    val stillValidBeforeStop = synchronized(transitionLock) {
                        captureGeneration.isCurrent(finishCaptureToken)
                    }
                    val snapBeforeStop = stateMachine.current
                    if (!stillValidBeforeStop ||
                        snapBeforeStop.sessionGeneration != expectedSessionGen ||
                        snapBeforeStop.stageGeneration != expectedStageGen ||
                        snapBeforeStop.stage != BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
                    ) {
                        return@withLock
                    }

                    val hadRecording = synchronized(transitionLock) {
                        val has = activeRecordingToken != 0L && clipOpGeneration.isCurrent(activeRecordingToken)
                        if (has) {
                            activeRecordingToken = 0L
                        }
                        has
                    }
                    val clipPath = if (hadRecording || _uiState.value.isRecordingClip) {
                        when (val result = withContext(NonCancellable) {
                            runCatching { voiceClipRecorder.stopAndSave() }.getOrNull()
                        }) {
                            is ClipRecordingResult.Saved -> result.filePath
                            else -> null
                        }
                    } else {
                        null
                    }

                    val currentSnap = stateMachine.current
                    val stillValidAfterStop = synchronized(transitionLock) {
                        captureGeneration.isCurrent(finishCaptureToken)
                    }
                    if (!stillValidAfterStop ||
                        currentSnap.sessionGeneration != expectedSessionGen ||
                        currentSnap.stageGeneration != expectedStageGen
                    ) {
                        return@withLock
                    }

                    if (stateMachine.advanceStage(expectedSessionGen, expectedStageGen)) {
                        val summary = stateMachine.current.summary
                        if (summary != null) {
                            val cleanLow = _uiState.value.calibratedRange.lowMidi
                            val pending = synchronized(transitionLock) {
                                loadGeneration.next()
                                val writeToken = benchmarkWriteGen.next()
                                PendingBenchmarkWrite(
                                    token = writeToken,
                                    summary = summary,
                                    clipPath = clipPath,
                                    cleanLowMidi = cleanLow,
                                ).also {
                                    latestPendingBenchmarkWrite = it
                                }
                            }
                            _uiState.update {
                                it.copy(
                                    isRecordingClip = false,
                                    isListening = false,
                                    latestSavedSummary = summary,
                                    savedClipPath = clipPath,
                                    statusMessage = if (clipPath != null) {
                                        "Benchmark saved with Voice Time Machine .m4a clip."
                                    } else {
                                        "Benchmark summary saved."
                                    },
                                )
                            }
                            persistBenchmarkAsync(pending)
                        }
                    }
                }
            } finally {
                synchronized(transitionLock) {
                    isFinalizingStage4 = false
                }
            }
        }
    }

    private fun stopMicCaptureOnly() {
        captureGeneration.next()
        micJob?.cancel()
        micJob = null
        micPitchSource.stop()
        _uiState.update { it.copy(isListening = false) }
    }

    private fun cleanupStaleClipAsync() {
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            clipLifecycleMutex.withLock {
                cleanupStaleActiveClipUnderLock()
            }
        }
    }

    private suspend fun cleanupStaleActiveClipUnderLock() {
        val staleToken = synchronized(transitionLock) {
            val token = activeRecordingToken
            if (token != 0L && !clipOpGeneration.isCurrent(token)) {
                activeRecordingToken = 0L
                token
            } else {
                0L
            }
        }
        if (staleToken != 0L) {
            withContext(NonCancellable) {
                runCatching { voiceClipRecorder.cancelAndDelete() }
            }
        }
    }

    private fun persistRangeAsync(pending: PendingRangeWrite) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    val shouldWrite = synchronized(transitionLock) {
                        latestPendingRangeWrite?.token == pending.token &&
                            rangeWriteGen.isCurrent(pending.token)
                    }
                    if (shouldWrite) {
                        runCatching { vocalProfileStore.writeCalibratedRange(pending.range) }
                        repository?.let { runCatching { it.saveCalibratedRange(pending.range) } }
                        synchronized(transitionLock) {
                            if (latestPendingRangeWrite?.token == pending.token) {
                                latestPendingRangeWrite = null
                            }
                        }
                    }
                }
            }
        }
    }

    private fun persistBenchmarkAsync(pending: PendingBenchmarkWrite) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    val shouldWrite = synchronized(transitionLock) {
                        latestPendingBenchmarkWrite?.token == pending.token &&
                            benchmarkWriteGen.isCurrent(pending.token)
                    }
                    if (shouldWrite) {
                        runCatching {
                            vocalProfileStore.writeLatestBenchmark(pending.summary, pending.clipPath)
                        }
                        repository?.let {
                            runCatching {
                                it.recordBenchmark(
                                    summary = pending.summary,
                                    cleanLowMidi = pending.cleanLowMidi,
                                    clipRelativePath = pending.clipPath,
                                )
                            }
                        }
                        synchronized(transitionLock) {
                            if (latestPendingBenchmarkWrite?.token == pending.token) {
                                latestPendingBenchmarkWrite = null
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun flushPendingWritesUnderLock() {
        val pendingRange = synchronized(transitionLock) {
            latestPendingRangeWrite?.takeIf { rangeWriteGen.isCurrent(it.token) }
        }
        if (pendingRange != null) {
            runCatching { vocalProfileStore.writeCalibratedRange(pendingRange.range) }
            repository?.let { runCatching { it.saveCalibratedRange(pendingRange.range) } }
            synchronized(transitionLock) {
                if (latestPendingRangeWrite === pendingRange) {
                    latestPendingRangeWrite = null
                }
            }
        }

        val pendingBenchmark = synchronized(transitionLock) {
            latestPendingBenchmarkWrite?.takeIf { benchmarkWriteGen.isCurrent(it.token) }
        }
        if (pendingBenchmark != null) {
            runCatching {
                vocalProfileStore.writeLatestBenchmark(
                    pendingBenchmark.summary,
                    pendingBenchmark.clipPath,
                )
            }
            repository?.let {
                runCatching {
                    it.recordBenchmark(
                        summary = pendingBenchmark.summary,
                        cleanLowMidi = pendingBenchmark.cleanLowMidi,
                        clipRelativePath = pendingBenchmark.clipPath,
                    )
                }
            }
            synchronized(transitionLock) {
                if (latestPendingBenchmarkWrite === pendingBenchmark) {
                    latestPendingBenchmarkWrite = null
                }
            }
        }
    }

    private fun pickStableMidiLocked(): Int? {
        if (calibrationMidis.isEmpty()) return null
        val sorted = calibrationMidis.sorted()
        return sorted[sorted.size / 2]
    }

    private fun appendTrace(
        existing: List<PitchFrameResult>,
        frame: PitchFrameResult,
    ): List<PitchFrameResult> {
        val combined = if (existing.size >= MAX_RIBBON_TRACE_FRAMES) {
            existing.drop(existing.size - MAX_RIBBON_TRACE_FRAMES + 1) + frame
        } else {
            existing + frame
        }
        return combined
    }

    private fun buildFiveToneScaleTargets(range: VocalRange): List<Int> {
        val low = range.lowMidi
        val high = range.highMidi
        return FIVE_TONE_INTERVALS.map { (low + it).coerceIn(low, high) }
    }

    private fun buildStrainGuardTargets(range: VocalRange): List<Int> {
        val start = range.lowMidi
        val probeTop = (range.highMidi + STRAIN_PROBE_HEADROOM_SEMITONES)
            .coerceAtMost(VocalRange.MAX_SUPPORTED_MIDI)
        val targets = mutableListOf<Int>()
        var midi = start
        while (midi <= probeTop) {
            targets += midi
            midi += 2
        }
        if (targets.lastOrNull() != probeTop) {
            targets += probeTop
        }
        return targets
    }

    companion object {
        private val FIVE_TONE_INTERVALS = intArrayOf(0, 2, 4, 5, 7)
        private const val STRAIN_PROBE_HEADROOM_SEMITONES = 4
        private const val MIN_CALIBRATION_CONFIDENCE = 0.70
        private const val MAX_CALIBRATION_SAMPLES = 120
        const val MAX_RIBBON_TRACE_FRAMES = 64

        fun factory(
            container: AppContainer,
            initialHasMicPermission: Boolean = false,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(BenchmarkViewModel::class.java)) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
                return BenchmarkViewModel(
                    micPitchSource = container.micPitchSourceFactory(),
                    voiceClipRecorder = container.voiceClipRecorderFactory(),
                    vocalProfileStore = container.vocalProfileStore,
                    ioDispatcher = container.ioDispatcher,
                    initialHasMicPermission = initialHasMicPermission,
                    repository = container.voiceCoachRepository,
                ) as T
            }
        }
    }
}
