package com.voicecoach.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.progress.ProgressionEngine
import com.voicecoach.core.state.ThemeMode

@Entity(tableName = "vocal_profile")
data class VocalProfileEntity(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val calibratedLowMidi: Int? = null,
    val calibratedHighMidi: Int? = null,
    val currentLevel: Int = DailyRoutineSequencer.MIN_LEVEL,
    val pitchToleranceCents: Double = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
    val lastVoiceFeelKey: String? = null,
    val keepScreenOn: Boolean = false,
    val themeModeKey: String = ThemeMode.DARK.storageKey,
    val updatedAtEpochMs: Long = 0L,
) {
    companion object {
        const val SINGLETON_ID: Int = 1
    }
}

@Entity(tableName = "daily_sessions")
data class DailySessionEntity(
    @PrimaryKey
    val id: String,
    val timestampEpochMs: Long,
    val level: Int,
    val effectiveLowMidi: Int,
    val effectiveHighMidi: Int,
    val completed: Boolean,
    val voiceFeelKey: String? = null,
    val wasSovtRecovery: Boolean = false,
)

@Entity(tableName = "benchmarks")
data class BenchmarkEntity(
    @PrimaryKey
    val id: String,
    val timestampEpochMs: Long,
    val avgPitchErrorCents: Double,
    val holdStabilityPercent: Double,
    val onsetScoopCents: Double,
    val hasOnsetScoop: Boolean,
    val flatDriftCents: Double,
    val hasFlatDrift: Boolean,
    val cleanLowMidi: Int?,
    val cleanTopMidi: Int?,
    val strainedAtMidi: Int?,
    val clipRelativePath: String? = null,
    val clipPitchTraceJson: String = "[]",
)
