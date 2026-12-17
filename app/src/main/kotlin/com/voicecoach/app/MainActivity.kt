package com.voicecoach.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import com.voicecoach.app.audio.DriveMediaSessionService
import com.voicecoach.app.ui.AppShellViewModel
import com.voicecoach.app.ui.VoiceCoachApp
import com.voicecoach.app.ui.benchmark.BenchmarkViewModel
import com.voicecoach.app.ui.drive.DriveViewModel
import com.voicecoach.app.ui.progress.ProgressViewModel
import com.voicecoach.core.progress.VoiceCoachBackupCodec
import com.voicecoach.core.state.ThemeMode
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val container = (application as VoiceCoachApplication).container
        val initialMicGranted = hasRecordAudioPermission()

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
            val benchmarkViewModel: BenchmarkViewModel = viewModel(
                factory = BenchmarkViewModel.factory(
                    container = container,
                    initialHasMicPermission = initialMicGranted,
                ),
            )
            val progressViewModel: ProgressViewModel = viewModel(
                factory = ProgressViewModel.factory(container),
            )
            val uiState by shellViewModel.uiState.collectAsStateWithLifecycle()
            val driveUiState by driveViewModel.uiState.collectAsStateWithLifecycle()
            val benchmarkUiState by benchmarkViewModel.uiState.collectAsStateWithLifecycle()
            val progressUiState by progressViewModel.uiState.collectAsStateWithLifecycle()

            val micPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                benchmarkViewModel.updateMicPermission(granted)
            }

            val exportBackupLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/json"),
            ) { uri ->
                if (uri != null) {
                    progressViewModel.exportBackup { payload ->
                        withContext(container.ioDispatcher) {
                            writeTextToUri(uri, payload)
                        }
                    }
                }
            }

            val importBackupLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) {
                    progressViewModel.importBackup {
                        withContext(container.ioDispatcher) {
                            readTextFromUri(uri)
                        }
                    }
                }
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        benchmarkViewModel.updateMicPermission(hasRecordAudioPermission())
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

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
                benchmarkUiState = benchmarkUiState,
                onBenchmarkRequestMicPermission = {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onBenchmarkSelectMode = benchmarkViewModel::selectMode,
                onBenchmarkStartCalibration = benchmarkViewModel::startRangeCalibration,
                onBenchmarkLockLowNote = benchmarkViewModel::lockLowNote,
                onBenchmarkLockHighNoteAndSave = benchmarkViewModel::lockHighNoteAndSave,
                onBenchmarkStartWeekly = benchmarkViewModel::startWeeklyBenchmark,
                onBenchmarkAdvancePromptNote = benchmarkViewModel::advancePromptNote,
                onBenchmarkAdvanceStage = benchmarkViewModel::advanceWeeklyStage,
                onBenchmarkCancelActiveWork = { benchmarkViewModel.cancelActiveWork() },
                onBenchmarkScreenStopOrLeave = benchmarkViewModel::onScreenStopOrLeave,
                progressUiState = progressUiState,
                onProgressSelectWindow = progressViewModel::selectWindow,
                onProgressToggleBaselineClip = progressViewModel::toggleBaselineClip,
                onProgressToggleCurrentClip = progressViewModel::toggleCurrentClip,
                onProgressExportBackup = {
                    exportBackupLauncher.launch("voicecoach_backup.json")
                },
                onProgressImportBackup = {
                    importBackupLauncher.launch(arrayOf("application/json", "text/*"))
                },
                onProgressScreenStopOrLeave = progressViewModel::onScreenStopOrLeave,
            )
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun writeTextToUri(uri: Uri, content: String): Boolean {
        return runCatching {
            contentResolver.openOutputStream(uri)?.use { stream ->
                stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(content)
                }
                true
            } ?: false
        }.getOrDefault(false)
    }

    private fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                val text = stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = StringBuilder()
                    val chunk = CharArray(4_096)
                    var total = 0
                    while (true) {
                        val n = reader.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > VoiceCoachBackupCodec.MAX_BACKUP_CHARS) {
                            return@readTextFromUri null
                        }
                        buffer.append(chunk, 0, n)
                    }
                    buffer.toString()
                }
                text
            }
        }.getOrNull()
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
