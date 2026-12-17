package com.voicecoach.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.voicecoach.app.VoiceCoachApplication
import com.voicecoach.app.audio.CoachTtsSpeaker
import com.voicecoach.app.audio.DriveAudioFocusController
import com.voicecoach.app.audio.DriveRoutinePlaybackCoordinator
import com.voicecoach.app.audio.MediaPlayerEngine
import com.voicecoach.app.audio.MediaPlayerVoiceTimeMachinePlayer
import com.voicecoach.app.audio.PcmAudioPlayer
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.InMemoryThemePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.ui.drive.DriveViewModel
import com.voicecoach.app.ui.progress.ProgressViewModel
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.progress.BackupDecodeResult
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.state.ThemeMode
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class VoiceCoachRepositoryRoomTest {
    private lateinit var app: VoiceCoachApplication
    private lateinit var db: VoiceCoachDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, VoiceCoachDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun migratesLegacyStoresOnEmptyDbUpdatesProgressionAndRestoresAtomicallyFromJson() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_766_000_000_000L

        val legacyThemeStore = InMemoryThemePreferenceStore("light")
        val legacyDriveStore = InMemoryDrivePreferenceStore("tired")
        val legacySummary = BenchmarkSummary(
            avgPitchErrorCents = 24.0,
            holdStabilityPercent = 82.0,
            onsetScoopCents = 10.0,
            hasOnsetScoop = false,
            flatDriftCents = 5.0,
            hasFlatDrift = false,
            cleanTopMidi = 67,
            strainedAtMidi = 68,
            clipPitchTrace = listOf(PitchFrameResult(true, 220.0, 57, "A3", 0.0, 0.95, -18.0)),
            timestampEpochMs = nowMs - 86_400_000L,
        )
        val legacyProfileStore = InMemoryVocalProfilePreferenceStore(
            initialRange = VocalRange(43, 67),
            initialSummary = legacySummary,
            initialClipPath = "${app.filesDir.absolutePath}/voice_clips/clip_legacy.m4a",
        )

        val repo = RoomVoiceCoachRepository(
            dao = db.voiceCoachDao(),
            themeStore = legacyThemeStore,
            driveStore = legacyDriveStore,
            vocalProfileStore = legacyProfileStore,
            filesDir = app.filesDir,
            ioDispatcher = dispatcher,
            clockEpochMs = { nowMs },
        )

        val migrated = repo.ensureLoaded()
        assertTrue(migrated.profile.isLoaded)
        assertEquals(ThemeMode.LIGHT, migrated.profile.themeMode)
        assertEquals(VoiceFeel.TIRED, migrated.profile.lastVoiceFeel)
        assertEquals(43, migrated.profile.calibratedRange?.lowMidi)
        assertEquals(67, migrated.profile.calibratedRange?.highMidi)
        assertEquals(1, migrated.benchmarks.size)
        assertEquals("voice_clips/clip_legacy.m4a", migrated.benchmarks.first().clipRelativePath)

        // Record 3 consecutive FELT_FREE sessions -> triggers +1 semitone nudge (67 -> 68) & Lv. 2 unlock.
        repeat(3) { idx ->
            nowMs += 86_400_000L
            repo.recordDailySession(
                level = 1,
                effectiveRange = VocalRange(43, 67),
                completed = true,
                voiceFeel = VoiceFeel.FELT_FREE,
                wasSovtRecovery = false,
            )
            if (idx == 0) {
                repo.recordBenchmark(
                    summary = BenchmarkSummary(
                        avgPitchErrorCents = 14.0,
                        holdStabilityPercent = 90.0,
                        onsetScoopCents = 5.0,
                        hasOnsetScoop = false,
                        flatDriftCents = 3.0,
                        hasFlatDrift = false,
                        cleanTopMidi = 68,
                        strainedAtMidi = null,
                        clipPitchTrace = emptyList(),
                        timestampEpochMs = nowMs,
                    ),
                    cleanLowMidi = 43,
                    clipRelativePath = "voice_clips/clip_today.m4a",
                )
            }
        }
        repo.setKeepScreenOn(true)

        val beforeExport = repo.state.value
        assertEquals(3, beforeExport.sessions.size)
        assertEquals(2, beforeExport.benchmarks.size)
        assertEquals(2, beforeExport.profile.currentLevel)
        assertEquals(67, beforeExport.profile.calibratedRange?.highMidi)
        assertTrue(beforeExport.profile.keepScreenOn)

        val exportedJson = repo.exportBackupJson(nowMs)

        // Mutate DB with invalid/corrupt import -> fail-closed & existing DB rows remain 100% untouched!
        val invalidImport = repo.importBackupJson("""{"schemaVersion": 99, "exportedAtEpochMs": 1}""")
        assertTrue(invalidImport is BackupDecodeResult.Failure)
        assertEquals(3, db.voiceCoachDao().getSessionsOnce().size)
        assertEquals(2, db.voiceCoachDao().getBenchmarksOnce().size)

        // Wipe DB tables cleanly, then restore atomically from exported JSON!
        db.voiceCoachDao().clearSessions()
        db.voiceCoachDao().clearBenchmarks()
        val restoreResult = repo.importBackupJson(exportedJson)
        assertTrue(restoreResult is BackupDecodeResult.Success)

        val restored = repo.state.value
        assertEquals(3, restored.sessions.size)
        assertEquals(2, restored.benchmarks.size)
        assertEquals(ThemeMode.LIGHT, restored.profile.themeMode)
        assertTrue(restored.profile.keepScreenOn)
        assertEquals(67, restored.profile.calibratedRange?.highMidi)
        assertEquals("voice_clips/clip_today.m4a", restored.benchmarks.last().clipRelativePath)
    }

    @Test
    fun noDoubleNudgeAcrossRoomRepositoryDriveViewModelAndProgressViewModel() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            var nowMs = 1_766_000_000_000L
            val repo = RoomVoiceCoachRepository(
                dao = db.voiceCoachDao(),
                filesDir = app.filesDir,
                ioDispatcher = Dispatchers.IO,
                clockEpochMs = { nowMs },
            )
            runBlocking {
                repo.ensureLoaded()
                repo.saveCalibratedRange(VocalRange(45, 64)) // A2..E4

                repeat(3) {
                    nowMs += 86_400_000L
                    repo.recordDailySession(
                        level = 1,
                        effectiveRange = VocalRange(45, 64),
                        completed = true,
                        voiceFeel = VoiceFeel.FELT_FREE,
                        wasSovtRecovery = false,
                    )
                }
            }

            // Room must preserve calibrated baseline (64), NOT pre-nudge it to 65.
            assertEquals(64, repo.state.value.profile.calibratedRange?.highMidi)

            val coordinator = DriveRoutinePlaybackCoordinator(
                pcmPlayer = object : PcmAudioPlayer {
                    override val sampleRateHz: Int = 8_000
                    override fun setVolume(volume: Float) = Unit
                    override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
                        CompletableDeferred<Unit>().await()
                    }

                    override fun stopImmediately() = Unit
                    override fun release() = Unit
                },
                ttsSpeaker = object : CoachTtsSpeaker {
                    override fun setVolume(volume: Float) = Unit
                    override suspend fun speak(text: String, fallbackDurationMs: Long) {
                        CompletableDeferred<Unit>().await()
                    }

                    override fun stopImmediately() = Unit
                    override fun release() = Unit
                },
                focusControllerFactory = {
                    object : DriveAudioFocusController {
                        override fun requestFocus(): Boolean = true
                        override fun abandonFocus() = Unit
                        override fun onAudioFocusChange(focusChange: Int) = Unit
                    }
                },
                scope = TestScope(kotlinx.coroutines.test.UnconfinedTestDispatcher()),
                synthDispatcher = Dispatchers.Default,
                sampleRateHz = 8_000,
            )
            val player = MediaPlayerVoiceTimeMachinePlayer(
                filesDir = app.filesDir,
                ioDispatcher = Dispatchers.IO,
                engineFactory = {
                    object : MediaPlayerEngine {
                        override fun setDataSourceAndPrepare(path: String) = Unit
                        override fun start() = Unit
                        override fun setOnCompletionListener(listener: () -> Unit) = Unit
                        override fun setOnErrorListener(listener: () -> Unit) = Unit
                        override fun stopAndRelease() = Unit
                    }
                },
            )

            val driveVm = DriveViewModel(
                coordinator = coordinator,
                driveStore = InMemoryDrivePreferenceStore(),
                ioDispatcher = Dispatchers.IO,
                repository = repo,
                clockEpochMs = { nowMs },
            )
            val progressVm = ProgressViewModel(
                repository = repo,
                timeMachinePlayer = player,
                clockEpochMs = { nowMs },
            )

            runBlocking {
                withTimeout(5_000) {
                    driveVm.uiState.first { it.isLoaded }
                    progressVm.uiState.first { it.isLoaded }
                }
            }

            // Strictly +1 semitone (E4 -> F4 = 65), NEVER double-nudged to F#4 (66)!
            assertEquals(65, driveVm.uiState.value.effectiveRange.highMidi)
            assertEquals("F4", driveVm.uiState.value.activeEffectiveTopNote)
            assertEquals(65, progressVm.uiState.value.progression.recommendedBaseRange.highMidi)
            assertEquals(65, progressVm.uiState.value.progression.todayEffectiveRange.highMidi)

            coordinator.release()
            player.release()
        } finally {
            Dispatchers.resetMain()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun timeMachinePlayerConfinesClipsStrictlyInsideFilesDir() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clipsDir = File(app.filesDir, "voice_clips").apply { mkdirs() }
        val validClip = File(clipsDir, "clip_valid.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val emptyClip = File(clipsDir, "clip_empty.m4a").apply { writeBytes(ByteArray(0)) }

        val player = MediaPlayerVoiceTimeMachinePlayer(
            filesDir = app.filesDir,
            ioDispatcher = dispatcher,
            engineFactory = {
                object : MediaPlayerEngine {
                    override fun setDataSourceAndPrepare(path: String) = Unit
                    override fun start() = Unit
                    override fun setOnCompletionListener(listener: () -> Unit) = Unit
                    override fun setOnErrorListener(listener: () -> Unit) = Unit
                    override fun stopAndRelease() = Unit
                }
            },
        )

        assertNull(player.resolveConfinedClipFile(null))
        assertNull(player.resolveConfinedClipFile("../etc/passwd"))
        assertNull(player.resolveConfinedClipFile("/etc/passwd"))
        assertNull(player.resolveConfinedClipFile("voice_clips/missing.m4a"))
        assertNull(player.resolveConfinedClipFile("voice_clips/clip_empty.m4a"))

        val resolved = player.resolveConfinedClipFile("voice_clips/clip_valid.m4a")
        assertNotNull(resolved)
        assertEquals(validClip.canonicalPath, resolved!!.canonicalPath)

        assertFalse(player.playClip(com.voicecoach.app.audio.ClipPlaybackSlot.CURRENT, "../etc/passwd"))
        assertFalse(player.state.value.isPlaying)

        assertTrue(player.playClip(com.voicecoach.app.audio.ClipPlaybackSlot.CURRENT, "voice_clips/clip_valid.m4a"))
        assertTrue(player.state.value.isPlaying)

        player.stop()
        assertFalse(player.state.value.isPlaying)
        player.release()

        validClip.delete()
        emptyClip.delete()
    }
}
