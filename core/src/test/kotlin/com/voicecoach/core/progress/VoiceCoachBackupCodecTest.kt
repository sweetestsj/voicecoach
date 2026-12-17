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

    @Test
    fun unsafeClipRelativePathsAreStrippedWhileSafeRelativePathsArePreserved() {
        val unsafePaths = listOf(
            "/data/clip.m4a",
            "/etc/passwd",
            "\\data\\clip.m4a",
            "C:\\clip.m4a",
            "file:///etc/passwd",
            "voice_clips/clip\u0000.m4a",
            "../clip.m4a",
            "voice_clips/./clip.m4a",
            "voice_clips//clip.m4a",
            "a".repeat(300),
        )

        for (unsafe in unsafePaths) {
            val encoded = VoiceCoachBackupCodec.encode(
                VoiceCoachBackupV2(
                    exportedAtEpochMs = 1_000L,
                    benchmarks = listOf(
                        BenchmarkHistoryRecord(
                            id = "b_unsafe",
                            timestampEpochMs = 1_000L,
                            avgPitchErrorCents = 15.0,
                            holdStabilityPercent = 90.0,
                            onsetScoopCents = 5.0,
                            hasOnsetScoop = false,
                            flatDriftCents = 3.0,
                            hasFlatDrift = false,
                            cleanLowMidi = 45,
                            cleanTopMidi = 64,
                            strainedAtMidi = null,
                            clipRelativePath = unsafe,
                        ),
                    ),
                ),
            )
            val decoded = VoiceCoachBackupCodec.decode(encoded) as BackupDecodeResult.Success
            assertNull("Unsafe path should be stripped during encode/decode: $unsafe", decoded.backup.benchmarks.first().clipRelativePath)

            // Also verify direct JSON import with the un-sanitized string strips it cleanly.
            val rawJson = """
                {
                  "schemaVersion": 2,
                  "exportedAtEpochMs": 1000,
                  "benchmarks": [
                    {
                      "id": "b1",
                      "timestampEpochMs": 1000,
                      "avgPitchErrorCents": 15.0,
                      "holdStabilityPercent": 90.0,
                      "onsetScoopCents": 5.0,
                      "hasOnsetScoop": false,
                      "flatDriftCents": 3.0,
                      "hasFlatDrift": false,
                      "cleanLowMidi": 45,
                      "cleanTopMidi": 64,
                      "strainedAtMidi": null,
                      "clipRelativePath": ${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), unsafe)}
                    }
                  ]
                }
            """.trimIndent()
            val decodedRaw = VoiceCoachBackupCodec.decode(rawJson) as BackupDecodeResult.Success
            assertNull("Unsafe raw JSON path should be stripped: $unsafe", decodedRaw.backup.benchmarks.first().clipRelativePath)
        }

        val validEncoded = VoiceCoachBackupCodec.encode(
            VoiceCoachBackupV2(
                exportedAtEpochMs = 1_000L,
                benchmarks = listOf(
                    BenchmarkHistoryRecord(
                        id = "b_safe",
                        timestampEpochMs = 1_000L,
                        avgPitchErrorCents = 15.0,
                        holdStabilityPercent = 90.0,
                        onsetScoopCents = 5.0,
                        hasOnsetScoop = false,
                        flatDriftCents = 3.0,
                        hasFlatDrift = false,
                        cleanLowMidi = 45,
                        cleanTopMidi = 64,
                        strainedAtMidi = null,
                        clipRelativePath = "voice_clips/clip_123.m4a",
                    ),
                ),
            ),
        )
        val validDecoded = VoiceCoachBackupCodec.decode(validEncoded) as BackupDecodeResult.Success
        assertEquals("voice_clips/clip_123.m4a", validDecoded.backup.benchmarks.first().clipRelativePath)
    }

    @Test
    fun encodeSanitizesDirtySessionsAndBenchmarksForDecodeEncodeSymmetry() {
        val dirtyBackup = VoiceCoachBackupV2(
            schemaVersion = 99,
            exportedAtEpochMs = -500L,
            themeModeKey = "unknown_theme",
            calibratedLowMidi = 90,
            calibratedHighMidi = 40, // inverted
            currentLevel = 99,
            pitchToleranceCents = Double.NaN,
            dailySessions = listOf(
                DailySessionRecord(
                    id = "   ",
                    timestampEpochMs = -500L,
                    level = -3,
                    effectiveLowMidi = 999,
                    effectiveHighMidi = -5,
                    completed = true,
                    voiceFeel = VoiceFeel.FELT_FREE,
                    wasSovtRecovery = false,
                ),
            ),
            benchmarks = listOf(
                BenchmarkHistoryRecord(
                    id = "",
                    timestampEpochMs = -10L,
                    avgPitchErrorCents = Double.NaN,
                    holdStabilityPercent = 250.0,
                    onsetScoopCents = Double.POSITIVE_INFINITY,
                    hasOnsetScoop = false,
                    flatDriftCents = Double.NEGATIVE_INFINITY,
                    hasFlatDrift = false,
                    cleanLowMidi = -5,
                    cleanTopMidi = 200,
                    strainedAtMidi = 300,
                    clipRelativePath = "/etc/passwd",
                ),
            ),
        )

        val encoded = VoiceCoachBackupCodec.encode(dirtyBackup)
        val result = VoiceCoachBackupCodec.decode(encoded)
        assertTrue("decode(encode(dirtyBackup)) must succeed cleanly", result is BackupDecodeResult.Success)
        val sanitized = (result as BackupDecodeResult.Success).backup
        assertEquals(2, sanitized.schemaVersion)
        assertEquals(0L, sanitized.exportedAtEpochMs)
        assertEquals("dark", sanitized.themeModeKey)
        assertNull(sanitized.calibratedLowMidi)
        assertNull(sanitized.calibratedHighMidi)
        assertEquals(5, sanitized.currentLevel)
        assertEquals(35.0, sanitized.pitchToleranceCents, 1e-6)

        val session = sanitized.dailySessions.single()
        assertTrue(session.id.isNotBlank())
        assertEquals(0L, session.timestampEpochMs)
        assertEquals(1, session.level)
        assertEquals(45, session.effectiveLowMidi)
        assertEquals(64, session.effectiveHighMidi)

        val bench = sanitized.benchmarks.single()
        assertTrue(bench.id.isNotBlank())
        assertEquals(0L, bench.timestampEpochMs)
        assertEquals(0.0, bench.avgPitchErrorCents, 1e-6)
        assertEquals(100.0, bench.holdStabilityPercent, 1e-6)
        assertNull(bench.cleanLowMidi)
        assertNull(bench.cleanTopMidi)
        assertNull(bench.strainedAtMidi)
        assertNull(bench.clipRelativePath)
    }
}
