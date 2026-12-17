package com.voicecoach.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.voicecoach.app.ui.benchmark.BenchmarkMode
import com.voicecoach.app.ui.benchmark.BenchmarkScreen
import com.voicecoach.app.ui.benchmark.BenchmarkUiState
import com.voicecoach.app.ui.drive.DriveModeScreen
import com.voicecoach.app.ui.drive.DriveUiState
import com.voicecoach.app.ui.progress.ProgressDashboardScreen
import com.voicecoach.app.ui.progress.ProgressUiState
import com.voicecoach.app.ui.theme.DarkBackground
import com.voicecoach.app.ui.theme.LocalReducedMotion
import com.voicecoach.app.ui.theme.VoiceCoachTheme
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.state.AppShellState
import com.voicecoach.core.state.AppTab
import com.voicecoach.core.state.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceCoachApp(
    uiState: AppShellState,
    onSelectTab: (AppTab) -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
    driveUiState: DriveUiState = DriveUiState(isLoaded = true),
    onDriveStart: () -> Unit = {},
    onDriveTogglePlayPause: () -> Unit = {},
    onDriveSkipPrev: () -> Unit = {},
    onDriveSkipNext: () -> Unit = {},
    onDriveEndSession: () -> Unit = {},
    onDriveSubmitVoiceFeel: (VoiceFeel) -> Unit = {},
    onDriveToggleKeepScreenOn: () -> Unit = {},
    benchmarkUiState: BenchmarkUiState = BenchmarkUiState(isLoaded = true),
    onBenchmarkRequestMicPermission: () -> Unit = {},
    onBenchmarkSelectMode: (BenchmarkMode) -> Unit = {},
    onBenchmarkStartCalibration: () -> Unit = {},
    onBenchmarkLockLowNote: () -> Unit = {},
    onBenchmarkLockHighNoteAndSave: () -> Unit = {},
    onBenchmarkStartWeekly: () -> Unit = {},
    onBenchmarkAdvancePromptNote: () -> Unit = {},
    onBenchmarkAdvanceStage: () -> Unit = {},
    onBenchmarkCancelActiveWork: () -> Unit = {},
    onBenchmarkScreenStopOrLeave: () -> Unit = {},
    progressUiState: ProgressUiState = ProgressUiState(isLoaded = true),
    onProgressSelectWindow: (ComparisonWindow) -> Unit = {},
    onProgressToggleBaselineClip: () -> Unit = {},
    onProgressToggleCurrentClip: () -> Unit = {},
    onProgressExportBackup: () -> Unit = {},
    onProgressImportBackup: () -> Unit = {},
    onProgressScreenStopOrLeave: () -> Unit = {},
) {
    if (!uiState.isSettingsLoaded ||
        !driveUiState.isLoaded ||
        !benchmarkUiState.isLoaded ||
        !progressUiState.isLoaded
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(DarkBackground)
                .testTag("startup_loading_backdrop"),
        )
        return
    }

    VoiceCoachTheme(themeMode = uiState.themeMode) {
        val reducedMotion = LocalReducedMotion.current
        val themeActionDescription = when (uiState.themeMode) {
            ThemeMode.DARK -> "Switch to warm light theme"
            ThemeMode.LIGHT -> "Switch to glare-free dark theme"
        }

        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = "VoiceCoach",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("app_title"),
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = onToggleTheme,
                            modifier = Modifier
                                .testTag("theme_toggle")
                                .semantics {
                                    stateDescription = uiState.themeMode.storageKey
                                },
                        ) {
                            Icon(
                                imageVector = when (uiState.themeMode) {
                                    ThemeMode.DARK -> Icons.Outlined.LightMode
                                    ThemeMode.LIGHT -> Icons.Outlined.DarkMode
                                },
                                contentDescription = themeActionDescription,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = uiState.selectedTab == tab,
                            onClick = { onSelectTab(tab) },
                            icon = {
                                Icon(
                                    imageVector = tab.icon(),
                                    contentDescription = tab.label,
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            alwaysShowLabel = true,
                            modifier = Modifier.testTag("tab_${tab.route}"),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (reducedMotion) {
                    TabContent(
                        tab = uiState.selectedTab,
                        themeMode = uiState.themeMode,
                        driveUiState = driveUiState,
                        onDriveStart = onDriveStart,
                        onDriveTogglePlayPause = onDriveTogglePlayPause,
                        onDriveSkipPrev = onDriveSkipPrev,
                        onDriveSkipNext = onDriveSkipNext,
                        onDriveEndSession = onDriveEndSession,
                        onDriveSubmitVoiceFeel = onDriveSubmitVoiceFeel,
                        onDriveToggleKeepScreenOn = onDriveToggleKeepScreenOn,
                        benchmarkUiState = benchmarkUiState,
                        onBenchmarkRequestMicPermission = onBenchmarkRequestMicPermission,
                        onBenchmarkSelectMode = onBenchmarkSelectMode,
                        onBenchmarkStartCalibration = onBenchmarkStartCalibration,
                        onBenchmarkLockLowNote = onBenchmarkLockLowNote,
                        onBenchmarkLockHighNoteAndSave = onBenchmarkLockHighNoteAndSave,
                        onBenchmarkStartWeekly = onBenchmarkStartWeekly,
                        onBenchmarkAdvancePromptNote = onBenchmarkAdvancePromptNote,
                        onBenchmarkAdvanceStage = onBenchmarkAdvanceStage,
                        onBenchmarkCancelActiveWork = onBenchmarkCancelActiveWork,
                        onBenchmarkScreenStopOrLeave = onBenchmarkScreenStopOrLeave,
                        progressUiState = progressUiState,
                        onProgressSelectWindow = onProgressSelectWindow,
                        onProgressToggleBaselineClip = onProgressToggleBaselineClip,
                        onProgressToggleCurrentClip = onProgressToggleCurrentClip,
                        onProgressExportBackup = onProgressExportBackup,
                        onProgressImportBackup = onProgressImportBackup,
                        onProgressScreenStopOrLeave = onProgressScreenStopOrLeave,
                    )
                } else {
                    Crossfade(
                        targetState = uiState.selectedTab,
                        animationSpec = tween(durationMillis = 150),
                        label = "tab_crossfade",
                    ) { tab ->
                        TabContent(
                            tab = tab,
                            themeMode = uiState.themeMode,
                            driveUiState = driveUiState,
                            onDriveStart = onDriveStart,
                            onDriveTogglePlayPause = onDriveTogglePlayPause,
                            onDriveSkipPrev = onDriveSkipPrev,
                            onDriveSkipNext = onDriveSkipNext,
                            onDriveEndSession = onDriveEndSession,
                            onDriveSubmitVoiceFeel = onDriveSubmitVoiceFeel,
                            onDriveToggleKeepScreenOn = onDriveToggleKeepScreenOn,
                            benchmarkUiState = benchmarkUiState,
                            onBenchmarkRequestMicPermission = onBenchmarkRequestMicPermission,
                            onBenchmarkSelectMode = onBenchmarkSelectMode,
                            onBenchmarkStartCalibration = onBenchmarkStartCalibration,
                            onBenchmarkLockLowNote = onBenchmarkLockLowNote,
                            onBenchmarkLockHighNoteAndSave = onBenchmarkLockHighNoteAndSave,
                            onBenchmarkStartWeekly = onBenchmarkStartWeekly,
                            onBenchmarkAdvancePromptNote = onBenchmarkAdvancePromptNote,
                            onBenchmarkAdvanceStage = onBenchmarkAdvanceStage,
                            onBenchmarkCancelActiveWork = onBenchmarkCancelActiveWork,
                            onBenchmarkScreenStopOrLeave = onBenchmarkScreenStopOrLeave,
                            progressUiState = progressUiState,
                            onProgressSelectWindow = onProgressSelectWindow,
                            onProgressToggleBaselineClip = onProgressToggleBaselineClip,
                            onProgressToggleCurrentClip = onProgressToggleCurrentClip,
                            onProgressExportBackup = onProgressExportBackup,
                            onProgressImportBackup = onProgressImportBackup,
                            onProgressScreenStopOrLeave = onProgressScreenStopOrLeave,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabContent(
    tab: AppTab,
    themeMode: ThemeMode,
    driveUiState: DriveUiState,
    onDriveStart: () -> Unit,
    onDriveTogglePlayPause: () -> Unit,
    onDriveSkipPrev: () -> Unit,
    onDriveSkipNext: () -> Unit,
    onDriveEndSession: () -> Unit,
    onDriveSubmitVoiceFeel: (VoiceFeel) -> Unit,
    onDriveToggleKeepScreenOn: () -> Unit,
    benchmarkUiState: BenchmarkUiState,
    onBenchmarkRequestMicPermission: () -> Unit,
    onBenchmarkSelectMode: (BenchmarkMode) -> Unit,
    onBenchmarkStartCalibration: () -> Unit,
    onBenchmarkLockLowNote: () -> Unit,
    onBenchmarkLockHighNoteAndSave: () -> Unit,
    onBenchmarkStartWeekly: () -> Unit,
    onBenchmarkAdvancePromptNote: () -> Unit,
    onBenchmarkAdvanceStage: () -> Unit,
    onBenchmarkCancelActiveWork: () -> Unit,
    onBenchmarkScreenStopOrLeave: () -> Unit,
    progressUiState: ProgressUiState,
    onProgressSelectWindow: (ComparisonWindow) -> Unit,
    onProgressToggleBaselineClip: () -> Unit,
    onProgressToggleCurrentClip: () -> Unit,
    onProgressExportBackup: () -> Unit,
    onProgressImportBackup: () -> Unit,
    onProgressScreenStopOrLeave: () -> Unit,
) {
    when (tab) {
        AppTab.DRIVE -> DriveModeScreen(
            uiState = driveUiState,
            onStartSession = onDriveStart,
            onTogglePlayPause = onDriveTogglePlayPause,
            onSkipPrev = onDriveSkipPrev,
            onSkipNext = onDriveSkipNext,
            onEndSession = onDriveEndSession,
            onSubmitVoiceFeel = onDriveSubmitVoiceFeel,
            onToggleKeepScreenOn = onDriveToggleKeepScreenOn,
        )

        AppTab.BENCHMARK -> BenchmarkScreen(
            uiState = benchmarkUiState,
            onRequestMicPermission = onBenchmarkRequestMicPermission,
            onSelectMode = onBenchmarkSelectMode,
            onStartRangeCalibration = onBenchmarkStartCalibration,
            onLockLowNote = onBenchmarkLockLowNote,
            onLockHighNoteAndSave = onBenchmarkLockHighNoteAndSave,
            onStartWeeklyBenchmark = onBenchmarkStartWeekly,
            onAdvancePromptNote = onBenchmarkAdvancePromptNote,
            onAdvanceWeeklyStage = onBenchmarkAdvanceStage,
            onCancelActiveWork = onBenchmarkCancelActiveWork,
            onScreenStopOrLeave = onBenchmarkScreenStopOrLeave,
        )

        AppTab.PROGRESS -> ProgressDashboardScreen(
            uiState = progressUiState,
            themeMode = themeMode,
            onSelectWindow = onProgressSelectWindow,
            onToggleBaselineClip = onProgressToggleBaselineClip,
            onToggleCurrentClip = onProgressToggleCurrentClip,
            onExportBackupClick = onProgressExportBackup,
            onImportBackupClick = onProgressImportBackup,
            onScreenStopOrLeave = onProgressScreenStopOrLeave,
        )
    }
}

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.DRIVE -> Icons.Outlined.DirectionsCar
    AppTab.BENCHMARK -> Icons.Outlined.GraphicEq
    AppTab.PROGRESS -> Icons.AutoMirrored.Outlined.ShowChart
}
