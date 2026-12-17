package com.voicecoach.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        VocalProfileEntity::class,
        DailySessionEntity::class,
        BenchmarkEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class VoiceCoachDatabase : RoomDatabase() {
    abstract fun voiceCoachDao(): VoiceCoachDao

    companion object {
        const val DB_NAME: String = "voicecoach.db"
    }
}
