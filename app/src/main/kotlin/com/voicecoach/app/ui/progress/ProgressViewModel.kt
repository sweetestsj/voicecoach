package com.voicecoach.app.ui.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.audio.ClipPlaybackState
import com.voicecoach.app.audio.VoiceTimeMachinePlayer
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.db.VoiceCoachRepository
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.progress.BackupDecodeResult
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.ProgressComparisonEngine
import com.voicecoach.core.progress.ProgressComparisonSnapshot
import com.voicecoach.core.progress.ProgressionDecision
import com.voicecoach.core.progress.ProgressionEngine
import com.voicecoach.core.progress.SpokenCoachIntroGenerator
import com.voicecoach.core.state.MonotonicGeneration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ProgressUiState(
    val selectedWindow: ComparisonWindow = ComparisonWindow.DAYS_30,
    val comparison: ProgressComparisonSnapshot = ProgressComparisonEngine.compare(
        nowEpochMs = 0L,
        window = ComparisonWindow.DAYS_30,
        benchmarks = emptyList(),
        sessions = emptyList(),
    ),
    val progression: ProgressionDecision = ProgressionEngine.evaluate(),
    val spokenIntroPreview: String = "",
    val playbackState: ClipPlaybackState = ClipPlaybackState(),
    val backupStatusMessage: String? = null,
    val backupIsError: Boolean = false,
    val isBusyBackup: Boolean = false,
    val isLoaded: Boolean = false,
)

private data class BackupUiBanner(
    val message: String? = null,
    val isError: Boolean = false,
    val isBusy: Boolean = false,
)

/**
 * Reactive ViewModel powering the Progress Coach Dashboard, Voice Time Machine A/B clip player,
 * and Storage Access Framework (SAF) JSON Backup Export/Import.
 */
