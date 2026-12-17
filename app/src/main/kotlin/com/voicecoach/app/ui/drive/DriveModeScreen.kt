package com.voicecoach.app.ui.drive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicecoach.core.music.RoundType
import com.voicecoach.core.music.StepKind
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.state.DriveSessionStatus

@Composable
fun DriveModeScreen(
    uiState: DriveUiState,
    onStartSession: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrev: () -> Unit,
    onSkipNext: () -> Unit,
    onEndSession: () -> Unit,
    onSubmitVoiceFeel: (VoiceFeel) -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    DisposableEffect(uiState.keepScreenOn, context) {
        val window = context.findActivity()?.window
        if (uiState.keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val session = uiState.sessionState
    val currentStep = session.currentStep
    val status = session.status

    val roundLabel = when (status) {
        DriveSessionStatus.IDLE -> "Daily 4-Round Routine · Audio-Out Only"
        DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED ->
            currentStep?.round?.displayName ?: "Drive Mode"
        DriveSessionStatus.COMPLETED -> "Session Complete · 1-Tap Check-In"
    }

    val giantTargetText = when (status) {
        DriveSessionStatus.IDLE -> uiState.activeEffectiveTopNote
        DriveSessionStatus.COMPLETED -> "DONE"
        DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED -> when {
            currentStep == null -> uiState.activeEffectiveTopNote
            currentStep.round == RoundType.INTRO -> "INTRO"
            currentStep.kind == StepKind.EAR_CHECK -> "EAR CHECK"
            else -> currentStep.targetNoteName
        }
    }

    val cueSubtitle = when (status) {
        DriveSessionStatus.IDLE ->
            "12–15 min eyes-free warmup & bridge gym. Zero mic access preserves stereo A2DP."
        DriveSessionStatus.COMPLETED ->
            "Tap how your voice felt today so tomorrow adapts safely."
        DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED -> {
            val step = currentStep
            when {
                step == null -> ""
                step.spokenCue != null -> step.spokenCue!!
                else -> "${step.title} · ${step.vowelOrSyllable}"
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("screen_drive"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = roundLabel,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("drive_round_label"),
        )

        if (uiState.isSovtRecoveryMode) {
            AssistChip(
                onClick = {},
                enabled = false,
                label = {
                    Text(
                        text = "SOVT Recovery · -2 Semitones (Top ${uiState.activeEffectiveTopNote})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier.testTag("drive_recovery_badge"),
            )
        }

        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (status == DriveSessionStatus.IDLE) "TODAY'S TOP NOTE" else "TARGET",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = giantTargetText,
                    fontSize = 54.sp,
                    lineHeight = 60.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("drive_target_note"),
                )
                Text(
                    text = cueSubtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("drive_cue_subtitle"),
                )
            }
        }

        if (status != DriveSessionStatus.IDLE) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LinearProgressIndicator(
                    progress = { session.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .testTag("drive_progress_bar"),
                )
                val stepNum = (session.currentStepIndex + 1).coerceAtMost(session.totalSteps.coerceAtLeast(1))
                Text(
                    text = if (status == DriveSessionStatus.COMPLETED) {
                        "Completed ${session.totalSteps} steps"
                    } else {
                        "Step $stepNum of ${session.totalSteps}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("drive_step_counter"),
                )
            }
        }

        when (status) {
            DriveSessionStatus.IDLE -> {
                Button(
                    onClick = onStartSession,
                    enabled = uiState.isLoaded,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .testTag("drive_primary_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                    )
                    Text(
                        text = "  Start Drive Routine",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }

            DriveSessionStatus.ACTIVE, DriveSessionStatus.PAUSED -> {
                val isPlaying = status == DriveSessionStatus.ACTIVE
                Button(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .testTag("drive_primary_button"),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                    )
                    Text(
                        text = if (isPlaying) "  Pause" else "  Resume",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onSkipPrev,
                        enabled = session.currentStepIndex > 0,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .testTag("drive_prev_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SkipPrevious,
                            contentDescription = null,
                        )
                        Text(
                            text = " Prev",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    OutlinedButton(
                        onClick = onSkipNext,
                        enabled = session.currentStepIndex < session.totalSteps - 1,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .testTag("drive_next_button"),
                    ) {
                        Text(
                            text = "Next ",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Icon(
                            imageVector = Icons.Outlined.SkipNext,
                            contentDescription = null,
                        )
                    }
                }

                TextButton(
                    onClick = onEndSession,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("drive_end_button"),
                ) {
                    Text("End Session & Check In")
                }
            }

            DriveSessionStatus.COMPLETED -> {
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("drive_checkin_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Post-Drive 1-Tap Check-In",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        VoiceFeel.entries.forEach { feel ->
                            val selected = session.selectedVoiceFeel == feel
                            Button(
                                onClick = { onSubmitVoiceFeel(feel) },
                                colors = if (selected) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    )
                                } else {
                                    ButtonDefaults.filledTonalButtonColors()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .testTag("checkin_${feel.storageKey}")
                                    .semantics {
                                        stateDescription = if (selected) "selected" else "unselected"
                                    },
                            ) {
                                Text(
                                    text = if (selected) "${feel.label} ✓" else feel.label,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onStartSession,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .testTag("drive_primary_button"),
                ) {
                    Text(
                        text = "Start New Routine",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = "Keep Screen On",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Optional dash-mount visibility (screen-off playback works anytime via Media3).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = uiState.keepScreenOn,
                    onCheckedChange = { onToggleKeepScreenOn() },
                    modifier = Modifier.testTag("drive_keep_screen_on"),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
