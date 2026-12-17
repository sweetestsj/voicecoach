package com.voicecoach.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.voicecoach.app.data.AppContainer
import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.core.state.AppShellState
import com.voicecoach.core.state.AppShellStateMachine
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.MonotonicGeneration
import com.voicecoach.core.state.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Thin Android ViewModel delegating shell navigation, glare-free theme state, and
 * anti-flash startup readiness to [AppShellStateMachine] in `:core`.
 */
class AppShellViewModel(
    private val themeStore: ThemePreferenceStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val stateMachine = AppShellStateMachine()
    private val writeGeneration = MonotonicGeneration(0L)

    val uiState: StateFlow<AppShellState> = stateMachine.state

    init {
        reloadPersistedTheme()
    }

    fun reloadPersistedTheme() {
        val token = stateMachine.beginSettingsLoad()
        viewModelScope.launch {
            val rawKey = withContext(ioDispatcher) {
                runCatching { themeStore.readThemeKey() }.getOrNull()
            }
            stateMachine.completeSettingsLoadFromKey(token, rawKey)
        }
    }

    fun selectTab(tab: AppTab) {
        stateMachine.selectTab(tab)
    }

    fun toggleTheme() {
        val previous = stateMachine.current.themeMode
        val next = stateMachine.toggleTheme()
        if (next != previous) {
            persistThemeAsync(next)
        }
    }

    fun setTheme(mode: ThemeMode) {
        val changed = stateMachine.setTheme(mode)
        if (changed) {
            persistThemeAsync(mode)
        }
    }

    private fun persistThemeAsync(mode: ThemeMode) {
        val writeToken = writeGeneration.next()
        viewModelScope.launch {
            withContext(ioDispatcher) {
                if (writeGeneration.isCurrent(writeToken)) {
                    runCatching { themeStore.writeThemeKey(mode.storageKey) }
                }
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
                    ) as T
                }
            }
    }
}