class ProgressViewModel(
    private val repository: VoiceCoachRepository,
    private val timeMachinePlayer: VoiceTimeMachinePlayer,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val backupMutex = Mutex()
    private val backupGen = MonotonicGeneration(0L)
    private val clipToggleGen = MonotonicGeneration(0L)

    private val selectedWindow = MutableStateFlow(ComparisonWindow.DAYS_30)
    private val backupBanner = MutableStateFlow(BackupUiBanner())

    val uiState: StateFlow<ProgressUiState> = combine(
        repository.state,
        selectedWindow,
        timeMachinePlayer.state,
        backupBanner,
    ) { repoSnap, window, playback, banner ->
        if (!repoSnap.profile.isLoaded) {
            ProgressUiState(
                selectedWindow = window,
                playbackState = playback,
                backupStatusMessage = banner.message,
                backupIsError = banner.isError,
                isBusyBackup = banner.isBusy,
                isLoaded = false,
            )
        } else {
            val nowMs = clockEpochMs().coerceAtLeast(0L)
            val comparison = ProgressComparisonEngine.compare(
                nowEpochMs = nowMs,
                window = window,
                benchmarks = repoSnap.benchmarks,
                sessions = repoSnap.sessions,
            )
            val baseRange = repoSnap.profile.calibratedRange ?: VocalRange.DEFAULT
            val progression = ProgressionEngine.evaluate(
                baseRange = baseRange,
                currentLevel = repoSnap.profile.currentLevel,
                currentToleranceCents = repoSnap.profile.pitchToleranceCents,
                sessions = repoSnap.sessions,
                benchmarks = repoSnap.benchmarks,
            )
            val intro = SpokenCoachIntroGenerator.generate(
                decision = progression,
                comparison = comparison,
            )
            ProgressUiState(
                selectedWindow = window,
                comparison = comparison,
                progression = progression,
                spokenIntroPreview = intro,
                playbackState = playback,
                backupStatusMessage = banner.message,
                backupIsError = banner.isError,
                isBusyBackup = banner.isBusy,
                isLoaded = true,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ProgressUiState(),
    )

    init {
        viewModelScope.launch {
            repository.ensureLoaded()
        }
    }

    fun selectWindow(window: ComparisonWindow) {
        if (selectedWindow.value != window) {
            selectedWindow.value = window
        }
    }

    fun toggleBaselineClip() {
        toggleSlotClip(ClipPlaybackSlot.BASELINE)
    }

    fun toggleCurrentClip() {
        toggleSlotClip(ClipPlaybackSlot.CURRENT)
    }

    fun stopClip() {
        val token = clipToggleGen.next()
        viewModelScope.launch {
            if (clipToggleGen.isCurrent(token)) {
                timeMachinePlayer.stop()
            }
        }
    }

    fun onScreenStopOrLeave() {
        clipToggleGen.next()
        timeMachinePlayer.stopImmediateNonBlocking()
    }

    fun exportBackup(writeJson: suspend (String) -> Boolean) {
        val token = backupGen.next()
        viewModelScope.launch {
            backupMutex.withLock {
                if (!backupGen.isCurrent(token)) return@withLock
                backupBanner.value = BackupUiBanner(message = null, isError = false, isBusy = true)
                val written = runCatching {
                    val payload = repository.exportBackupJson(clockEpochMs())
                    writeJson(payload)
                }.getOrDefault(false)
                if (backupGen.isCurrent(token)) {
                    backupBanner.value = if (written) {
                        BackupUiBanner(
                            message = "JSON backup exported successfully.",
                            isError = false,
                            isBusy = false,
                        )
                    } else {
                        BackupUiBanner(
                            message = "Could not write JSON backup file.",
                            isError = true,
                            isBusy = false,
                        )
                    }
                }
            }
        }
    }

    fun importBackup(readJson: suspend () -> String?) {
        val token = backupGen.next()
        viewModelScope.launch {
            backupMutex.withLock {
                if (!backupGen.isCurrent(token)) return@withLock
                backupBanner.value = BackupUiBanner(message = null, isError = false, isBusy = true)
                val raw = runCatching { readJson() }.getOrNull()
                if (!backupGen.isCurrent(token)) return@withLock
                if (raw.isNullOrBlank()) {
                    backupBanner.value = BackupUiBanner(
                        message = "Backup file is empty or unreadable.",
                        isError = true,
                        isBusy = false,
                    )
                    return@withLock
                }

                when (val result = runCatching { repository.importBackupJson(raw) }.getOrNull()) {
                    is BackupDecodeResult.Success -> {
                        val migratedNote = result.migratedFromVersion?.let { " (migrated v$it)" } ?: ""
                        backupBanner.value = BackupUiBanner(
                            message = "Restored ${result.backup.dailySessions.size} sessions & ${result.backup.benchmarks.size} benchmarks$migratedNote.",
                            isError = false,
                            isBusy = false,
                        )
                    }

                    is BackupDecodeResult.Failure -> {
                        backupBanner.value = BackupUiBanner(
                            message = "Import failed: ${result.reason}",
                            isError = true,
                            isBusy = false,
                        )
                    }

                    null -> {
                        backupBanner.value = BackupUiBanner(
                            message = "Import failed unexpectedly; existing data preserved.",
                            isError = true,
                            isBusy = false,
                        )
                    }
                }
            }
        }
    }

    override fun onCleared() {
        clipToggleGen.next()
        timeMachinePlayer.release()
        super.onCleared()
    }

    private fun toggleSlotClip(slot: ClipPlaybackSlot) {
        val token = clipToggleGen.next()
        val snap = uiState.value
        val activeSlot = snap.playbackState.activeSlot
        val isPlaying = snap.playbackState.isPlaying
        val path = when (slot) {
            ClipPlaybackSlot.BASELINE -> snap.comparison.baselineClipPath
            ClipPlaybackSlot.CURRENT -> snap.comparison.currentClipPath
            ClipPlaybackSlot.NONE -> null
        }

        viewModelScope.launch {
            if (!clipToggleGen.isCurrent(token)) return@launch
            if (isPlaying && activeSlot == slot) {
                timeMachinePlayer.stop()
            } else if (!path.isNullOrBlank()) {
                timeMachinePlayer.playClip(slot, path)
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(ProgressViewModel::class.java)) {
                        "Unsupported ViewModel class: ${modelClass.name}"
                    }
                    return ProgressViewModel(
                        repository = container.voiceCoachRepository,
                        timeMachinePlayer = container.voiceTimeMachinePlayer,
                    ) as T
                }
            }
    }
}
