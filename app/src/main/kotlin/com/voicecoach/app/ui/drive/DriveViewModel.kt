package com.voicecoach.app.ui.drive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.DrivePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.app.data.VocalProfileSnapshot
import com.voicecoach.app.data.db.VoiceCoachRepository
import com.voicecoach.app.data.db.VoiceCoachSnapshot
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.progress.ProgressionEngine
import com.voicecoach.core.progress.SpokenCoachIntroGenerator
import com.voicecoach.core.state.DriveSessionState
import com.voicecoach.core.state.DriveSessionStatus
import com.voicecoach.core.state.MonotonicGeneration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class DriveUiState(
    val sessionState: DriveSessionState = DriveSessionState(),
    val lastVoiceFeel: VoiceFeel? = null,
    val baseRange: VocalRange = VocalRange.DEFAULT,
    val effectiveRange: VocalRange = VocalRange.DEFAULT,
    val level: Int = DailyRoutineSequencer.MIN_LEVEL,
    val spokenIntroText: String = DailyRoutineSequencer.DEFAULT_SPOKEN_INTRO,
    val keepScreenOn: Boolean = false,
    val isLoaded: Boolean = false,
) {
    val isSovtRecoveryMode: Boolean
        get() = when (sessionState.status) {
            DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED ->
                sessionState.routine?.isSovtRecoveryMode ?: (lastVoiceFeel?.requiresSafetyTrim == true)
            DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED ->
                lastVoiceFeel?.requiresSafetyTrim == true
        }

    val activeEffectiveTopNote: String
        get() {
            val activeRange = when (sessionState.status) {
                DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED ->
                    sessionState.routine?.effectiveRange ?: effectiveRange
                DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED ->
                    effectiveRange
            }
            return NoteMath.formatMidiNote(activeRange.highMidi)
        }
}

/**
 * ViewModel for eyes-free Drive Mode, wiring [DriveRoutinePlaybackCoordinator] with
 * [VoiceCoachRepository], [ProgressionEngine], [SpokenCoachIntroGenerator], and legacy
 * [DrivePreferenceStore] fallback so every Drive session gets live 30-day progress coaching,
 * rule-based progression, and immediate 2-semitone SOVT recovery after tension/fatigue check-ins.
 */
