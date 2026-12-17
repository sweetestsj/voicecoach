package com.voicecoach.app.ui.benchmark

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.state.BenchmarkStage
import com.voicecoach.core.state.BenchmarkSummary
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun BenchmarkScreen(
    uiState: BenchmarkUiState,
    onRequestMicPermission: () -> Unit,
    onSelectMode: (BenchmarkMode) -> Unit,
    onStartRangeCalibration: () -> Unit,
    onLockLowNote: () -> Unit,
    onLockHighNoteAndSave: () -> Unit,
    onStartWeeklyBenchmark: () -> Unit,
    onAdvancePromptNote: () -> Unit,
    onAdvanceWeeklyStage: () -> Unit,
    onCancelActiveWork: () -> Unit,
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

    val lowLabel = NoteMath.formatMidiNote(uiState.calibratedRange.lowMidi)
    val highLabel = NoteMath.formatMidiNote(uiState.calibratedRange.highMidi)
    val passLabel = NoteMath.formatMidiNote(uiState.calibratedRange.passaggioMidi)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("screen_benchmark"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "PARKED / HOME · MIC ENABLED WHEN PARKED",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "Range & Weekly Benchmark",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )

        if (!uiState.hasMicPermission) {
            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("benchmark_permission_card"),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Microphone Access (Parked Only)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "VoiceCoach opens the microphone only here while parked to measure pitch accuracy, hold stability, Strain Guard dB, and save offline .m4a clips. Drive Mode never touches the mic.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRequestMicPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("benchmark_request_permission_button"),
                    ) {
                        Text("Enable Microphone for Benchmark")
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (uiState.mode == BenchmarkMode.CALIBRATION) {
                Button(
                    onClick = { onSelectMode(BenchmarkMode.CALIBRATION) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_mode_calibration"),
                ) {
                    Text("Range Calibration", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { onSelectMode(BenchmarkMode.WEEKLY_CHECK) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_mode_weekly"),
                ) {
                    Text("Weekly Check", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                OutlinedButton(
                    onClick = { onSelectMode(BenchmarkMode.CALIBRATION) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_mode_calibration"),
                ) {
                    Text("Range Calibration", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = { onSelectMode(BenchmarkMode.WEEKLY_CHECK) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_mode_weekly"),
                ) {
                    Text("Weekly Check", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (uiState.hasCalibratedRange) "CALIBRATED RANGE" else "DEFAULT VOCAL RANGE",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "$lowLabel – $highLabel · Passaggio $passLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("benchmark_range_summary"),
                )
            }
        }

        uiState.errorMessage?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("benchmark_error_message"),
            )
        }

        uiState.statusMessage?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("benchmark_status_message"),
            )
        }

        when (uiState.mode) {
            BenchmarkMode.CALIBRATION -> RangeCalibrationCard(
                uiState = uiState,
                onStartRangeCalibration = onStartRangeCalibration,
                onLockLowNote = onLockLowNote,
                onLockHighNoteAndSave = onLockHighNoteAndSave,
                onCancelActiveWork = onCancelActiveWork,
            )

            BenchmarkMode.WEEKLY_CHECK -> WeeklyBenchmarkCard(
                uiState = uiState,
                onStartWeeklyBenchmark = onStartWeeklyBenchmark,
                onAdvancePromptNote = onAdvancePromptNote,
                onAdvanceWeeklyStage = onAdvanceWeeklyStage,
                onCancelActiveWork = onCancelActiveWork,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun RangeCalibrationCard(
    uiState: BenchmarkUiState,
    onStartRangeCalibration: () -> Unit,
    onLockLowNote: () -> Unit,
    onLockHighNoteAndSave: () -> Unit,
    onCancelActiveWork: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("benchmark_calibration_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Initial Range Calibration",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = when (uiState.calibrationPhase) {
                    CalibrationPhase.IDLE -> "Sing your lowest and highest comfortable notes to personalize Drive Mode and Passaggio drills."
                    CalibrationPhase.CAPTURING_LOW -> "Step 1/2: Sing your lowest relaxed note clearly."
                    CalibrationPhase.CAPTURING_HIGH -> "Step 2/2: Sing your highest comfortable note without straining."
                    CalibrationPhase.SAVED -> "Range saved and synced to Drive Mode."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (uiState.calibrationPhase == CalibrationPhase.CAPTURING_LOW ||
                uiState.calibrationPhase == CalibrationPhase.CAPTURING_HIGH
            ) {
                LiveNoteReadout(
                    targetMidi = null,
                    latestFrame = uiState.latestFrame,
                )
                PitchRibbonCanvas(
                    targetMidi = uiState.latestFrame?.nearestMidi,
                    pitchTrace = uiState.pitchTrace,
                )
            }

            val actionLabel = when (uiState.calibrationPhase) {
                CalibrationPhase.IDLE, CalibrationPhase.SAVED -> "Start Range Calibration"
                CalibrationPhase.CAPTURING_LOW -> "Lock Low Note"
                CalibrationPhase.CAPTURING_HIGH -> "Lock High Note & Save"
            }
            val onAction: () -> Unit = when (uiState.calibrationPhase) {
                CalibrationPhase.IDLE, CalibrationPhase.SAVED -> onStartRangeCalibration
                CalibrationPhase.CAPTURING_LOW -> onLockLowNote
                CalibrationPhase.CAPTURING_HIGH -> onLockHighNoteAndSave
            }

            Button(
                onClick = onAction,
                enabled = uiState.isLoaded && uiState.hasMicPermission,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag("calibration_action_button"),
            ) {
                Text(actionLabel)
            }

            if (uiState.calibrationPhase == CalibrationPhase.CAPTURING_LOW ||
                uiState.calibrationPhase == CalibrationPhase.CAPTURING_HIGH
            ) {
                OutlinedButton(
                    onClick = onCancelActiveWork,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_cancel_button"),
                ) {
                    Text("Cancel Calibration")
                }
            }
        }
    }
}

@Composable
private fun WeeklyBenchmarkCard(
    uiState: BenchmarkUiState,
    onStartWeeklyBenchmark: () -> Unit,
    onAdvancePromptNote: () -> Unit,
    onAdvanceWeeklyStage: () -> Unit,
    onCancelActiveWork: () -> Unit,
) {
    val checkState = uiState.checkState
    val stage = checkState.stage

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("benchmark_weekly_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!stage.isActive) {
                Text(
                    text = "2-Minute Weekly Benchmark Check",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "4 guided stages: 5-tone scale accuracy, 5s hold stability/scoop/drift, Clean Top Note (RMS dB Strain Guard), and 10–15s Voice Time Machine .m4a clip.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onStartWeeklyBenchmark,
                    enabled = uiState.isLoaded && uiState.hasMicPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .testTag("benchmark_start_button"),
                ) {
                    Text(
                        if (stage == BenchmarkStage.COMPLETED) "Run Another Benchmark" else "Start 2-Min Benchmark",
                    )
                }
            } else {
                val stageTitle = when (stage) {
                    BenchmarkStage.STAGE_1_SCALE_ACCURACY -> "Stage 1/4 · 5-Tone Pitch Accuracy"
                    BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> "Stage 2/4 · 5s Sustained Hold"
                    BenchmarkStage.STAGE_3_STRAIN_GUARD -> "Stage 3/4 · Clean Top Note (Strain Guard)"
                    BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> "Stage 4/4 · Voice Time Machine .m4a Clip"
                    else -> ""
                }
                Text(
                    text = stageTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("benchmark_stage_label"),
                )

                LiveNoteReadout(
                    targetMidi = checkState.currentTargetMidi,
                    latestFrame = uiState.latestFrame,
                )

                if (stage == BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP) {
                    AssistChip(
                        onClick = {},
                        enabled = false,
                        label = {
                            Text(
                                text = if (uiState.isRecordingClip) {
                                    "Recording 10–15s AAC .m4a clip (Mic closed for YIN)"
                                } else {
                                    "Voice Time Machine clip ready"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.testTag("benchmark_clip_recording_chip"),
                    )
                }

                PitchRibbonCanvas(
                    targetMidi = checkState.currentTargetMidi,
                    pitchTrace = uiState.pitchTrace,
                )

                if ((stage == BenchmarkStage.STAGE_1_SCALE_ACCURACY ||
                        stage == BenchmarkStage.STAGE_3_STRAIN_GUARD) &&
                    uiState.promptStepCount > 1 &&
                    uiState.promptStepIndex < uiState.promptStepCount - 1
                ) {
                    FilledTonalButton(
                        onClick = onAdvancePromptNote,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("benchmark_next_note_button"),
                    ) {
                        Text("Next Target Note (${uiState.promptStepIndex + 1}/${uiState.promptStepCount})")
                    }
                }

                val advanceLabel = when (stage) {
                    BenchmarkStage.STAGE_1_SCALE_ACCURACY -> "Continue to 5s Hold"
                    BenchmarkStage.STAGE_2_SUSTAINED_HOLD -> "Continue to Strain Guard"
                    BenchmarkStage.STAGE_3_STRAIN_GUARD -> "Continue to Time Machine Clip"
                    BenchmarkStage.STAGE_4_TIME_MACHINE_CLIP -> "Finish & Save Benchmark"
                    else -> "Next Stage"
                }
                Button(
                    onClick = onAdvanceWeeklyStage,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .testTag("benchmark_advance_button"),
                ) {
                    Text(advanceLabel)
                }

                OutlinedButton(
                    onClick = onCancelActiveWork,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("benchmark_cancel_button"),
                ) {
                    Text("Cancel Benchmark")
                }
            }
        }
    }

    val summaryToShow = checkState.summary ?: uiState.latestSavedSummary
    if (!stage.isActive && summaryToShow != null) {
        BenchmarkSummaryCard(
            summary = summaryToShow,
            clipPath = uiState.savedClipPath,
        )
    }
}

@Composable
private fun LiveNoteReadout(
    targetMidi: Int?,
    latestFrame: com.voicecoach.core.pitch.PitchFrameResult?,
) {
    val targetText = targetMidi?.let { NoteMath.formatMidiNote(it) }
        ?: latestFrame?.takeIf { it.isVoiced }?.noteName
        ?: "--"
    val centsText = if (latestFrame != null && latestFrame.isVoiced) {
        val targetHz = targetMidi?.let { NoteMath.midiToHz(it) }
        val signedCents = (if (targetHz != null && targetHz > 0.0) {
            NoteMath.centsBetween(latestFrame.frequencyHz, targetHz) ?: latestFrame.centsError
        } else {
            latestFrame.centsError
        }).takeIf { it.isFinite() }
        val safeRmsDb = latestFrame.rmsDb.takeIf { it.isFinite() }?.coerceIn(-120.0, 0.0)
        when {
            signedCents != null && safeRmsDb != null -> {
                val sign = if (signedCents >= 0.0) "+" else ""
                String.format(Locale.ROOT, "%s%.0f cents · %.0f dB", sign, signedCents, safeRmsDb)
            }
            signedCents != null -> {
                val sign = if (signedCents >= 0.0) "+" else ""
                String.format(Locale.ROOT, "%s%.0f cents", sign, signedCents)
            }
            else -> "Listening for clear vocal tone..."
        }
    } else {
        "Listening for clear vocal tone..."
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = targetText,
            fontSize = 44.sp,
            lineHeight = 50.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("benchmark_target_note"),
        )
        Text(
            text = centsText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("benchmark_live_readout"),
        )
    }
}

@Composable
private fun BenchmarkSummaryCard(
    summary: BenchmarkSummary,
    clipPath: String?,
) {
    val safePitchError = summary.avgPitchErrorCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
    val safeStability = summary.holdStabilityPercent
        .takeIf { it.isFinite() }
        ?.coerceIn(0.0, 100.0)
        ?.roundToInt()
        ?: 0
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("benchmark_summary_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Latest Benchmark Summary",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = String.format(
                    Locale.ROOT,
                    "5-Tone Pitch Error: ±%.1f cents",
                    safePitchError,
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Hold Stability: $safeStability% · Onset Scoop: ${if (summary.hasOnsetScoop) "Detected" else "Clean"} · Flat Drift: ${if (summary.hasFlatDrift) "Detected" else "Steady"}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val cleanNote = summary.cleanTopMidi?.let { NoteMath.formatMidiNote(it) } ?: "--"
            val strainNote = summary.strainedAtMidi?.let { " (Strain @ ${NoteMath.formatMidiNote(it)})" } ?: ""
            Text(
                text = "Clean Top Note: $cleanNote$strainNote",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (!clipPath.isNullOrBlank()) {
                    "Voice Time Machine Clip: ${File(clipPath).name}"
                } else {
                    "Voice Time Machine Clip: Not recorded"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("benchmark_clip_status"),
            )
        }
    }
}
