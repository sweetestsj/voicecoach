package com.voicecoach.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface VoiceCoachDao {
    @Query("SELECT * FROM vocal_profile WHERE id = 1")
    fun observeProfile(): Flow<VocalProfileEntity?>

    @Query("SELECT * FROM daily_sessions ORDER BY timestampEpochMs ASC, id ASC")
    fun observeSessions(): Flow<List<DailySessionEntity>>

    @Query("SELECT * FROM benchmarks ORDER BY timestampEpochMs ASC, id ASC")
    fun observeBenchmarks(): Flow<List<BenchmarkEntity>>

    @Query("SELECT * FROM vocal_profile WHERE id = 1")
    suspend fun getProfileOnce(): VocalProfileEntity?

    @Query("SELECT * FROM daily_sessions ORDER BY timestampEpochMs ASC, id ASC")
    suspend fun getSessionsOnce(): List<DailySessionEntity>

    @Query("SELECT * FROM benchmarks ORDER BY timestampEpochMs ASC, id ASC")
    suspend fun getBenchmarksOnce(): List<BenchmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: VocalProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: DailySessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessions(sessions: List<DailySessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBenchmark(benchmark: BenchmarkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBenchmarks(benchmarks: List<BenchmarkEntity>)

    @Query("DELETE FROM daily_sessions")
    suspend fun clearSessions()

    @Query("DELETE FROM benchmarks")
    suspend fun clearBenchmarks()

    @Transaction
    suspend fun replaceAllFromBackup(
        profile: VocalProfileEntity,
        sessions: List<DailySessionEntity>,
        benchmarks: List<BenchmarkEntity>,
    ) {
        clearSessions()
        clearBenchmarks()
        upsertProfile(profile)
        if (sessions.isNotEmpty()) {
            insertSessions(sessions)
        }
        if (benchmarks.isNotEmpty()) {
            insertBenchmarks(benchmarks)
        }
    }
}
