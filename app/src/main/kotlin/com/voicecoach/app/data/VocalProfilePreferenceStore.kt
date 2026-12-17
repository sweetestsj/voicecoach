package com.voicecoach.app.data

import android.content.Context
import android.content.SharedPreferences
import com.voicecoach.core.music.VocalRange
import com.voicecoach.core.state.BenchmarkSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Snapshot of calibrated vocal profile & latest Weekly Benchmark result persisted locally
 * prior to Room database migration in Phase 3b.
 */
data class VocalProfileSnapshot(
    val calibratedRange: VocalRange? = null,
    val latestBenchmarkSummary: BenchmarkSummary? = null,
    val latestClipPath: String? = null,
)

/**
 * Persistence contract for calibrated [VocalRange] and latest [BenchmarkSummary] / `.m4a` clip path.
 */
interface VocalProfilePreferenceStore {
    val changeCounter: StateFlow<Long>
    fun readSnapshot(): VocalProfileSnapshot
    fun writeCalibratedRange(range: VocalRange)
    fun writeLatestBenchmark(summary: BenchmarkSummary, clipPath: String?)
    fun clear() = Unit
}

/**
 * [SharedPreferences]-backed store for calibrated [VocalRange] & latest [BenchmarkSummary].
 * Lazy prefs access avoids main-thread disk I/O at construction time and fails closed on corruption.
 */
class SharedPreferencesVocalProfilePreferenceStore(
    private val appContext: Context,
    private val prefsName: String = PREFS_NAME,
) : VocalProfilePreferenceStore {
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _changeCounter = MutableStateFlow(0L)
    override val changeCounter: StateFlow<Long> = _changeCounter.asStateFlow()

    override fun readSnapshot(): VocalProfileSnapshot {
        return runCatching {
            val low = prefs.getInt(KEY_LOW_MIDI, Int.MIN_VALUE)
            val high = prefs.getInt(KEY_HIGH_MIDI, Int.MIN_VALUE)
            val pass = prefs.getInt(KEY_PASSAGGIO_MIDI, Int.MIN_VALUE)
            val range = if (low in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI &&
                high in VocalRange.MIN_SUPPORTED_MIDI..VocalRange.MAX_SUPPORTED_MIDI &&
                high - low >= VocalRange.MIN_SPAN_SEMITONES
            ) {
                VocalRange.sanitized(
                    lowMidi = low,
                    highMidi = high,
                    passaggioMidi = pass.takeIf { it in low..high },
                )
            } else {
                null
            }

            val rawSummary = prefs.getString(KEY_LATEST_SUMMARY_JSON, null)
            val summary = if (!rawSummary.isNullOrBlank()) {
                runCatching { json.decodeFromString<BenchmarkSummary>(rawSummary) }.getOrNull()
            } else {
                null
            }
            val clipPath = prefs.getString(KEY_LATEST_CLIP_PATH, null)?.takeIf { it.isNotBlank() }

            VocalProfileSnapshot(
                calibratedRange = range,
                latestBenchmarkSummary = summary,
                latestClipPath = clipPath,
            )
        }.getOrDefault(VocalProfileSnapshot())
    }

    override fun writeCalibratedRange(range: VocalRange) {
        val safe = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        runCatching {
            prefs.edit()
                .putInt(KEY_LOW_MIDI, safe.lowMidi)
                .putInt(KEY_HIGH_MIDI, safe.highMidi)
                .putInt(KEY_PASSAGGIO_MIDI, safe.passaggioMidi)
                .apply()
        }
        _changeCounter.update { it + 1L }
    }

    override fun writeLatestBenchmark(summary: BenchmarkSummary, clipPath: String?) {
        runCatching {
            val encoded = json.encodeToString(summary)
            val editor = prefs.edit().putString(KEY_LATEST_SUMMARY_JSON, encoded)
            if (clipPath.isNullOrBlank()) {
                editor.remove(KEY_LATEST_CLIP_PATH)
            } else {
                editor.putString(KEY_LATEST_CLIP_PATH, clipPath)
            }
            editor.apply()
        }
        _changeCounter.update { it + 1L }
    }

    override fun clear() {
        runCatching {
            prefs.edit()
                .remove(KEY_LOW_MIDI)
                .remove(KEY_HIGH_MIDI)
                .remove(KEY_PASSAGGIO_MIDI)
                .remove(KEY_LATEST_SUMMARY_JSON)
                .remove(KEY_LATEST_CLIP_PATH)
                .apply()
        }
        _changeCounter.update { it + 1L }
    }

    companion object {
        const val PREFS_NAME: String = "voicecoach_vocal_profile_prefs"
        const val KEY_LOW_MIDI: String = "calibrated_low_midi"
        const val KEY_HIGH_MIDI: String = "calibrated_high_midi"
        const val KEY_PASSAGGIO_MIDI: String = "calibrated_passaggio_midi"
        const val KEY_LATEST_SUMMARY_JSON: String = "latest_benchmark_summary_json"
        const val KEY_LATEST_CLIP_PATH: String = "latest_benchmark_clip_path"
    }
}

class InMemoryVocalProfilePreferenceStore(
    initialRange: VocalRange? = null,
    initialSummary: BenchmarkSummary? = null,
    initialClipPath: String? = null,
) : VocalProfilePreferenceStore {
    private val lock = Any()
    private var snapshot = VocalProfileSnapshot(
        calibratedRange = initialRange?.let { VocalRange.sanitized(it.lowMidi, it.highMidi, it.passaggioMidi) },
        latestBenchmarkSummary = initialSummary,
        latestClipPath = initialClipPath,
    )

    private val _changeCounter = MutableStateFlow(0L)
    override val changeCounter: StateFlow<Long> = _changeCounter.asStateFlow()

    override fun readSnapshot(): VocalProfileSnapshot = synchronized(lock) { snapshot }

    override fun writeCalibratedRange(range: VocalRange) {
        val safe = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        synchronized(lock) {
            snapshot = snapshot.copy(calibratedRange = safe)
        }
        _changeCounter.update { it + 1L }
    }

    override fun writeLatestBenchmark(summary: BenchmarkSummary, clipPath: String?) {
        synchronized(lock) {
            snapshot = snapshot.copy(
                latestBenchmarkSummary = summary,
                latestClipPath = clipPath?.takeIf { it.isNotBlank() },
            )
        }
        _changeCounter.update { it + 1L }
    }

    override fun clear() {
        synchronized(lock) {
            snapshot = VocalProfileSnapshot()
        }
        _changeCounter.update { it + 1L }
    }
}
