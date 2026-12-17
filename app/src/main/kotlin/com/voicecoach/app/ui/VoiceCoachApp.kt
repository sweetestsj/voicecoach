package com.voicecoach.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.unit.dp
import com.voicecoach.app.ui.benchmark.BenchmarkMode
import com.voicecoach.app.ui.benchmark.BenchmarkScreen
import com.voicecoach.app.ui.benchmark.BenchmarkUiState
import com.voicecoach.app.ui.drive.DriveModeScreen
import com.voicecoach.app.ui.drive.DriveUiState
import com.voicecoach.app.ui.theme.DarkBackground
import com.voicecoach.app.ui.theme.LocalReducedMotion
import com.voicecoach.app.ui.theme.VoiceCoachTheme
import com.voicecoach.core.CoreVersion
import com.voicecoach.core.music.VoiceFeel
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
) {
    if (!uiState.isSettingsLoaded || !driveUiState.isLoaded || !benchmarkUiState.isLoaded) {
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
                        reducedMotion = true,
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
                            reducedMotion = false,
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
    reducedMotion: Boolean,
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

        AppTab.PROGRESS -> PlaceholderScreen(
            testTag = "screen_progress",
            eyebrow = "COACH & BACKUP · PHASE 3b",
            title = "Progress Coach",
            subtitle = "Objective Today vs. 30/90-day comparisons and offline SAF backup.",
            highlights = listOf(
                "Rule-based progression engine tuning daily drills from your benchmark and check-ins.",
                "Voice Time Machine A/B playback comparing today's clip with baseline recordings.",
                "Storage Access Framework JSON backup export and fail-closed schema import.",
            ),
            badge = "Core Schema v${CoreVersion.SCHEMA_VERSION}",
            themeMode = themeMode,
            reducedMotion = reducedMotion,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceholderScreen(
    testTag: String,
    eyebrow: String,
    title: String,
    subtitle: String,
    highlights: List<String>,
    badge: String,
    themeMode: ThemeMode,
    reducedMotion: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = eyebrow,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Planned Capabilities",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                highlights.forEach { line ->
                    Text(
                        text = "• $line",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Shell Status",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AssistChip(
                        onClick = {},
                        enabled = false,
                        label = { Text(badge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                    AssistChip(
                        onClick = {},
                        enabled = false,
                        label = {
                            val modeLabel = if (themeMode == ThemeMode.DARK) "Dark" else "Warm Light"
                            Text(
                                text = "$modeLabel · ${if (reducedMotion) "Reduced Motion" else "Standard Motion"}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.DRIVE -> Icons.Outlined.DirectionsCar
    AppTab.BENCHMARK -> Icons.Outlined.Mic
    AppTab.PROGRESS -> Icons.Outlined.Insights
}
