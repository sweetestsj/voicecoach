package com.voicecoach.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.voicecoach.app.ui.AppShellViewModel
import com.voicecoach.app.ui.VoiceCoachApp
import com.voicecoach.core.state.ThemeMode

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val container = (application as VoiceCoachApplication).container

        setContent {
            val shellViewModel: AppShellViewModel = viewModel(
                factory = AppShellViewModel.factory(container),
            )
            val uiState by shellViewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(uiState.isSettingsLoaded, uiState.themeMode) {
                if (uiState.isSettingsLoaded) {
                    val barStyle = when (uiState.themeMode) {
                        ThemeMode.DARK -> SystemBarStyle.dark(Color.TRANSPARENT)
                        ThemeMode.LIGHT -> SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(
                        statusBarStyle = barStyle,
                        navigationBarStyle = barStyle,
                    )
                }
            }

            VoiceCoachApp(
                uiState = uiState,
                onSelectTab = shellViewModel::selectTab,
                onToggleTheme = shellViewModel::toggleTheme,
            )
        }
    }
}
