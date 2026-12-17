package com.voicecoach.app.data.db

import com.voicecoach.app.data.DrivePreferenceStore
import com.voicecoach.app.data.InMemoryDrivePreferenceStore
import com.voicecoach.app.data.InMemoryThemePreferenceStore
import com.voicecoach.app.data.InMemoryVocalProfilePreferenceStore
import com.voicecoach.app.data.ThemePreferenceStore
import com.voicecoach.app.data.VocalProfilePreferenceStore
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.progress.BackupDecodeResult
import com.voicecoach.core.progress.BenchmarkHistoryRecord
import com.voicecoach.core.progress.DailySessionRecord
import com.voicecoach.core.progress.ProgressionEngine
import com.voicecoach.core.progress.VoiceCoachBackupCodec
import com.voicecoach.core.progress.VoiceCoachBackupV2
import com.voicecoach.core.state.BenchmarkSummary
import com.voicecoach.core.state.ThemeMode
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class VocalProfileState(
    val calibratedRange: VocalRange? = null,
    val currentLevel: Int = DailyRoutineSequencer.MIN_LEVEL,
    val pitchToleranceCents: Double = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
    val lastVoiceFeel: VoiceFeel? = null,
    val keepScreenOn: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val updatedAtEpochMs: Long = 0L,
    val isLoaded: Boolean = false,
)

data class VoiceCoachSnapshot(
    val profile: VocalProfileState = VocalProfileState(),
    val sessions: List<DailySessionRecord> = emptyList(),
    val benchmarks: List<BenchmarkHistoryRecord> = emptyList(),
)

interface VoiceCoachRepository {
    val state: StateFlow<VoiceCoachSnapshot>
    val restoreCounter: StateFlow<Long>
    suspend fun ensureLoaded(): VoiceCoachSnapshot
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setKeepScreenOn(enabled: Boolean)
    suspend fun recordDailySession(
        level: Int,
        effectiveRange: VocalRange,
        completed: Boolean,
        voiceFeel: VoiceFeel?,
        wasSovtRecovery: Boolean,
        sessionId: String? = null,
    )

    suspend fun recordBenchmark(
        summary: BenchmarkSummary,
        cleanLowMidi: Int?,
        clipRelativePath: String?,
        benchmarkId: String? = null,
    )

    suspend fun saveCalibratedRange(range: VocalRange)
    suspend fun exportBackupJson(nowEpochMs: Long? = null): String
    suspend fun importBackupJson(rawJson: String): BackupDecodeResult
}

/**
 * Room SQLite-backed repository with `Mutex`-serialized initialization, one-time migration from
 * legacy SharedPreferences stores when Room is empty, reactive [StateFlow] updates, and atomic
 * `@Transaction` JSON backup restore.
 */