class DriveViewModel(
    private val coordinator: DriveRoutinePlaybackCoordinator,
    private val driveStore: DrivePreferenceStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onStartMediaService: () -> Unit = {},
    private val vocalProfileStore: VocalProfilePreferenceStore = InMemoryVocalProfilePreferenceStore(),
    private val repository: VoiceCoachRepository? = null,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private data class PendingFeelWrite(
        val token: Long,
        val feel: VoiceFeel,
        val sessionLevel: Int,
        val sessionRange: VocalRange,
        val wasSovtRecovery: Boolean,
    )

    private val storageMutex = Mutex()
    private val transitionLock = Any()
    private val loadGeneration = MonotonicGeneration(0L)
    private val writeGeneration = MonotonicGeneration(0L)
    private val keepScreenOnGen = MonotonicGeneration(0L)

    private var latestPendingFeelWrite: PendingFeelWrite? = null
    private var pendingKeepScreenOn: Boolean? = null

    private val _uiState = MutableStateFlow(DriveUiState(sessionState = coordinator.state.value))
    val uiState: StateFlow<DriveUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            coordinator.state.collect { session ->
                _uiState.update { current ->
                    if (current.sessionState == session) current else current.copy(sessionState = session)
                }
            }
        }
        viewModelScope.launch {
            vocalProfileStore.changeCounter
                .drop(1)
                .collect {
                    reloadDrivePreferences()
                }
        }
        if (repository != null) {
            viewModelScope.launch {
                repository.state
                    .drop(1)
                    .collect { repoSnap ->
                        if (repoSnap.profile.isLoaded) {
                            applyRepoSnapshot(repoSnap)
                        }
                    }
            }
        }
        reloadDrivePreferences()
    }

    fun reloadDrivePreferences() {
        val token = synchronized(transitionLock) {
            loadGeneration.next()
        }
        viewModelScope.launch {
            if (repository != null) {
                val repoSnap = withContext(ioDispatcher) {
                    storageMutex.withLock {
                        flushLatestPendingFeelUnderLock()
                        runCatching { repository.ensureLoaded() }.getOrNull()
                    }
                }
                if (repoSnap != null) {
                    synchronized(transitionLock) {
                        if (loadGeneration.isCurrent(token)) {
                            applyRepoSnapshotLocked(repoSnap)
                        }
                    }
                    return@launch
                }
            }

            val (rawFeel, profileSnapshot) = withContext(ioDispatcher) {
                storageMutex.withLock {
                    flushLatestPendingFeelUnderLock()
                    val feel = runCatching { driveStore.readLastVoiceFeelKey() }.getOrNull()
                    val profile = runCatching { vocalProfileStore.readSnapshot() }
                        .getOrDefault(VocalProfileSnapshot())
                    feel to profile
                }
            }
            val parsedFeel = VoiceFeel.fromStorageKey(rawFeel)
            val resolvedBaseRange = profileSnapshot.calibratedRange ?: VocalRange.DEFAULT
            synchronized(transitionLock) {
                if (loadGeneration.isCurrent(token)) {
                    _uiState.update { current ->
                        current.copy(
                            lastVoiceFeel = parsedFeel,
                            baseRange = resolvedBaseRange,
                            effectiveRange = resolvedBaseRange.adaptedFor(parsedFeel),
                            isLoaded = true,
                        )
                    }
                }
            }
        }
    }

    fun startSession() {
        val snapshot = _uiState.value
        if (!snapshot.isLoaded) return
        val plan = DailyRoutineSequencer.buildRoutine(
            range = snapshot.baseRange,
            level = snapshot.level,
            priorVoiceFeel = snapshot.lastVoiceFeel,
            spokenIntroText = snapshot.spokenIntroText,
        )
        if (coordinator.startRoutine(plan)) {
            runCatching { onStartMediaService() }
        }
    }

    fun togglePlayPause() {
        when (coordinator.state.value.status) {
            DriveSessionStatus.IDLE, DriveSessionStatus.COMPLETED -> startSession()
            DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED -> coordinator.togglePauseResume()
        }
    }

    fun skipNext() {
        coordinator.skipNext()
    }

    fun skipPrev() {
        coordinator.skipPrev()
    }

    fun endSession() {
        coordinator.completeSession()
    }

    fun toggleKeepScreenOn() {
        val (nextKeepOn, token) = synchronized(transitionLock) {
            val updated = !_uiState.value.keepScreenOn
            val t = keepScreenOnGen.next()
            pendingKeepScreenOn = updated
            _uiState.update { it.copy(keepScreenOn = updated) }
            updated to t
        }
        repository?.let { repo ->
            viewModelScope.launch {
                runCatching { repo.setKeepScreenOn(nextKeepOn) }
                synchronized(transitionLock) {
                    if (keepScreenOnGen.isCurrent(token)) {
                        pendingKeepScreenOn = null
                    }
                }
            }
        }
    }

    fun submitVoiceFeel(feel: VoiceFeel) {
        if (!coordinator.submitVoiceFeel(feel)) return
        val currentSession = coordinator.state.value
        val activeRoutine = currentSession.routine
        val sessionLevel = activeRoutine?.level ?: _uiState.value.level
        val sessionRange = activeRoutine?.effectiveRange ?: _uiState.value.effectiveRange
        val wasRecovery = activeRoutine?.isSovtRecoveryMode ?: false

        val pending = synchronized(transitionLock) {
            loadGeneration.next()
            _uiState.update { current ->
                current.copy(
                    lastVoiceFeel = feel,
                    effectiveRange = current.baseRange.adaptedFor(feel),
                    isLoaded = true,
                )
            }
            val writeToken = writeGeneration.next()
            PendingFeelWrite(
                token = writeToken,
                feel = feel,
                sessionLevel = sessionLevel,
                sessionRange = sessionRange,
                wasSovtRecovery = wasRecovery,
            ).also {
                latestPendingFeelWrite = it
            }
        }
        persistFeelAsync(pending)
    }

    private fun applyRepoSnapshot(repoSnap: VoiceCoachSnapshot) {
        synchronized(transitionLock) {
            if (_uiState.value.isLoaded) {
                applyRepoSnapshotLocked(repoSnap)
            }
        }
    }

    private fun applyRepoSnapshotLocked(repoSnap: VoiceCoachSnapshot) {
        val pendingFeel = latestPendingFeelWrite?.feel
        val baseRange = repoSnap.profile.calibratedRange ?: VocalRange.DEFAULT
        val decision = ProgressionEngine.evaluate(
            baseRange = baseRange,
            currentLevel = repoSnap.profile.currentLevel,
            currentToleranceCents = repoSnap.profile.pitchToleranceCents,
            sessions = repoSnap.sessions,
            benchmarks = repoSnap.benchmarks,
        )
        val comparison = ProgressComparisonEngine.compare(
            nowEpochMs = clockEpochMs().coerceAtLeast(0L),
            window = ComparisonWindow.DAYS_30,
            benchmarks = repoSnap.benchmarks,
            sessions = repoSnap.sessions,
        )

        val resolvedFeel = pendingFeel
            ?: repoSnap.sessions.lastOrNull { it.completed }?.voiceFeel
            ?: repoSnap.profile.lastVoiceFeel
        val effectiveBase = decision.recommendedBaseRange
        val effectiveRange = if (resolvedFeel?.requiresSafetyTrim == true) {
            effectiveBase.adaptedFor(resolvedFeel)
        } else {
            decision.todayEffectiveRange
        }
        val effectiveDecision = if (resolvedFeel?.requiresSafetyTrim == true && !decision.isSovtRecovery) {
            decision.copy(
                todayEffectiveRange = effectiveRange,
                isSovtRecovery = true,
            )
        } else {
            decision
        }
        val intro = SpokenCoachIntroGenerator.generate(effectiveDecision, comparison)

        _uiState.update { current ->
            current.copy(
                lastVoiceFeel = resolvedFeel,
                baseRange = effectiveBase,
                effectiveRange = effectiveRange,
                level = effectiveDecision.recommendedLevel,
                spokenIntroText = intro,
                keepScreenOn = pendingKeepScreenOn ?: repoSnap.profile.keepScreenOn,
                isLoaded = true,
            )
        }
    }

    private fun persistFeelAsync(pending: PendingFeelWrite) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    val shouldWrite = synchronized(transitionLock) {
                        latestPendingFeelWrite?.token == pending.token &&
                            writeGeneration.isCurrent(pending.token)
                    }
                    if (shouldWrite) {
                        runCatching { driveStore.writeLastVoiceFeelKey(pending.feel.storageKey) }
                        if (repository != null) {
                            runCatching {
                                repository.recordDailySession(
                                    level = pending.sessionLevel,
                                    effectiveRange = pending.sessionRange,
                                    completed = true,
                                    voiceFeel = pending.feel,
                                    wasSovtRecovery = pending.wasSovtRecovery,
                                )
                            }
                        }
                        synchronized(transitionLock) {
                            if (latestPendingFeelWrite?.token == pending.token) {
                                latestPendingFeelWrite = null
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun flushLatestPendingFeelUnderLock() {
        val pending = synchronized(transitionLock) {
            val candidate = latestPendingFeelWrite
            if (candidate != null && writeGeneration.isCurrent(candidate.token)) {
                candidate
            } else {
                null
            }
        } ?: return

        runCatching { driveStore.writeLastVoiceFeelKey(pending.feel.storageKey) }
        repository?.let { repo ->
            runCatching {
                repo.recordDailySession(
                    level = pending.sessionLevel,
                    effectiveRange = pending.sessionRange,
                    completed = true,
                    voiceFeel = pending.feel,
                    wasSovtRecovery = pending.wasSovtRecovery,
                )
            }
        }
        synchronized(transitionLock) {
            if (latestPendingFeelWrite === pending) {
                latestPendingFeelWrite = null
            }
        }
    }

    companion object {
        fun factory(
            container: AppContainer,
            onStartMediaService: () -> Unit = {},
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(DriveViewModel::class.java)) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
                return DriveViewModel(
                    coordinator = container.driveCoordinator,
                    driveStore = container.driveStore,
                    ioDispatcher = container.ioDispatcher,
                    onStartMediaService = onStartMediaService,
                    vocalProfileStore = container.vocalProfileStore,
                    repository = container.voiceCoachRepository,
                ) as T
            }
        }
    }
}
