package com.voicecoach.core.progress

import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCoachBackupCodecTest {

    @Test
    fun v2RoundTripPreservesAllFieldsPreferencesSessionsAndBenchmarks() {
        val original = VoiceCoachBackupV2(
            schemaVersion = 2,
            exportedAtEpochMs = 1_766_500_000_000L,
            themeModeKey = "light",
            keepScreenOn = true,
            calibratedLowMidi = 43,
            calibratedHighMidi = 67,
            currentLevel = 4,
            pitchToleranceCents = 20.0,
            dailySessions = listOf(
                DailySessionRecord(
                    id = "s1",
                    timestampEpochMs = 1_766_400_000_000L,
                    level = 4,
                    effectiveLowMidi = 43,
                    effectiveHighMidi = 67,
                    completed = true,
                    voiceFeel = VoiceFeel.FELT_FREE,
                    wasSovtRecovery = false,
                ),
            ),
            benchmarks = listOf(
                BenchmarkHistoryRecord(
                    id = "b1",
                    timestampEpochMs = 1_766_450_000_000L,
                    avgPitchErrorCents = 14.5,
                    holdStabilityPercent = 91.2,
                    onsetScoopCents = 8.0,
                    hasOnsetScoop = false,
                    flatDriftCents = 5.0,
                    hasFlatDrift = false,
                    cleanLowMidi = 43,
                    cleanTopMidi = 66,
                    strainedAtMidi = 67,
                    clipRelativePath = "voice_clips/clip_1766450000000.m4a",
                    clipPitchTrace = listOf(
                        PitchFrameResult(true, 220.0, 57, "A3", 0.0, 0.96, -18.0),
                    ),
                ),
            ),
        )

        val encoded = VoiceCoachBackupCodec.encode(original)
        val decoded = VoiceCoachBackupCodec.decode(encoded)
        assertTrue(decoded is BackupDecodeResult.Success)
        val success = decoded as BackupDecodeResult.Success
        assertNull(success.migratedFromVersion)
        assertEquals(original, success.backup)
    }

    @Test
    fun migratesLegacySchemaV1PayloadToCanonicalV2() {
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "theme": "light",
              "rangeLow": 45,
              "rangeHigh": 65,
              "currentLevel": 2,
              "dailySessions": [
                {
                  "id": "legacy_s1",
                  "timestampEpochMs": 1700000000000,
                  "level": 2,
                  "lowMidi": 45,
                  "highMidi": 65,
                  "completed": true,
                  "feel": "slight_tension"
                }
              ],
              "benchmarks": [
                {
                  "id": "legacy_b1",
                  "timestampEpochMs": 1700050000000,
                  "avgPitchErrorCents": 23.0,
                  "holdStabilityPercent": 82.0,
                  "topMidi": 64
                }
              ]
            }
        """.trimIndent()

        val result = VoiceCoachBackupCodec.decode(legacyV1Json)
        assertTrue(result is BackupDecodeResult.Success)
        val success = result as BackupDecodeResult.Success
        assertEquals(1, success.migratedFromVersion)
        val v2 = success.backup
        assertEquals(2, v2.schemaVersion)
        assertEquals("light", v2.themeModeKey)
        assertFalse(v2.keepScreenOn)
        assertEquals(45, v2.calibratedLowMidi)
        assertEquals(65, v2.calibratedHighMidi)
        assertEquals(2, v2.currentLevel)
        assertEquals(35.0, v2.pitchToleranceCents, 1e-6)
        assertEquals(1, v2.dailySessions.size)
        assertEquals(VoiceFeel.SLIGHT_TENSION, v2.dailySessions.first().voiceFeel)
        assertEquals(1, v2.benchmarks.size)
        assertEquals(64, v2.benchmarks.first().cleanTopMidi)
        assertTrue(v2.benchmarks.first().clipPitchTrace.isEmpty())
    }

    @Test
    fun failsClosedWithoutThrowingOnMalformedFutureNanWrongTypesAndOversizedPayloads() {
        val invalidPayloads = listOf(
            null,
            "",
            "   ",
            "{not-valid-json",
            "[]",
            """{"exportedAtEpochMs": 1000}""", // missing schemaVersion
            """{"schemaVersion": "2", "exportedAtEpochMs": 1000}""", // string schemaVersion
            """{"schemaVersion": 0, "exportedAtEpochMs": 1000}""", // unsupported v0
            """{"schemaVersion": -3, "exportedAtEpochMs": 1000}""", // negative version
            """{"schemaVersion": 99, "exportedAtEpochMs": 1000}""", // unsupported future version
            """{"schemaVersion": 2, "exportedAtEpochMs": -1}""", // negative timestamp
            """{"schemaVersion": 2, "exportedAtEpochMs": "bad"}""", // wrong timestamp type
            """{"schemaVersion": 2, "exportedAtEpochMs": 1000, "dailySessions": "not-an-array"}""",
            """{"schemaVersion": 2, "exportedAtEpochMs": 1000, "benchmarks": [{"id":"b","timestampEpochMs":10,"avgPitchErrorCents":"NaN","holdStabilityPercent":80,"onsetScoopCents":0,"flatDriftCents":0}]}""",
            """{"schemaVersion": 2, "exportedAtEpochMs": 1000, "benchmarks": [{"id":"","timestampEpochMs":10,"avgPitchErrorCents":10,"holdStabilityPercent":80,"onsetScoopCents":0,"flatDriftCents":0}]}""",
        )

        for (payload in invalidPayloads) {
            val res = VoiceCoachBackupCodec.decode(payload)
            assertTrue("Expected Failure for payload: $payload", res is BackupDecodeResult.Failure)
        }

        // Oversized payload fails closed cleanly
        val huge = "{" + " ".repeat(VoiceCoachBackupCodec.MAX_BACKUP_CHARS + 10) + "}"
        assertTrue(VoiceCoachBackupCodec.decode(huge) is BackupDecodeResult.Failure)

        // Path traversal in clipRelativePath is stripped safely while valid data imports
        val pathTraversalJson = """
            {
              "schemaVersion": 2,
              "exportedAtEpochMs": 1000,
              "benchmarks": [
                {
                  "id": "b1",
                  "timestampEpochMs": 1000,
                  "avgPitchErrorCents": 18.0,
                  "holdStabilityPercent": 88.0,
                  "onsetScoopCents": 5.0,
                  "hasOnsetScoop": false,
                  "flatDriftCents": 3.0,
                  "hasFlatDrift": false,
                  "cleanLowMidi": 45,
                  "cleanTopMidi": 64,
                  "strainedAtMidi": null,
                  "clipRelativePath": "../../etc/passwd"
                }
              ]
            }
        """.trimIndent()
        val sanitized = VoiceCoachBackupCodec.decode(pathTraversalJson) as BackupDecodeResult.Success
        assertNull(sanitized.backup.benchmarks.first().clipRelativePath)

        // Encode sanitizes non-finite doubles instead of throwing
        val dirtyBackup = VoiceCoachBackupV2(
            exportedAtEpochMs = -50L,
            pitchToleranceCents = Double.NaN,
            benchmarks = listOf(
                BenchmarkHistoryRecord(
                    id = "b_nan",
                    timestampEpochMs = 1000L,
                    avgPitchErrorCents = Double.NaN,
                    holdStabilityPercent = Double.POSITIVE_INFINITY,
                    onsetScoopCents = Double.NEGATIVE_INFINITY,
                    hasOnsetScoop = false,
                    flatDriftCents = Double.NaN,
                    hasFlatDrift = false,
                    cleanLowMidi = 45,
                    cleanTopMidi = 64,
                    strainedAtMidi = null,
                ),
            ),
        )
        val safeEncoded = VoiceCoachBackupCodec.encode(dirtyBackup)
        val decodedDirty = VoiceCoachBackupCodec.decode(safeEncoded)
        assertTrue(decodedDirty is BackupDecodeResult.Success)
    }
}
