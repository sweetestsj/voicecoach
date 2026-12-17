package com.voicecoach.app.ui.benchmark

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfileSnapshot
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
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
) : ViewModel() {

    private data class PendingRangeWrite(
        val token: Long,
        val range: VocalRange,
    )

    private data class PendingBenchmarkWrite(
        val token: Long,
        val summary: BenchmarkSummary,
        val clipPath: String?,
    )

    private val storageMutex = Mutex()
    private val transitionLock = Any()
    private val loadGeneration = MonotonicGeneration(0L)
    private val rangeWriteGen = MonotonicGeneration(0L)
    private val benchmarkWriteGen = MonotonicGeneration(0L)
    private val captureGeneration = MonotonicGeneration(0L)

    private val stateMachine = BenchmarkCheckStateMachine(clockEpochMs = clockEpochMs)
    private val calibrationMidis = mutableListOf<Int>()

    private var latestPendingRangeWrite: PendingRangeWrite? = null
    private var latestPendingBenchmarkWrite: PendingBenchmarkWrite? = null
    private var micJob: Job? = null
    private var clipLaunchJob: Job? = null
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
        reloadProfile()
    }

    fun reloadProfile() {
        val token = synchronized(transitionLock) { loadGeneration.next() }
        viewModelScope.launch {
            val snapshot = withContext(ioDispatcher) {
                storageMutex.withLock {
                    flushPendingWritesUnderLock()
                    runCatching { vocalProfileStore.readSnapshot() }
                        .getOrDefault(VocalProfileSnapshot())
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
        if (!_uiState.value.hasMicPermission) {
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
            val picked = pickStableMidiLocked() ?: current.latestFrame?.takeIf { it.isVoiced }?.nearestMidi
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
            pickStableMidiLocked() ?: current.latestFrame?.takeIf { it.isVoiced }?.nearestMidi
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
        if (!_uiState.value.hasMicPermission) {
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
        captureGeneration.next()
        micJob?.cancel()
        micJob = null
        clipLaunchJob?.cancel()
        clipLaunchJob = null
        micPitchSource.stop()
        stateMachine.cancel()

        val shouldCancelClip = _uiState.value.isRecordingClip
        if (shouldCancelClip) {
            cleanupClipAsync()
        }
        synchronized(transitionLock) {
            calibrationMidis.clear()
            activePromptTargets = emptyList()
            activePromptIndex = 0
        }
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
        captureGeneration.next()
        micJob?.cancel()
        clipLaunchJob?.cancel()
        micPitchSource.stop()
        stateMachine.cancel()
        cleanupClipAsync()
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
        val captureToken = synchronized(transitionLock) { captureGeneration.current() }
        clipLaunchJob = viewModelScope.launch {
            val clipId = "bench_${expectedSessionGen}_${clockEpochMs()}"
            val started = runCatching {
                voiceClipRecorder.startRecording(clipId)
            }.getOrDefault(false)

            val snap = stateMachine.current
            if (!captureGeneration.isCurrent(captureToken) ||
                snap.sessionGeneration != expectedSessionGen ||
                snap.stageGeneration != expectedStageGen ||
                snap.stage != BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
            ) {
                if (started) {
                    cleanupClipAsync()
                }
                return@launch
            }

            _uiState.update { current ->
                current.copy(
                    isRecordingClip = started,
                    errorMessage = if (started) null else "Audio clip recorder unavailable; you can still finish summary.",
                )
            }
        }
    }

    private fun finishStage4AndComplete(
        expectedSessionGen: Long,
        expectedStageGen: Long,
    ) {
        val pendingLaunch = clipLaunchJob
        val finishToken = captureGeneration.next()
        clipLaunchJob = viewModelScope.launch {
            pendingLaunch?.join()
            if (!captureGeneration.isCurrent(finishToken)) {
                return@launch
            }
            val currentSnapBeforeStop = stateMachine.current
            if (currentSnapBeforeStop.sessionGeneration != expectedSessionGen ||
                currentSnapBeforeStop.stageGeneration != expectedStageGen ||
                currentSnapBeforeStop.stage != BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP
            ) {
                return@launch
            }

            val clipPath = if (_uiState.value.isRecordingClip) {
                when (val result = runCatching { voiceClipRecorder.stopAndSave() }.getOrNull()) {
                    is ClipRecordingResult.Saved -> result.filePath
                    else -> null
                }
            } else {
                null
            }

            val currentSnap = stateMachine.current
            if (!captureGeneration.isCurrent(finishToken) ||
                currentSnap.sessionGeneration != expectedSessionGen ||
                currentSnap.stageGeneration != expectedStageGen
            ) {
                return@launch
            }

            if (stateMachine.advanceStage(expectedSessionGen, expectedStageGen)) {
                val summary = stateMachine.current.summary
                if (summary != null) {
                    val pending = synchronized(transitionLock) {
                        loadGeneration.next()
                        val writeToken = benchmarkWriteGen.next()
                        PendingBenchmarkWrite(
                            token = writeToken,
                            summary = summary,
                            clipPath = clipPath,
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
    }

    private fun stopMicCaptureOnly() {
        captureGeneration.next()
        micJob?.cancel()
        micJob = null
        micPitchSource.stop()
        _uiState.update { it.copy(isListening = false) }
    }

    private fun cleanupClipAsync() {
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            runCatching { voiceClipRecorder.cancelAndDelete() }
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

    private fun flushPendingWritesUnderLock() {
        val pendingRange = synchronized(transitionLock) {
            latestPendingRangeWrite?.takeIf { rangeWriteGen.isCurrent(it.token) }
        }
        if (pendingRange != null) {
            runCatching { vocalProfileStore.writeCalibratedRange(pendingRange.range) }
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
                ) as T
            }
        }
    }
}
