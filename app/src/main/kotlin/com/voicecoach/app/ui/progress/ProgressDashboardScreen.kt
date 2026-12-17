package com.voicecoach.app.ui.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.voicecoach.app.audio.ClipPlaybackSlot
import com.voicecoach.app.ui.theme.LocalReducedMotion
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.progress.ComparisonWindow
import com.voicecoach.core.progress.ProgressComparisonSnapshot
import com.voicecoach.core.state.ThemeMode
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProgressDashboardScreen(
    uiState: ProgressUiState,
    themeMode: ThemeMode,
    onSelectWindow: (ComparisonWindow) -> Unit,
    onToggleBaselineClip: () -> Unit,
    onToggleCurrentClip: () -> Unit,
    onExportBackupClick: () -> Unit,
    onImportBackupClick: () -> Unit,
    onScreenStopOrLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                onScreenStopOrLeave()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onScreenStopOrLeave()
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val themeLabel = when (themeMode) {
        ThemeMode.DARK -> "Dark"
        ThemeMode.LIGHT -> "Warm Light"
    }
    val motionLabel = if (reducedMotion) "Reduced Motion" else "Standard Motion"
    val comparison = uiState.comparison
    val progression = uiState.progression

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("screen_progress"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "PROGRESS COACH & BACKUP",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "Vocal Progress Dashboard",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )

        // Window Selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WindowButton(
                label = "30 Days",
                selected = uiState.selectedWindow == ComparisonWindow.DAYS_30,
                onClick = { onSelectWindow(ComparisonWindow.DAYS_30) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("progress_window_30d"),
            )
            WindowButton(
                label = "90 Days",
                selected = uiState.selectedWindow == ComparisonWindow.DAYS_90,
                onClick = { onSelectWindow(ComparisonWindow.DAYS_90) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("progress_window_90d"),
            )
            WindowButton(
                label = "All-Time",
                selected = uiState.selectedWindow == ComparisonWindow.ALL_TIME,
                onClick = { onSelectWindow(ComparisonWindow.ALL_TIME) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("progress_window_all"),
            )
        }

        // Delta Comparison Card
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("progress_deltas_card"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = when (uiState.selectedWindow) {
                        ComparisonWindow.DAYS_30 -> "Today vs. 30 Days Ago"
                        ComparisonWindow.DAYS_90 -> "Today vs. 90 Days Ago"
                        ComparisonWindow.ALL_TIME -> "Today vs. First Benchmark"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )

                Text(
                    text = formatPitchErrorLine(comparison),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("progress_pitch_delta"),
                )
                Text(
                    text = formatStabilityLine(comparison),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("progress_stability_delta"),
                )
                Text(
                    text = formatRangeLine(comparison),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("progress_range_delta"),
                )
                Text(
                    text = String.format(
                        Locale.ROOT,
                        "Free-Voice Rate: %.0f%% · Streak: %d d · %d sessions in window",
                        comparison.freeVoiceSessionRatePercent.takeIf { it.isFinite() } ?: 0.0,
                        comparison.currentStreakDays,
                        comparison.sessionsInWindow,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("progress_consistency_line"),
                )
            }
        }

        // Rule-Based Progression Status Card
        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("progress_progression_card"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Rule-Based Progression · Lv. ${progression.recommendedLevel}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Pitch Tolerance: ±${progression.pitchToleranceCents.roundToInt()}¢ · Effective Top: ${NoteMath.formatMidiNote(progression.todayEffectiveRange.highMidi)} · ${if (progression.recommendedLevel >= 3) "Ear Checks Active" else "Ear Checks at Lv. 3"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("progress_level_tolerance_line"),
                )
                Text(
                    text = progression.reasonSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Voice Time Machine A/B Player Card
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("progress_timemachine_card"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Voice Time Machine (A/B Clips)",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val baselineLabel = when (uiState.selectedWindow) {
                    ComparisonWindow.DAYS_30 -> "30 Days Ago"
                    ComparisonWindow.DAYS_90 -> "90 Days Ago"
                    ComparisonWindow.ALL_TIME -> "First Clip"
                }
                val isPlayingBaseline = uiState.playbackState.isPlaying &&
                    uiState.playbackState.activeSlot == ClipPlaybackSlot.BASELINE
                val isPlayingCurrent = uiState.playbackState.isPlaying &&
                    uiState.playbackState.activeSlot == ClipPlaybackSlot.CURRENT

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onToggleBaselineClip,
                        enabled = !comparison.baselineClipPath.isNullOrBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .testTag("progress_play_baseline_button"),
                    ) {
                        Text(
                            text = if (isPlayingBaseline) "Stop $baselineLabel" else "Play $baselineLabel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Button(
                        onClick = onToggleCurrentClip,
                        enabled = !comparison.currentClipPath.isNullOrBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .testTag("progress_play_today_button"),
                    ) {
                        Text(
                            text = if (isPlayingCurrent) "Stop Today" else "Play Today",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val playbackHint = when {
                    uiState.playbackState.lastError != null -> uiState.playbackState.lastError
                    isPlayingBaseline -> "Playing $baselineLabel clip..."
                    isPlayingCurrent -> "Playing Today's clip..."
                    comparison.baselineClipPath == null && comparison.currentClipPath == null ->
                        "Record Weekly Benchmarks to unlock honest A/B clip comparisons."
                    else -> "Tap either button to compare recordings side-by-side."
                }
                Text(
                    text = playbackHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (uiState.playbackState.lastError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("progress_playback_status"),
                )
            }
        }

        // SAF JSON Backup & Restore Card
        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("progress_backup_card"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Offline JSON Backup & Restore",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onExportBackupClick,
                        enabled = !uiState.isBusyBackup,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .testTag("progress_export_backup_button"),
                    ) {
                        Text("Export JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportBackupClick,
                        enabled = !uiState.isBusyBackup,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .testTag("progress_import_backup_button"),
                    ) {
                        Text("Import JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                uiState.backupStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (uiState.backupIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("progress_backup_status"),
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AssistChip(
                onClick = {},
                enabled = false,
                label = { Text("$themeLabel · $motionLabel") },
                modifier = Modifier.testTag("progress_motion_chip"),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun WindowButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selected) {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 44.dp),
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 44.dp),
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun formatPitchErrorLine(snap: ProgressComparisonSnapshot): String {
    val curr = snap.currentPitchErrorCents?.takeIf { it.isFinite() }?.roundToInt()
    val base = snap.baselinePitchErrorCents?.takeIf { it.isFinite() }?.roundToInt()
    val delta = snap.pitchErrorDeltaCents?.takeIf { it.isFinite() }?.roundToInt()
    return when {
        curr != null && base != null && delta != null -> {
            val deltaStr = if (delta <= 0) "${delta}¢" else "+${delta}¢"
            "Pitch Error: ±${base}¢ → ±${curr}¢ ($deltaStr)"
        }
        curr != null -> "Pitch Error: ±${curr}¢"
        else -> "Pitch Error: --"
    }
}

private fun formatStabilityLine(snap: ProgressComparisonSnapshot): String {
    val curr = snap.currentStabilityPercent?.takeIf { it.isFinite() }?.roundToInt()
    val base = snap.baselineStabilityPercent?.takeIf { it.isFinite() }?.roundToInt()
    val delta = snap.stabilityDeltaPercent?.takeIf { it.isFinite() }?.roundToInt()
    return when {
        curr != null && base != null && delta != null -> {
            val deltaStr = if (delta >= 0) "+${delta}%" else "${delta}%"
            "Hold Stability: ${base}% → ${curr}% ($deltaStr)"
        }
        curr != null -> "Hold Stability: ${curr}%"
        else -> "Hold Stability: --"
    }
}

private fun formatRangeLine(snap: ProgressComparisonSnapshot): String {
    val delta = snap.cleanTopDeltaSemitones
    return when {
        snap.hasBaselineComparison && delta != null -> {
            val deltaStr = if (delta >= 0) "+${delta} st" else "$delta st"
            "Clean Range: ${snap.baselineRangeLabel} → ${snap.currentRangeLabel} ($deltaStr)"
        }
        snap.hasBenchmarks -> "Clean Range: ${snap.currentRangeLabel}"
        else -> "Clean Range: --"
    }
}
