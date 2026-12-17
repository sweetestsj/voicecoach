package com.voicecoach.core.progress

import com.voicecoach.core.music.DailyRoutineSequencer
import com.voicecoach.core.music.NoteMath
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.music.VoiceFeel
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.state.ThemeMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Canonical V2 JSON backup snapshot for VoiceCoach user preferences, sessions, and benchmarks.
 */
@Serializable
data class VoiceCoachBackupV2(
    val schemaVersion: Int = VoiceCoachBackupCodec.CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val themeModeKey: String = ThemeMode.DARK.storageKey,
    val keepScreenOn: Boolean = false,
    val calibratedLowMidi: Int? = null,
    val calibratedHighMidi: Int? = null,
    val currentLevel: Int = DailyRoutineSequencer.MIN_LEVEL,
    val pitchToleranceCents: Double = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
    val dailySessions: List<DailySessionRecord> = emptyList(),
    val benchmarks: List<BenchmarkHistoryRecord> = emptyList(),
)

sealed interface BackupDecodeResult {
    data class Success(
        val backup: VoiceCoachBackupV2,
        val migratedFromVersion: Int? = null,
    ) : BackupDecodeResult

    data class Failure(
        val reason: String,
    ) : BackupDecodeResult
}

/**
 * Versioned JSON backup serializer/deserializer with V1 legacy schema migration and strictly
 * fail-closed validation. Never throws on empty, malformed, oversized, non-finite (`NaN`/`Inf`),
 * wrong-type, or future-version payloads.
 */
object VoiceCoachBackupCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 2
    const val MIN_SUPPORTED_SCHEMA_VERSION: Int = 1
    const val MAX_BACKUP_CHARS: Int = 2 * 1024 * 1024
    const val MAX_DAILY_SESSIONS: Int = 10_000
    const val MAX_BENCHMARKS: Int = 5_000
    private const val MAX_CLIP_TRACE_FRAMES: Int = 600
    private const val MAX_CLIP_PATH_CHARS: Int = 256

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = false
    }

    fun encode(backup: VoiceCoachBackupV2): String {
        val safeRange = sanitizeNullableRange(backup.calibratedLowMidi, backup.calibratedHighMidi)
        val normalized = VoiceCoachBackupV2(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = backup.exportedAtEpochMs.coerceAtLeast(0L),
            themeModeKey = ThemeMode.fromStorageKey(backup.themeModeKey).storageKey,
            keepScreenOn = backup.keepScreenOn,
            calibratedLowMidi = safeRange?.lowMidi,
            calibratedHighMidi = safeRange?.highMidi,
            currentLevel = backup.currentLevel.coerceIn(
                DailyRoutineSequencer.MIN_LEVEL,
                DailyRoutineSequencer.MAX_LEVEL,
            ),
            pitchToleranceCents = backup.pitchToleranceCents
                .takeIf { it.isFinite() }
                ?.coerceIn(10.0, 50.0)
                ?: ProgressionEngine.TOLERANCE_TIER_1_CENTS,
            dailySessions = backup.dailySessions
                .take(MAX_DAILY_SESSIONS)
                .mapIndexed { idx, session ->
                    val safeSessionRange = VocalRange.sanitized(
                        lowMidi = session.effectiveLowMidi,
                        highMidi = session.effectiveHighMidi,
                    )
                    session.copy(
                        id = session.id.trim().ifEmpty { "session_${idx + 1}" },
                        timestampEpochMs = session.timestampEpochMs.coerceAtLeast(0L),
                        level = session.level.coerceIn(
                            DailyRoutineSequencer.MIN_LEVEL,
                            DailyRoutineSequencer.MAX_LEVEL,
                        ),
                        effectiveLowMidi = safeSessionRange.lowMidi,
                        effectiveHighMidi = safeSessionRange.highMidi,
                    )
                },
            benchmarks = backup.benchmarks
                .take(MAX_BENCHMARKS)
                .mapIndexed { idx, record ->
                    record.copy(
                        id = record.id.trim().ifEmpty { "benchmark_${idx + 1}" },
                        timestampEpochMs = record.timestampEpochMs.coerceAtLeast(0L),
                        avgPitchErrorCents = record.avgPitchErrorCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                        holdStabilityPercent = record.holdStabilityPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0,
                        onsetScoopCents = record.onsetScoopCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                        flatDriftCents = record.flatDriftCents.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
                        cleanLowMidi = record.cleanLowMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI },
                        cleanTopMidi = record.cleanTopMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI },
                        strainedAtMidi = record.strainedAtMidi?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI },
                        clipRelativePath = sanitizeClipRelativePath(record.clipRelativePath),
                        clipPitchTrace = record.clipPitchTrace.take(MAX_CLIP_TRACE_FRAMES).filter {
                            it.frequencyHz.isFinite() &&
                                it.centsError.isFinite() &&
                                it.confidence.isFinite() &&
                                it.rmsDb.isFinite()
                        },
                    )
                },
        )
        return json.encodeToString(normalized)
    }

    fun decode(rawJson: String?): BackupDecodeResult {
        if (rawJson.isNullOrBlank()) {
            return BackupDecodeResult.Failure("Backup payload is empty")
        }
        if (rawJson.length > MAX_BACKUP_CHARS) {
            return BackupDecodeResult.Failure("Backup payload exceeds maximum allowed size")
        }

        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject
            ?: return BackupDecodeResult.Failure("Malformed JSON object")

        val schemaVersion = root.readStrictInt("schemaVersion")
            ?: return BackupDecodeResult.Failure("Missing or invalid schemaVersion")

        if (schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION || schemaVersion > CURRENT_SCHEMA_VERSION) {
            return BackupDecodeResult.Failure("Unsupported backup schemaVersion: $schemaVersion")
        }

        return when (schemaVersion) {
            1 -> decodeV1(root)
            CURRENT_SCHEMA_VERSION -> decodeV2(root)
            else -> BackupDecodeResult.Failure("Unsupported backup schemaVersion: $schemaVersion")
        }
    }

    private fun decodeV2(root: JsonObject): BackupDecodeResult {
        val exportedAt = root.readStrictNonNegLong("exportedAtEpochMs")
            ?: return BackupDecodeResult.Failure("Invalid exportedAtEpochMs")

        val rawTheme = root.readOptionalNullableString("themeModeKey")
        if (rawTheme.invalidType) {
            return BackupDecodeResult.Failure("Invalid themeModeKey")
        }
        val themeKey = ThemeMode.fromStorageKey(rawTheme.value).storageKey

        val keepScreenOn = root.readOptionalBoolean("keepScreenOn", default = false)
            ?: return BackupDecodeResult.Failure("Invalid keepScreenOn")

        val rawLow = root.readNullableInt("calibratedLowMidi")
        val rawHigh = root.readNullableInt("calibratedHighMidi")
        if (rawLow.invalidType || rawHigh.invalidType) {
            return BackupDecodeResult.Failure("Invalid calibrated range MIDI type")
        }
        val safeRange = sanitizeNullableRange(rawLow.value, rawHigh.value)

        val level = root.readOptionalInt("currentLevel", DailyRoutineSequencer.MIN_LEVEL)
            ?.coerceIn(DailyRoutineSequencer.MIN_LEVEL, DailyRoutineSequencer.MAX_LEVEL)
            ?: return BackupDecodeResult.Failure("Invalid currentLevel")

        val tolerance = root.readOptionalFiniteDouble(
            key = "pitchToleranceCents",
            default = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
        )?.coerceIn(10.0, 50.0)
            ?: return BackupDecodeResult.Failure("Invalid pitchToleranceCents")

        val sessions = parseDailySessions(root["dailySessions"], isLegacyV1 = false)
            ?: return BackupDecodeResult.Failure("Invalid dailySessions")
        val benchmarks = parseBenchmarks(root["benchmarks"], isLegacyV1 = false)
            ?: return BackupDecodeResult.Failure("Invalid benchmarks")

        return BackupDecodeResult.Success(
            backup = VoiceCoachBackupV2(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = exportedAt,
                themeModeKey = themeKey,
                keepScreenOn = keepScreenOn,
                calibratedLowMidi = safeRange?.lowMidi,
                calibratedHighMidi = safeRange?.highMidi,
                currentLevel = level,
                pitchToleranceCents = tolerance,
                dailySessions = sessions,
                benchmarks = benchmarks,
            ),
            migratedFromVersion = null,
        )
    }

    private fun decodeV1(root: JsonObject): BackupDecodeResult {
        val exportedAt = root.readOptionalNonNegLong("exportedAtEpochMs", default = 0L)
            ?: return BackupDecodeResult.Failure("Invalid exportedAtEpochMs in v1 backup")

        val primaryTheme = root.readOptionalNullableString("themeModeKey")
        val rawTheme = if (primaryTheme.invalidType) {
            primaryTheme
        } else if (primaryTheme.value != null) {
            primaryTheme
        } else {
            root.readOptionalNullableString("theme")
        }
        if (rawTheme.invalidType) {
            return BackupDecodeResult.Failure("Invalid theme in v1 backup")
        }
        val themeKey = ThemeMode.fromStorageKey(rawTheme.value).storageKey

        val keepScreenOn = root.readOptionalBoolean("keepScreenOn", default = false)
            ?: return BackupDecodeResult.Failure("Invalid keepScreenOn in v1 backup")

        val rawLow = root.readNullableInt("calibratedLowMidi")
            .takeIfPresentOrFallback { root.readNullableInt("rangeLow") }
        val rawHigh = root.readNullableInt("calibratedHighMidi")
            .takeIfPresentOrFallback { root.readNullableInt("rangeHigh") }
        if (rawLow.invalidType || rawHigh.invalidType) {
            return BackupDecodeResult.Failure("Invalid calibrated range in v1 backup")
        }
        val safeRange = sanitizeNullableRange(rawLow.value, rawHigh.value)

        val level = root.readOptionalInt("currentLevel", DailyRoutineSequencer.MIN_LEVEL)
            ?.coerceIn(DailyRoutineSequencer.MIN_LEVEL, DailyRoutineSequencer.MAX_LEVEL)
            ?: return BackupDecodeResult.Failure("Invalid currentLevel in v1 backup")

        val tolerance = root.readOptionalFiniteDouble(
            key = "pitchToleranceCents",
            default = ProgressionEngine.TOLERANCE_TIER_1_CENTS,
        )?.coerceIn(10.0, 50.0)
            ?: return BackupDecodeResult.Failure("Invalid pitchToleranceCents in v1 backup")

        val sessions = parseDailySessions(root["dailySessions"], isLegacyV1 = true)
            ?: return BackupDecodeResult.Failure("Invalid dailySessions in v1 backup")
        val benchmarks = parseBenchmarks(root["benchmarks"], isLegacyV1 = true)
            ?: return BackupDecodeResult.Failure("Invalid benchmarks in v1 backup")

        return BackupDecodeResult.Success(
            backup = VoiceCoachBackupV2(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = exportedAt,
                themeModeKey = themeKey,
                keepScreenOn = keepScreenOn,
                calibratedLowMidi = safeRange?.lowMidi,
                calibratedHighMidi = safeRange?.highMidi,
                currentLevel = level,
                pitchToleranceCents = tolerance,
                dailySessions = sessions,
                benchmarks = benchmarks,
            ),
            migratedFromVersion = 1,
        )
    }

    private fun parseDailySessions(
        element: JsonElement?,
        isLegacyV1: Boolean,
    ): List<DailySessionRecord>? {
        if (element == null || element is JsonNull) {
            return emptyList()
        }
        val array = element as? JsonArray ?: return null
        if (array.size > MAX_DAILY_SESSIONS) return null

        val result = ArrayList<DailySessionRecord>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: return null
            val id = obj.readRequiredNonBlankString("id") ?: return null
            val ts = obj.readStrictNonNegLong("timestampEpochMs") ?: return null
            val level = obj.readOptionalInt("level", DailyRoutineSequencer.MIN_LEVEL)
                ?.coerceIn(DailyRoutineSequencer.MIN_LEVEL, DailyRoutineSequencer.MAX_LEVEL)
                ?: return null
            val rawEffLow = obj.readNullableInt("effectiveLowMidi")
                .takeIfPresentOrFallback { if (isLegacyV1) obj.readNullableInt("lowMidi") else NullableIntResult(null, false) }
            val rawEffHigh = obj.readNullableInt("effectiveHighMidi")
                .takeIfPresentOrFallback { if (isLegacyV1) obj.readNullableInt("highMidi") else NullableIntResult(null, false) }
            if (rawEffLow.invalidType || rawEffHigh.invalidType) return null
            val lowMidi = rawEffLow.value ?: VocalRange.DEFAULT_LOW_MIDI
            val highMidi = rawEffHigh.value ?: VocalRange.DEFAULT_HIGH_MIDI
            val safeRange = VocalRange.sanitized(lowMidi, highMidi)
            val completed = obj.readOptionalBoolean("completed", default = true) ?: return null

            val feelElement = obj["voiceFeel"] ?: if (isLegacyV1) obj["feel"] else null
            val feel = when (feelElement) {
                null, is JsonNull -> null
                is JsonPrimitive -> {
                    if (!feelElement.isString) return null
                    VoiceFeel.fromStorageKey(feelElement.content)
                }

                else -> return null
            }
            val wasSovt = obj.readOptionalBoolean("wasSovtRecovery", default = false) ?: return null

            result += DailySessionRecord(
                id = id,
                timestampEpochMs = ts,
                level = level,
                effectiveLowMidi = safeRange.lowMidi,
                effectiveHighMidi = safeRange.highMidi,
                completed = completed,
                voiceFeel = feel,
                wasSovtRecovery = wasSovt,
            )
        }
        return result
    }

    private fun parseBenchmarks(
        element: JsonElement?,
        isLegacyV1: Boolean,
    ): List<BenchmarkHistoryRecord>? {
        if (element == null || element is JsonNull) {
            return emptyList()
        }
        val array = element as? JsonArray ?: return null
        if (array.size > MAX_BENCHMARKS) return null

        val result = ArrayList<BenchmarkHistoryRecord>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: return null
            val id = obj.readRequiredNonBlankString("id") ?: return null
            val ts = obj.readStrictNonNegLong("timestampEpochMs") ?: return null

            val avgError = obj.readRequiredFiniteDouble("avgPitchErrorCents")?.coerceAtLeast(0.0)
                ?: return null
            val stability = obj.readRequiredFiniteDouble("holdStabilityPercent")?.coerceIn(0.0, 100.0)
                ?: return null

            val onsetScoop = if (isLegacyV1) {
                obj.readOptionalFiniteDouble("onsetScoopCents", 0.0)?.coerceAtLeast(0.0)
                    ?: return null
            } else {
                obj.readRequiredFiniteDouble("onsetScoopCents")?.coerceAtLeast(0.0) ?: return null
            }
            val hasScoop = obj.readOptionalBoolean("hasOnsetScoop", default = false) ?: return null

            val flatDrift = if (isLegacyV1) {
                obj.readOptionalFiniteDouble("flatDriftCents", 0.0)?.coerceAtLeast(0.0)
                    ?: return null
            } else {
                obj.readRequiredFiniteDouble("flatDriftCents")?.coerceAtLeast(0.0) ?: return null
            }
            val hasDrift = obj.readOptionalBoolean("hasFlatDrift", default = false) ?: return null

            val rawLow = obj.readNullableInt("cleanLowMidi")
            val rawTop = obj.readNullableInt("cleanTopMidi")
                .takeIfPresentOrFallback { if (isLegacyV1) obj.readNullableInt("topMidi") else NullableIntResult(null, false) }
            val rawStrain = obj.readNullableInt("strainedAtMidi")
            if (rawLow.invalidType || rawTop.invalidType || rawStrain.invalidType) {
                return null
            }
            val cleanLow = rawLow.value?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
            val cleanTop = rawTop.value?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }
            val strainedAt = rawStrain.value?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI }

            val clipPath = obj.readOptionalNullableString("clipRelativePath")
            if (clipPath.invalidType) return null

            val trace = parsePitchTrace(obj["clipPitchTrace"]) ?: return null

            result += BenchmarkHistoryRecord(
                id = id,
                timestampEpochMs = ts,
                avgPitchErrorCents = avgError,
                holdStabilityPercent = stability,
                onsetScoopCents = onsetScoop,
                hasOnsetScoop = hasScoop,
                flatDriftCents = flatDrift,
                hasFlatDrift = hasDrift,
                cleanLowMidi = cleanLow,
                cleanTopMidi = cleanTop,
                strainedAtMidi = strainedAt,
                clipRelativePath = sanitizeClipRelativePath(clipPath.value),
                clipPitchTrace = trace,
            )
        }
        return result
    }

    internal fun sanitizeClipRelativePath(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_CLIP_PATH_CHARS) return null
        if (trimmed.startsWith('/') || trimmed.startsWith('\\')) return null
        for (ch in trimmed) {
            val code = ch.code
            if (code <= 0x1F || code == 0x7F || ch == '\\' || ch == ':') {
                return null
            }
        }
        val segments = trimmed.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                return null
            }
        }
        return trimmed
    }

    private fun parsePitchTrace(element: JsonElement?): List<PitchFrameResult>? {
        if (element == null || element is JsonNull) return emptyList()
        val array = element as? JsonArray ?: return null
        if (array.size > MAX_CLIP_TRACE_FRAMES) return null

        val trace = ArrayList<PitchFrameResult>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: return null
            val isVoiced = obj.readOptionalBoolean("isVoiced", default = false) ?: return null
            val freq = obj.readRequiredFiniteDouble("frequencyHz") ?: return null
            val midiRes = obj.readNullableInt("nearestMidi")
            if (midiRes.invalidType) return null
            val noteName = obj.readOptionalString("noteName") ?: return null
            val centsError = obj.readRequiredFiniteDouble("centsError") ?: return null
            val confidence = obj.readRequiredFiniteDouble("confidence")?.coerceIn(0.0, 1.0)
                ?: return null
            val rmsDb = obj.readRequiredFiniteDouble("rmsDb")
                ?.coerceIn(PitchFrameResult.MIN_RMS_DB, PitchFrameResult.MAX_RMS_DB)
                ?: return null

            trace += PitchFrameResult(
                isVoiced = isVoiced,
                frequencyHz = freq.coerceAtLeast(0.0),
                nearestMidi = midiRes.value?.takeIf { it in NoteMath.MIN_MIDI..NoteMath.MAX_MIDI },
                noteName = noteName,
                centsError = centsError,
                confidence = confidence,
                rmsDb = rmsDb,
            )
        }
        return trace
    }

    private fun sanitizeNullableRange(lowMidi: Int?, highMidi: Int?): VocalRange? {
        if (lowMidi == null || highMidi == null) return null
        if (lowMidi !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI ||
            highMidi !in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI ||
            highMidi - lowMidi < VocalRange.MIN_SPAN_SEMITONES
        ) {
            return null
        }
        return VocalRange.sanitized(lowMidi, highMidi)
    }

    private data class NullableIntResult(val value: Int?, val invalidType: Boolean) {
        inline fun takeIfPresentOrFallback(fallback: () -> NullableIntResult): NullableIntResult =
            if (value != null || invalidType) this else fallback()
    }

    private data class NullableStringResult(val value: String?, val invalidType: Boolean)

    private fun JsonObject.readStrictInt(key: String): Int? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.intOrNull
    }

    private fun JsonObject.readOptionalInt(key: String, default: Int): Int? {
        val el = this[key]
        if (el == null || el is JsonNull) return default
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.intOrNull
    }

    private fun JsonObject.readNullableInt(key: String): NullableIntResult {
        val el = this[key]
        if (el == null || el is JsonNull) return NullableIntResult(null, invalidType = false)
        val prim = el as? JsonPrimitive ?: return NullableIntResult(null, invalidType = true)
        if (prim.isString) return NullableIntResult(null, invalidType = true)
        val v = prim.intOrNull ?: return NullableIntResult(null, invalidType = true)
        return NullableIntResult(v, invalidType = false)
    }

    private fun JsonObject.readStrictNonNegLong(key: String): Long? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.longOrNull?.takeIf { it >= 0L }
    }

    private fun JsonObject.readOptionalNonNegLong(key: String, default: Long): Long? {
        val el = this[key]
        if (el == null || el is JsonNull) return default
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.longOrNull?.takeIf { it >= 0L }
    }

    private fun JsonObject.readOptionalBoolean(key: String, default: Boolean): Boolean? {
        val el = this[key]
        if (el == null || el is JsonNull) return default
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.booleanOrNull
    }

    private fun JsonObject.readRequiredFiniteDouble(key: String): Double? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun JsonObject.readOptionalFiniteDouble(key: String, default: Double): Double? {
        val el = this[key]
        if (el == null || el is JsonNull) return default
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) return null
        return prim.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun JsonObject.readOptionalString(key: String): String? {
        val el = this[key]
        if (el == null || el is JsonNull) return ""
        val prim = el as? JsonPrimitive ?: return null
        return if (prim.isString) prim.content else null
    }

    private fun JsonObject.readRequiredNonBlankString(key: String): String? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (!prim.isString) return null
        return prim.content.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.readOptionalNullableString(key: String): NullableStringResult {
        val el = this[key]
        if (el == null || el is JsonNull) return NullableStringResult(null, invalidType = false)
        val prim = el as? JsonPrimitive ?: return NullableStringResult(null, invalidType = true)
        return if (prim.isString) {
            NullableStringResult(prim.content, invalidType = false)
        } else {
            NullableStringResult(null, invalidType = true)
        }
    }
}
