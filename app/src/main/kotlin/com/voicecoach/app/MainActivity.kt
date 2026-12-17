package com.voicecoach.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import com.voicecoach.app.audio.DriveMediaSessionService
import com.voicecoach.app.ui.AppShellViewModel
import com.voicecoach.app.ui.VoiceCoachApp
import com.voicecoach.app.ui.drive.DriveViewModel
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
            val driveViewModel: DriveViewModel = viewModel(
                factory = DriveViewModel.factory(
                    container = container,
                    onStartMediaService = ::startDriveMediaService,
                ),
            )
            val uiState by shellViewModel.uiState.collectAsStateWithLifecycle()
            val driveUiState by driveViewModel.uiState.collectAsStateWithLifecycle()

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
                driveUiState = driveUiState,
                onDriveStart = driveViewModel::startSession,
                onDriveTogglePlayPause = driveViewModel::togglePlayPause,
                onDriveSkipPrev = driveViewModel::skipPrev,
                onDriveSkipNext = driveViewModel::skipNext,
                onDriveEndSession = driveViewModel::endSession,
                onDriveSubmitVoiceFeel = driveViewModel::submitVoiceFeel,
                onDriveToggleKeepScreenOn = driveViewModel::toggleKeepScreenOn,
            )
        }
    }

    @OptIn(UnstableApi::class)
    private fun startDriveMediaService() {
        runCatching {
            val intent = Intent(this, DriveMediaSessionService::class.java).apply {
                action = DriveMediaSessionService.ACTION_START_DRIVE_FOREGROUND
            }
            ContextCompat.startForegroundService(this, intent)
        }
    }
}
