package com.voicecoach.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.app.data.db.VoiceCoachRepository
import com.voicecoach.core.state.AppShellState
import com.voicecoach.core.state.AppShellStateMachine
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.MonotonicGeneration
import com.voicecoach.core.state.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Thin Android ViewModel delegating shell navigation, glare-free theme state, and
 * anti-flash startup readiness to [AppShellStateMachine] in `:core`.
 *
 * Persistence reads and writes are serialized via [storageMutex] and guarded by
 * monotonic generation tokens so multi-threaded [ioDispatcher] pools can neither reorder
 * writes nor allow stale reads to overwrite newer user selections.
 */
class AppShellViewModel(
    private val themeStore: ThemePreferenceStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val repository: VoiceCoachRepository? = null,
) : ViewModel() {

    private data class PendingWrite(
        val token: Long,
        val mode: ThemeMode,
    )

    private val stateMachine = AppShellStateMachine()
    private val writeGeneration = MonotonicGeneration(0L)
    private val storageMutex = Mutex()
    private val transitionLock = Any()

    private var latestPendingWrite: PendingWrite? = null

    val uiState: StateFlow<AppShellState> = stateMachine.state

    init {
        reloadPersistedTheme()
        if (repository != null) {
            viewModelScope.launch {
                repository.restoreCounter
                    .drop(1)
                    .collect {
                        val snap = repository.state.value
                        if (!snap.profile.isLoaded) return@collect
                        val hasPending = synchronized(transitionLock) { latestPendingWrite != null }
                        if (!hasPending) {
                            stateMachine.setTheme(snap.profile.themeMode)
                        }
                    }
            }
        }
    }

    fun reloadPersistedTheme() {
        val token = synchronized(transitionLock) {
            stateMachine.beginSettingsLoad()
        }
        viewModelScope.launch {
            val rawKey = withContext(ioDispatcher) {
                storageMutex.withLock {
                    flushLatestPendingWriteUnderStorageLock()
                    val repoSnap = repository?.let { runCatching { it.ensureLoaded() }.getOrNull() }
                    repoSnap?.profile?.themeMode?.storageKey
                        ?: runCatching { themeStore.readThemeKey() }.getOrNull()
                }
            }
            stateMachine.completeSettingsLoadFromKey(token, rawKey)
        }
    }

    fun selectTab(tab: AppTab) {
        stateMachine.selectTab(tab)
    }

    fun toggleTheme() {
        val pending = synchronized(transitionLock) {
            val updated = stateMachine.toggleTheme()
            val token = writeGeneration.next()
            PendingWrite(token = token, mode = updated.themeMode).also {
                latestPendingWrite = it
            }
        }
        persistThemeAsync(pending.token, pending.mode)
    }

    fun setTheme(mode: ThemeMode) {
        val pending = synchronized(transitionLock) {
            val changed = stateMachine.setTheme(mode)
            if (changed) {
                val token = writeGeneration.next()
                PendingWrite(token = token, mode = mode).also {
                    latestPendingWrite = it
                }
            } else {
                null
            }
        }
        if (pending != null) {
            persistThemeAsync(pending.token, pending.mode)
        }
    }

    private fun persistThemeAsync(writeToken: Long, mode: ThemeMode) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    val shouldWrite = synchronized(transitionLock) {
                        latestPendingWrite?.token == writeToken &&
                            writeGeneration.isCurrent(writeToken)
                    }
                    if (shouldWrite) {
                        runCatching { themeStore.writeThemeKey(mode.storageKey) }
                        repository?.let { runCatching { it.setThemeMode(mode) } }
                        synchronized(transitionLock) {
                            if (latestPendingWrite?.token == writeToken) {
                                latestPendingWrite = null
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun flushLatestPendingWriteUnderStorageLock() {
        val pending = synchronized(transitionLock) {
            val candidate = latestPendingWrite
            if (candidate != null && writeGeneration.isCurrent(candidate.token)) {
                candidate
            } else {
                null
            }
        } ?: return

        runCatching { themeStore.writeThemeKey(pending.mode.storageKey) }
        repository?.let { runCatching { it.setThemeMode(pending.mode) } }
        synchronized(transitionLock) {
            if (latestPendingWrite === pending) {
                latestPendingWrite = null
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(AppShellViewModel::class.java)) {
                        "Unsupported ViewModel class: ${modelClass.name}"
                    }
                    return AppShellViewModel(
                        themeStore = container.themeStore,
                        ioDispatcher = container.ioDispatcher,
                        repository = container.voiceCoachRepository,
                    ) as T
                }
            }
    }
}