class RoomVoiceCoachRepository(
    private val dao: VoiceCoachDao,
    private val themeStore: ThemePreferenceStore = InMemoryThemePreferenceStore(),
    private val driveStore: DrivePreferenceStore = InMemoryDrivePreferenceStore(),
    private val vocalProfileStore: VocalProfilePreferenceStore = InMemoryVocalProfilePreferenceStore(),
    private val filesDir: File? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : VoiceCoachRepository {

    private val repoMutex = Mutex()
    private val idCounter = AtomicLong(0L)
    private val repoScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val traceJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var initialized = false
    private val _state = MutableStateFlow(VoiceCoachSnapshot())
    override val state: StateFlow<VoiceCoachSnapshot> = _state.asStateFlow()
    private val _restoreCounter = MutableStateFlow(0L)
    override val restoreCounter: StateFlow<Long> = _restoreCounter.asStateFlow()

    init {
        repoScope.launch {
            ensureLoaded()
            combine(
                dao.observeProfile(),
                dao.observeSessions(),
                dao.observeBenchmarks(),
            ) { profileEntity, sessionEntities, benchmarkEntities ->
                if (profileEntity == null) {
                    null
                } else {
                    mapSnapshot(
                        profileEntity = profileEntity,
                        sessionEntities = sessionEntities,
                        benchmarkEntities = benchmarkEntities,
                    )
                }
            }.collect { snap ->
                if (snap != null) {
                    _state.value = snap
                }
            }
        }
    }

    override suspend fun ensureLoaded(): VoiceCoachSnapshot = withContext(ioDispatcher) {
        repoMutex.withLock {
            ensureInitializedLocked()
            readAndPublishSnapshotLocked()
        }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        withContext(ioDispatcher) {
            repoMutex.withLock {
                val profile = ensureInitializedLocked()
                val updated = profile.copy(
                    themeModeKey = mode.storageKey,
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                )
                dao.upsertProfile(updated)
                runCatching { themeStore.writeThemeKey(mode.storageKey) }
                readAndPublishSnapshotLocked()
            }
        }
    }

    override suspend fun setKeepScreenOn(enabled: Boolean) {
        withContext(ioDispatcher) {
            repoMutex.withLock {
                val profile = ensureInitializedLocked()
                val updated = profile.copy(
                    keepScreenOn = enabled,
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                )
                dao.upsertProfile(updated)
                readAndPublishSnapshotLocked()
            }
        }
    }

    override suspend fun recordDailySession(
        level: Int,
        effectiveRange: VocalRange,
        completed: Boolean,
        voiceFeel: VoiceFeel?,
        wasSovtRecovery: Boolean,
        sessionId: String?,
    ) {
        withContext(ioDispatcher) {
            repoMutex.withLock {
                val profile = ensureInitializedLocked()
                val ts = clockEpochMs().coerceAtLeast(0L)
                val safeRange = VocalRange.sanitized(
                    lowMidi = effectiveRange.lowMidi,
                    highMidi = effectiveRange.highMidi,
                    passaggioMidi = effectiveRange.passaggioMidi,
                )
                val entity = DailySessionEntity(
                    id = sessionId?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "session_${ts}_${idCounter.incrementAndGet()}",
                    timestampEpochMs = ts,
                    level = level.coerceIn(DailyRoutineSequencer.MIN_LEVEL, DailyRoutineSequencer.MAX_LEVEL),
                    effectiveLowMidi = safeRange.lowMidi,
                    effectiveHighMidi = safeRange.highMidi,
                    completed = completed,
                    voiceFeelKey = voiceFeel?.storageKey,
                    wasSovtRecovery = wasSovtRecovery,
                )
                dao.insertSession(entity)

                val allSessions = dao.getSessionsOnce().map(::toDomainSession)
                val allBenchmarks = dao.getBenchmarksOnce().map(::toDomainBenchmark)
                val baseRange = profileToRange(profile) ?: VocalRange.DEFAULT
                val decision = ProgressionEngine.evaluate(
                    baseRange = baseRange,
                    currentLevel = profile.currentLevel,
                    currentToleranceCents = profile.pitchToleranceCents,
                    sessions = allSessions,
                    benchmarks = allBenchmarks,
                )

                val updatedProfile = profile.copy(
                    currentLevel = decision.recommendedLevel,
                    pitchToleranceCents = decision.pitchToleranceCents,
                    lastVoiceFeelKey = voiceFeel?.storageKey ?: profile.lastVoiceFeelKey,
                    updatedAtEpochMs = ts,
                )
                dao.upsertProfile(updatedProfile)

                if (voiceFeel != null) {
                    runCatching { driveStore.writeLastVoiceFeelKey(voiceFeel.storageKey) }
                }
                readAndPublishSnapshotLocked()
            }
        }
    }

    override suspend fun recordBenchmark(
        summary: BenchmarkSummary,
        cleanLowMidi: Int?,
        clipRelativePath: String?,
        benchmarkId: String?,
    ) {
        withContext(ioDispatcher) {
            repoMutex.withLock {
                val profile = ensureInitializedLocked()
                val ts = summary.timestampEpochMs.coerceAtLeast(0L)
                val safeRelClip = normalizeClipRelativePath(clipRelativePath, filesDir)
                val safeLow = cleanLowMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
                val safeTop = summary.cleanTopMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
                val safeStrain = summary.strainedAtMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
                val safeTrace = summary.clipPitchTrace.take(600).filter {
                    it.frequencyHz.isFinite() && it.centsError.isFinite() && it.confidence.isFinite() && it.rmsDb.isFinite()
                }
                val encodedTrace = runCatching { traceJson.encodeToString(safeTrace) }.getOrDefault("[]")

                val entity = BenchmarkEntity(
                    id = benchmarkId?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "bench_${ts}_${idCounter.incrementAndGet()}",
                    timestampEpochMs = ts,
                    avgPitchErrorCents = summary.avgPitchErrorCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    holdStabilityPercent = summary.holdStabilityPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0,
                    onsetScoopCents = summary.onsetScoopCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    hasOnsetScoop = summary.hasOnsetScoop,
                    flatDriftCents = summary.flatDriftCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    hasFlatDrift = summary.hasFlatDrift,
                    cleanLowMidi = safeLow,
                    cleanTopMidi = safeTop,
                    strainedAtMidi = safeStrain,
                    clipRelativePath = safeRelClip,
                    clipPitchTraceJson = encodedTrace,
                )
                dao.insertBenchmark(entity)

                val allSessions = dao.getSessionsOnce().map(::toDomainSession)
                val allBenchmarks = dao.getBenchmarksOnce().map(::toDomainBenchmark)
                val baseRange = profileToRange(profile) ?: VocalRange.DEFAULT
                val decision = ProgressionEngine.evaluate(
                    baseRange = baseRange,
                    currentLevel = profile.currentLevel,
                    currentToleranceCents = profile.pitchToleranceCents,
                    sessions = allSessions,
                    benchmarks = allBenchmarks,
                )
                val updatedProfile = profile.copy(
                    currentLevel = decision.recommendedLevel,
                    pitchToleranceCents = decision.pitchToleranceCents,
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                )
                dao.upsertProfile(updatedProfile)
                runCatching { vocalProfileStore.writeLatestBenchmark(summary, safeRelClip) }
                readAndPublishSnapshotLocked()
            }
        }
    }

    override suspend fun saveCalibratedRange(range: VocalRange) {
        val safe = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        withContext(ioDispatcher) {
            repoMutex.withLock {
                val profile = ensureInitializedLocked()
                val updated = profile.copy(
                    calibratedLowMidi = safe.lowMidi,
                    calibratedHighMidi = safe.highMidi,
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                )
                dao.upsertProfile(updated)
                runCatching { vocalProfileStore.writeCalibratedRange(safe) }
                readAndPublishSnapshotLocked()
            }
        }
    }

    override suspend fun exportBackupJson(nowEpochMs: Long?): String = withContext(ioDispatcher) {
        repoMutex.withLock {
            val profile = ensureInitializedLocked()
            val sessions = dao.getSessionsOnce().map(::toDomainSession)
            val benchmarks = dao.getBenchmarksOnce().map(::toDomainBenchmark)
            val ts = (nowEpochMs ?: clockEpochMs()).coerceAtLeast(0L)
            val backup = VoiceCoachBackupV2(
                schemaVersion = VoiceCoachBackupCodec.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = ts,
                themeModeKey = ThemeMode.fromStorageKey(profile.themeModeKey).storageKey,
                keepScreenOn = profile.keepScreenOn,
                calibratedLowMidi = profile.calibratedLowMidi,
                calibratedHighMidi = profile.calibratedHighMidi,
                currentLevel = profile.currentLevel,
                pitchToleranceCents = profile.pitchToleranceCents,
                dailySessions = sessions,
                benchmarks = benchmarks,
            )
            VoiceCoachBackupCodec.encode(backup)
        }
    }

    override suspend fun importBackupJson(rawJson: String): BackupDecodeResult {
        val decoded = VoiceCoachBackupCodec.decode(rawJson)
        if (decoded !is BackupDecodeResult.Success) {
            return decoded
        }
        val backup = decoded.backup
        withContext(ioDispatcher) {
            repoMutex.withLock {
                ensureInitializedLocked()
                val safeRange = if (backup.calibratedLowMidi != null && backup.calibratedHighMidi != null) {
                    VocalRange.sanitized(backup.calibratedLowMidi!!, backup.calibratedHighMidi!!)
                } else {
                    null
                }
                val latestFeel = backup.dailySessions
                    .sortedWith(compareBy<DailySessionRecord> { it.timestampEpochMs }.thenBy { it.id })
                    .lastOrNull { it.completed && it.voiceFeel != null }
                    ?.voiceFeel

                val profileEntity = VocalProfileEntity(
                    id = VocalProfileEntity.SINGLETON_ID,
                    calibratedLowMidi = safeRange?.lowMidi,
                    calibratedHighMidi = safeRange?.highMidi,
                    currentLevel = backup.currentLevel.coerceIn(
                        DailyRoutineSequencer.MIN_LEVEL,
                        DailyRoutineSequencer.MAX_LEVEL,
                    ),
                    pitchToleranceCents = backup.pitchToleranceCents,
                    lastVoiceFeelKey = latestFeel?.storageKey,
                    keepScreenOn = backup.keepScreenOn,
                    themeModeKey = ThemeMode.fromStorageKey(backup.themeModeKey).storageKey,
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                )
                val sessionEntities = backup.dailySessions.map { s ->
                    DailySessionEntity(
                        id = s.id,
                        timestampEpochMs = s.timestampEpochMs,
                        level = s.level,
                        effectiveLowMidi = s.effectiveLowMidi,
                        effectiveHighMidi = s.effectiveHighMidi,
                        completed = s.completed,
                        voiceFeelKey = s.voiceFeel?.storageKey,
                        wasSovtRecovery = s.wasSovtRecovery,
                    )
                }
                val benchmarkEntities = backup.benchmarks.map { b ->
                    val encodedTrace = runCatching { traceJson.encodeToString(b.clipPitchTrace) }.getOrDefault("[]")
                    BenchmarkEntity(
                        id = b.id,
                        timestampEpochMs = b.timestampEpochMs,
                        avgPitchErrorCents = b.avgPitchErrorCents,
                        holdStabilityPercent = b.holdStabilityPercent,
                        onsetScoopCents = b.onsetScoopCents,
                        hasOnsetScoop = b.hasOnsetScoop,
                        flatDriftCents = b.flatDriftCents,
                        hasFlatDrift = b.hasFlatDrift,
                        cleanLowMidi = b.cleanLowMidi,
                        cleanTopMidi = b.cleanTopMidi,
                        strainedAtMidi = b.strainedAtMidi,
                        clipRelativePath = VoiceCoachBackupCodec.sanitizeClipRelativePath(b.clipRelativePath),
                        clipPitchTraceJson = encodedTrace,
                    )
                }

                dao.replaceAllFromBackup(profileEntity, sessionEntities, benchmarkEntities)

                // Sync or clear legacy SharedPreferences bridges cleanly.
                runCatching { themeStore.writeThemeKey(profileEntity.themeModeKey) }
                if (latestFeel != null) {
                    runCatching { driveStore.writeLastVoiceFeelKey(latestFeel.storageKey) }
                } else {
                    runCatching { driveStore.clear() }
                }
                if (safeRange == null && backup.benchmarks.isEmpty()) {
                    runCatching { vocalProfileStore.clear() }
                } else {
                    if (safeRange != null) {
                        runCatching { vocalProfileStore.writeCalibratedRange(safeRange) }
                    }
                    val latestBench = backup.benchmarks.maxByOrNull { it.timestampEpochMs }
                    if (latestBench != null) {
                        runCatching {
                            vocalProfileStore.writeLatestBenchmark(
                                BenchmarkSummary(
                                    avgPitchErrorCents = latestBench.avgPitchErrorCents,
                                    holdStabilityPercent = latestBench.holdStabilityPercent,
                                    onsetScoopCents = latestBench.onsetScoopCents,
                                    hasOnsetScoop = latestBench.hasOnsetScoop,
                                    flatDriftCents = latestBench.flatDriftCents,
                                    hasFlatDrift = latestBench.hasFlatDrift,
                                    cleanTopMidi = latestBench.cleanTopMidi,
                                    strainedAtMidi = latestBench.strainedAtMidi,
                                    clipPitchTrace = latestBench.clipPitchTrace,
                                    timestampEpochMs = latestBench.timestampEpochMs,
                                ),
                                latestBench.clipRelativePath,
                            )
                        }
                    }
                }

                readAndPublishSnapshotLocked()
                _restoreCounter.value += 1L
            }
        }
        return decoded
    }

    private suspend fun ensureInitializedLocked(): VocalProfileEntity {
        val existing = dao.getProfileOnce()
        if (existing != null) {
            initialized = true
            return existing
        }

        // One-time legacy preference migration when Room DB starts empty.
        val legacyTheme = ThemeMode.fromStorageKey(runCatching { themeStore.readThemeKey() }.getOrNull())
        val legacyFeel = VoiceFeel.fromStorageKey(runCatching { driveStore.readLastVoiceFeelKey() }.getOrNull())
        val legacyProfile = runCatching { vocalProfileStore.readSnapshot() }.getOrNull()
        val legacyRange = legacyProfile?.calibratedRange
        val ts = clockEpochMs().coerceAtLeast(0L)

        val migratedProfile = VocalProfileEntity(
            id = VocalProfileEntity.SINGLETON_ID,
            calibratedLowMidi = legacyRange?.lowMidi,
            calibratedHighMidi = legacyRange?.highMidi,
            currentLevel = DailyRoutineSequencer.MIN_LEVEL,
            pitchToleranceCents = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            lastVoiceFeelKey = legacyFeel?.storageKey,
            keepScreenOn = false,
            themeModeKey = legacyTheme.storageKey,
            updatedAtEpochMs = ts,
        )
        dao.upsertProfile(migratedProfile)

        val legacySummary = legacyProfile?.latestBenchmarkSummary
        if (legacySummary != null && dao.getBenchmarksOnce().isEmpty()) {
            val relClip = normalizeClipRelativePath(legacyProfile.latestClipPath, filesDir)
            val trace = runCatching { traceJson.encodeToString(legacySummary.clipPitchTrace) }.getOrDefault("[]")
            dao.insertBenchmark(
                BenchmarkEntity(
                    id = "migrated_bench_${legacySummary.timestampEpochMs.coerceAtLeast(0L)}",
                    timestampEpochMs = legacySummary.timestampEpochMs.coerceAtLeast(0L),
                    avgPitchErrorCents = legacySummary.avgPitchErrorCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    holdStabilityPercent = legacySummary.holdStabilityPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0,
                    onsetScoopCents = legacySummary.onsetScoopCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    hasOnsetScoop = legacySummary.hasOnsetScoop,
                    flatDriftCents = legacySummary.flatDriftCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                    hasFlatDrift = legacySummary.hasFlatDrift,
                    cleanLowMidi = legacyRange?.lowMidi,
                    cleanTopMidi = legacySummary.cleanTopMidi,
                    strainedAtMidi = legacySummary.strainedAtMidi,
                    clipRelativePath = relClip,
                    clipPitchTraceJson = trace,
                ),
            )
        }

        initialized = true
        return migratedProfile
    }

    private suspend fun readAndPublishSnapshotLocked(): VoiceCoachSnapshot {
        val profile = dao.getProfileOnce() ?: ensureInitializedLocked()
        val sessions = dao.getSessionsOnce()
        val benchmarks = dao.getBenchmarksOnce()
        val snap = mapSnapshot(profile, sessions, benchmarks)
        _state.value = snap
        return snap
    }

    private fun mapSnapshot(
        profileEntity: VocalProfileEntity,
        sessionEntities: List<DailySessionEntity>,
        benchmarkEntities: List<BenchmarkEntity>,
    ): VoiceCoachSnapshot {
        val range = profileToRange(profileEntity)
        val profileState = VocalProfileState(
            calibratedRange = range,
            currentLevel = profileEntity.currentLevel.coerceIn(
                DailyRoutineSequencer.MIN_LEVEL,
                DailyRoutineSequencer.MAX_LEVEL,
            ),
            pitchToleranceCents = profileEntity.pitchToleranceCents
                .takeIf { it.isFinite() }
                ?.coerceIn(10.0, 50.0)
                ?: ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            lastVoiceFeel = VoiceFeel.fromStorageKey(profileEntity.lastVoiceFeelKey),
            keepScreenOn = profileEntity.keepScreenOn,
            themeMode = ThemeMode.fromStorageKey(profileEntity.themeModeKey),
            updatedAtEpochMs = profileEntity.updatedAtEpochMs.coerceAtLeast(0L),
            isLoaded = true,
        )
        return VoiceCoachSnapshot(
            profile = profileState,
            sessions = sessionEntities.map(::toDomainSession),
            benchmarks = benchmarkEntities.map(::toDomainBenchmark),
        )
    }

    private fun profileToRange(profileEntity: VocalProfileEntity): VocalRange? {
        val low = profileEntity.calibratedLowMidi ?: return null
        val high = profileEntity.calibratedHighMidi ?: return null
        if (low !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI ||
            high !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI ||
            high - low < VocalRange.MIN_SPAN_SEMITONES
        ) {
            return null
        }
        return VocalRange.sanitized(low, high)
    }

    private fun toDomainSession(e: DailySessionEntity): DailySessionRecord = DailySessionRecord(
        id = e.id,
        timestampEpochMs = e.timestampEpochMs,
        level = e.level,
        effectiveLowMidi = e.effectiveLowMidi,
        effectiveHighMidi = e.effectiveHighMidi,
        completed = e.completed,
        voiceFeel = VoiceFeel.fromStorageKey(e.voiceFeelKey),
        wasSovtRecovery = e.wasSovtRecovery,
    )

    private fun toDomainBenchmark(e: BenchmarkEntity): BenchmarkHistoryRecord {
        val trace = runCatching {
            traceJson.decodeFromString<List<PitchFrameResult>>(e.clipPitchTraceJson)
        }.getOrDefault(emptyList())
        return BenchmarkHistoryRecord(
            id = e.id,
            timestampEpochMs = e.timestampEpochMs,
            avgPitchErrorCents = e.avgPitchErrorCents,
            holdStabilityPercent = e.holdStabilityPercent,
            onsetScoopCents = e.onsetScoopCents,
            hasOnsetScoop = e.hasOnsetScoop,
            flatDriftCents = e.flatDriftCents,
            hasFlatDrift = e.hasFlatDrift,
            cleanLowMidi = e.cleanLowMidi,
            cleanTopMidi = e.cleanTopMidi,
            strainedAtMidi = e.strainedAtMidi,
            clipRelativePath = VoiceCoachBackupCodec.sanitizeClipRelativePath(e.clipRelativePath),
            clipPitchTrace = trace,
        )
    }

    companion object {
        fun normalizeClipRelativePath(rawPath: String?, filesDir: File? = null): String? {
            if (rawPath.isNullOrBlank()) return null
            val trimmed = rawPath.trim()
            VoiceCoachBackupCodec.sanitizeClipRelativePath(trimmed)?.let { return it }
            if (filesDir != null) {
                val rootPath = runCatching { filesDir.canonicalFile.path }.getOrNull() ?: return null
                val candidatePath = runCatching { File(trimmed).canonicalFile.path }.getOrNull() ?: return null
                val prefix = if (rootPath.endsWith(File.separator)) rootPath else "$rootPath${File.separator}"
                if (candidatePath.startsWith(prefix)) {
                    val rel = candidatePath.removePrefix(prefix).replace(File.separatorChar, '/')
                    return VoiceCoachBackupCodec.sanitizeClipRelativePath(rel)
                }
            }
            return null
        }
    }
}

/**
 * In-memory [VoiceCoachRepository] used by unit/Robolectric tests that construct [AppContainer]
 * without a Room database, preserving identical legacy store migration, progression evaluation,
 * and fail-closed JSON backup semantics.
 */
class InMemoryVoiceCoachRepository(
    private val themeStore: ThemePreferenceStore = InMemoryThemePreferenceStore(),
    private val driveStore: DrivePreferenceStore = InMemoryDrivePreferenceStore(),
    private val vocalProfileStore: VocalProfilePreferenceStore = InMemoryVocalProfilePreferenceStore(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    initialSnapshot: VoiceCoachSnapshot? = null,
) : VoiceCoachRepository {

    private val mutex = Mutex()
    private val idCounter = AtomicLong(0L)
    private var initialized = initialSnapshot != null

    private val _state = MutableStateFlow(initialSnapshot ?: VoiceCoachSnapshot())
    override val state: StateFlow<VoiceCoachSnapshot> = _state.asStateFlow()
    private val _restoreCounter = MutableStateFlow(0L)
    override val restoreCounter: StateFlow<Long> = _restoreCounter.asStateFlow()

    override suspend fun ensureLoaded(): VoiceCoachSnapshot = withContext(ioDispatcher) {
        mutex.withLock {
            ensureInitializedLocked()
        }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        withContext(ioDispatcher) {
            mutex.withLock {
                val snap = ensureInitializedLocked()
                _state.value = snap.copy(
                    profile = snap.profile.copy(
                        themeMode = mode,
                        updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                    ),
                )
                runCatching { themeStore.writeThemeKey(mode.storageKey) }
            }
        }
    }

    override suspend fun setKeepScreenOn(enabled: Boolean) {
        withContext(ioDispatcher) {
            mutex.withLock {
                val snap = ensureInitializedLocked()
                _state.value = snap.copy(
                    profile = snap.profile.copy(
                        keepScreenOn = enabled,
                        updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                    ),
                )
            }
        }
    }

    override suspend fun recordDailySession(
        level: Int,
        effectiveRange: VocalRange,
        completed: Boolean,
        voiceFeel: VoiceFeel?,
        wasSovtRecovery: Boolean,
        sessionId: String?,
    ) {
        withContext(ioDispatcher) {
            mutex.withLock {
                val snap = ensureInitializedLocked()
                val ts = clockEpochMs().coerceAtLeast(0L)
                val safeRange = VocalRange.sanitized(effectiveRange.lowMidi, effectiveRange.highMidi, effectiveRange.passaggioMidi)
                val record = DailySessionRecord(
                    id = sessionId?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "session_${ts}_${idCounter.incrementAndGet()}",
                    timestampEpochMs = ts,
                    level = level.coerceIn(DailyRoutineSequencer.MIN_LEVEL, DailyRoutineSequencer.MAX_LEVEL),
                    effectiveLowMidi = safeRange.lowMidi,
                    effectiveHighMidi = safeRange.highMidi,
                    completed = completed,
                    voiceFeel = voiceFeel,
                    wasSovtRecovery = wasSovtRecovery,
                )
                val updatedSessions = snap.sessions + record
                val baseRange = snap.profile.calibratedRange ?: VocalRange.DEFAULT
                val decision = ProgressionEngine.evaluate(
                    baseRange = baseRange,
                    currentLevel = snap.profile.currentLevel,
                    currentToleranceCents = snap.profile.pitchToleranceCents,
                    sessions = updatedSessions,
                    benchmarks = snap.benchmarks,
                )
                _state.value = snap.copy(
                    profile = snap.profile.copy(
                        currentLevel = decision.recommendedLevel,
                        pitchToleranceCents = decision.pitchToleranceCents,
                        lastVoiceFeel = voiceFeel ?: snap.profile.lastVoiceFeel,
                        updatedAtEpochMs = ts,
                    ),
                    sessions = updatedSessions,
                )
                if (voiceFeel != null) {
                    runCatching { driveStore.writeLastVoiceFeelKey(voiceFeel.storageKey) }
                }
            }
        }
    }

    override suspend fun recordBenchmark(
        summary: BenchmarkSummary,
        cleanLowMidi: Int?,
        clipRelativePath: String?,
        benchmarkId: String?,
    ) {
        withContext(ioDispatcher) {
            mutex.withLock {
                val snap = ensureInitializedLocked()
                val ts = summary.timestampEpochMs.coerceAtLeast(0L)
                val safeClip = RoomVoiceCoachRepository.normalizeClipRelativePath(clipRelativePath)
                val record = BenchmarkHistoryRecord.fromSummary(
                    id = benchmarkId?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "bench_${ts}_${idCounter.incrementAndGet()}",
                    summary = summary,
                    cleanLowMidi = cleanLowMidi,
                    clipRelativePath = safeClip,
                )
                val updatedBenchmarks = snap.benchmarks + record
                val baseRange = snap.profile.calibratedRange ?: VocalRange.DEFAULT
                val decision = ProgressionEngine.evaluate(
                    baseRange = baseRange,
                    currentLevel = snap.profile.currentLevel,
                    currentToleranceCents = snap.profile.pitchToleranceCents,
                    sessions = snap.sessions,
                    benchmarks = updatedBenchmarks,
                )
                _state.value = snap.copy(
                    profile = snap.profile.copy(
                        currentLevel = decision.recommendedLevel,
                        pitchToleranceCents = decision.pitchToleranceCents,
                        updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                    ),
                    benchmarks = updatedBenchmarks,
                )
                runCatching { vocalProfileStore.writeLatestBenchmark(summary, safeClip) }
            }
        }
    }

    override suspend fun saveCalibratedRange(range: VocalRange) {
        val safe = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        withContext(ioDispatcher) {
            mutex.withLock {
                val snap = ensureInitializedLocked()
                _state.value = snap.copy(
                    profile = snap.profile.copy(
                        calibratedRange = safe,
                        updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                    ),
                )
                runCatching { vocalProfileStore.writeCalibratedRange(safe) }
            }
        }
    }

    override suspend fun exportBackupJson(nowEpochMs: Long?): String = withContext(ioDispatcher) {
        mutex.withLock {
            val snap = ensureInitializedLocked()
            VoiceCoachBackupCodec.encode(
                VoiceCoachBackupV2(
                    schemaVersion = VoiceCoachBackupCodec.CURRENT_SCHEMA_VERSION,
                    exportedAtEpochMs = (nowEpochMs ?: clockEpochMs()).coerceAtLeast(0L),
                    themeModeKey = snap.profile.themeMode.storageKey,
                    keepScreenOn = snap.profile.keepScreenOn,
                    calibratedLowMidi = snap.profile.calibratedRange?.lowMidi,
                    calibratedHighMidi = snap.profile.calibratedRange?.highMidi,
                    currentLevel = snap.profile.currentLevel,
                    pitchToleranceCents = snap.profile.pitchToleranceCents,
                    dailySessions = snap.sessions,
                    benchmarks = snap.benchmarks,
                ),
            )
        }
    }

    override suspend fun importBackupJson(rawJson: String): BackupDecodeResult {
        val decoded = VoiceCoachBackupCodec.decode(rawJson)
        if (decoded !is BackupDecodeResult.Success) {
            return decoded
        }
        val b = decoded.backup
        withContext(ioDispatcher) {
            mutex.withLock {
                val safeRange = if (b.calibratedLowMidi != null && b.calibratedHighMidi != null) {
                    VocalRange.sanitized(b.calibratedLowMidi!!, b.calibratedHighMidi!!)
                } else {
                    null
                }
                val latestFeel = b.dailySessions
                    .sortedWith(compareBy<DailySessionRecord> { it.timestampEpochMs }.thenBy { it.id })
                    .lastOrNull { it.completed && it.voiceFeel != null }
                    ?.voiceFeel

                val profile = VocalProfileState(
                    calibratedRange = safeRange,
                    currentLevel = b.currentLevel,
                    pitchToleranceCents = b.pitchToleranceCents,
                    lastVoiceFeel = latestFeel,
                    keepScreenOn = b.keepScreenOn,
                    themeMode = ThemeMode.fromStorageKey(b.themeModeKey),
                    updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                    isLoaded = true,
                )
                initialized = true
                _state.value = VoiceCoachSnapshot(
                    profile = profile,
                    sessions = b.dailySessions,
                    benchmarks = b.benchmarks,
                )
                runCatching { themeStore.writeThemeKey(profile.themeMode.storageKey) }
                if (latestFeel != null) {
                    runCatching { driveStore.writeLastVoiceFeelKey(latestFeel.storageKey) }
                } else {
                    runCatching { driveStore.clear() }
                }
                if (safeRange == null && b.benchmarks.isEmpty()) {
                    runCatching { vocalProfileStore.clear() }
                } else if (safeRange != null) {
                    runCatching { vocalProfileStore.writeCalibratedRange(safeRange) }
                }
                _restoreCounter.value += 1L
            }
        }
        return decoded
    }

    private fun ensureInitializedLocked(): VoiceCoachSnapshot {
        if (initialized) {
            return _state.value
        }
        val theme = ThemeMode.fromStorageKey(runCatching { themeStore.readThemeKey() }.getOrNull())
        val feel = VoiceFeel.fromStorageKey(runCatching { driveStore.readLastVoiceFeelKey() }.getOrNull())
        val legacyProfile = runCatching { vocalProfileStore.readSnapshot() }.getOrNull()
        val legacySummary = legacyProfile?.latestBenchmarkSummary
        val initialBenchmarks = if (legacySummary != null) {
            listOf(
                BenchmarkHistoryRecord.fromSummary(
                    id = "migrated_bench_${legacySummary.timestampEpochMs.coerceAtLeast(0L)}",
                    summary = legacySummary,
                    cleanLowMidi = legacyProfile.calibratedRange?.lowMidi,
                    clipRelativePath = RoomVoiceCoachRepository.normalizeClipRelativePath(legacyProfile.latestClipPath),
                ),
            )
        } else {
            emptyList()
        }
        val snap = VoiceCoachSnapshot(
            profile = VocalProfileState(
                calibratedRange = legacyProfile?.calibratedRange,
                currentLevel = DailyRoutineSequencer.MIN_LEVEL,
                pitchToleranceCents = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
                lastVoiceFeel = feel,
                keepScreenOn = false,
                themeMode = theme,
                updatedAtEpochMs = clockEpochMs().coerceAtLeast(0L),
                isLoaded = true,
            ),
            sessions = emptyList(),
            benchmarks = initialBenchmarks,
        )
        initialized = true
        _state.value = snap
        return snap
    }
}
