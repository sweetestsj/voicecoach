package com.voicecoach.core.music

import kotlin.math.roundToInt

/**
 * Structured rounds of the daily eyes-free Drive Mode vocal routine.
 */
enum class RoundType(val displayName: String) {
    INTRO("Coach Intro"),
    ROUND_1_SOVT("Round 1 · SOVT & Airflow Warmup"),
    ROUND_2_RESONANCE("Round 2 · Resonance & Pure Vowels"),
    ROUND_3_BRIDGE("Round 3 · Bridge, Mix & Agility"),
    ROUND_4_COOLDOWN("Round 4 · Cool-Down"),
}

/**
 * Execution kind for each step inside a [RoutinePlan].
 */
enum class StepKind {
    SPOKEN_CUE,
    PATTERN,
    EAR_CHECK,
}

/**
 * Single timed synthesis or silence event inside a [DrillStep].
 *
 * @property midiNote MIDI note (`0..127`), or `null` for silence/a cappella rest.
 * @property durationMs Event duration in milliseconds derived from step BPM.
 * @property velocity Normalized dynamics (`0.0..1.0`).
 * @property isChime True for Eyes-Free Ear Check target landing chimes.
 */
data class NoteEvent(
    val midiNote: Int?,
    val durationMs: Int,
    val velocity: Double = 0.8,
    val isChime: Boolean = false,
)

/**
 * Single coach cue, drill pattern, or Eyes-Free Ear Check step.
 */
data class DrillStep(
    val id: String,
    val round: RoundType,
    val kind: StepKind,
    val title: String,
    val spokenCue: String?,
    val vowelOrSyllable: String,
    val targetMidi: Int,
    val targetNoteName: String,
    val bpm: Int,
    val notes: List<NoteEvent>,
    val durationMs: Int,
)

/**
 * Complete deterministic 4-round daily vocal gym plan (~12–15 minutes total).
 */
data class RoutinePlan(
    val baseRange: VocalRange,
    val effectiveRange: VocalRange,
    val level: Int,
    val priorVoiceFeel: VoiceFeel?,
    val isSovtRecoveryMode: Boolean,
    val steps: List<DrillStep>,
) {
    val totalDurationMs: Long = steps.sumOf { it.durationMs.toLong() }

    fun durationMsFor(round: RoundType): Long =
        steps.asSequence().filter { it.round == round }.sumOf { it.durationMs.toLong() }

    fun hasEarChecks(): Boolean = steps.any { it.kind == StepKind.EAR_CHECK }
}

/**
 * Deterministic generator for the 12–15 minute 4-round daily vocal routine.
 *
 * Pure Kotlin/JVM with zero platform dependencies. Invalid ranges fail closed to [VocalRange.DEFAULT],
 * and [level] clamps safely into `1..5`.
 */
object DailyRoutineSequencer {
    const val MIN_LEVEL: Int = 1
    const val MAX_LEVEL: Int = 5
    const val INTRO_DURATION_MS: Int = 10_000
    const val DEFAULT_SPOKEN_INTRO: String =
        "Welcome back to VoiceCoach. Keep your eyes on the road, breathe low and easy, and stay free of tension."

    private const val CUE_DURATION_MS: Int = 5_000
    private const val COOLDOWN_CUE_DURATION_MS: Int = 4_000

    private val FIVE_TONE_INTERVALS = intArrayOf(0, 2, 4, 5, 7, 5, 4, 2, 0)
    private val OCTAVE_SIREN_INTERVALS = intArrayOf(0, 4, 7, 12, 7, 4, 0)
    private val ARPEGGIO_INTERVALS = intArrayOf(0, 4, 7, 12, 7, 4, 0)
    private val NINE_TONE_INTERVALS = intArrayOf(0, 2, 4, 5, 7, 9, 11, 12, 14, 12, 11, 9, 7, 5, 4, 2, 0)
    private val DESCENDING_HUM_INTERVALS = intArrayOf(7, 5, 4, 2, 0)
    private val VOWEL_CYCLE = listOf(
        "mah-meh-mee-moh-moo",
        "nay-nay-nay",
        "mah-meh-mee-moh-moo",
        "nay-nay-nay",
    )
    private val SUSTAIN_VOWELS = listOf("mah", "meh", "mee", "moh", "moo")

    fun buildRoutine(
        range: VocalRange = VocalRange.DEFAULT,
        level: Int = MIN_LEVEL,
        priorVoiceFeel: VoiceFeel? = null,
        spokenIntroText: String = DEFAULT_SPOKEN_INTRO,
    ): RoutinePlan {
        val safeBaseRange = VocalRange.sanitized(range.lowMidi, range.highMidi, range.passaggioMidi)
        val safeLevel = level.coerceIn(MIN_LEVEL, MAX_LEVEL)
        val isRecovery = priorVoiceFeel?.requiresSafetyTrim == true
        val effectiveRange = safeBaseRange.adaptedFor(priorVoiceFeel)
        val safeIntro = spokenIntroText.trim().ifEmpty { DEFAULT_SPOKEN_INTRO }

        val steps = mutableListOf<DrillStep>()

        // 10-Second Spoken Coach Intro
        steps += DrillStep(
            id = "intro_0",
            round = RoundType.INTRO,
            kind = StepKind.SPOKEN_CUE,
            title = "10-Second Coach Intro",
            spokenCue = safeIntro,
            vowelOrSyllable = "listen",
            targetMidi = effectiveRange.highMidi,
            targetNoteName = NoteMath.formatMidiNote(effectiveRange.highMidi),
            bpm = 60,
            notes = emptyList(),
            durationMs = INTRO_DURATION_MS,
        )

        // Round 1 — SOVT & Airflow Warmup (~3 min normal, ~3.6 min recovery)
        buildRound1Sovt(steps, effectiveRange, isRecovery)

        // Round 2 — Resonance, Clean Onset & Pure Vowels (~3.5 min)
        buildRound2Resonance(steps, effectiveRange)

        // Round 3 — Bridge, Mix & Agility (~4 min normal, ~3.4 min recovery; Lv 3–5 adds Ear Check)
        buildRound3Bridge(steps, effectiveRange, safeLevel, isRecovery)

        // Round 4 — Cool-Down (~1.5 min)
        buildRound4Cooldown(steps, effectiveRange)

        return RoutinePlan(
            baseRange = safeBaseRange,
            effectiveRange = effectiveRange,
            level = safeLevel,
            priorVoiceFeel = priorVoiceFeel,
            isSovtRecoveryMode = isRecovery,
            steps = steps,
        )
    }

    private fun buildRound1Sovt(
        out: MutableList<DrillStep>,
        range: VocalRange,
        isRecovery: Boolean,
    ) {
        val cueText = if (isRecovery) {
            "Round 1: Extended SOVT recovery warmup. Easy lip trills and hums with steady airflow and zero throat squeeze."
        } else {
            "Round 1: SOVT and airflow warmup. Gentle lip trills and hums with steady airflow and zero throat squeeze."
        }
        out += DrillStep(
            id = "r1_cue",
            round = RoundType.ROUND_1_SOVT,
            kind = StepKind.SPOKEN_CUE,
            title = "SOVT & Airflow Warmup",
            spokenCue = cueText,
            vowelOrSyllable = "lip trill / hum",
            targetMidi = range.lowMidi,
            targetNoteName = NoteMath.formatMidiNote(range.lowMidi),
            bpm = 96,
            notes = emptyList(),
            durationMs = CUE_DURATION_MS,
        )

        val exerciseBudgetMs = if (isRecovery) 215_000 else 185_000
        val fiveToneAnchors = oscillateAnchors(
            startMidi = range.lowMidi,
            endMidi = (range.highMidi - 7).coerceAtLeast(range.lowMidi),
        )
        val sirenAnchors = oscillateAnchors(
            startMidi = range.lowMidi,
            endMidi = (range.highMidi - 12).coerceAtLeast(range.lowMidi),
        )

        var elapsedMs = 0
        var index = 0
        while (elapsedMs < exerciseBudgetMs) {
            val useSiren = index % 3 == 2
            val step = if (useSiren) {
                val anchor = sirenAnchors[index % sirenAnchors.size]
                val bpm = 92
                val notes = patternEvents(
                    anchorMidi = anchor,
                    intervals = OCTAVE_SIREN_INTERVALS,
                    minMidi = range.lowMidi,
                    maxMidi = range.highMidi,
                    beatDurationMs = beatMs(bpm),
                    beatsPerNote = 1.25,
                    breathBeats = 1.5,
                    velocity = 0.72,
                )
                createPatternStep(
                    id = "r1_s${index + 1}",
                    round = RoundType.ROUND_1_SOVT,
                    title = "Octave SOVT Siren",
                    vowelOrSyllable = if (index % 2 == 0) "lip trill" else "gentle hum",
                    bpm = bpm,
                    notes = notes,
                    fallbackMidi = anchor,
                )
            } else {
                val anchor = fiveToneAnchors[index % fiveToneAnchors.size]
                val bpm = 104
                val notes = patternEvents(
                    anchorMidi = anchor,
                    intervals = FIVE_TONE_INTERVALS,
                    minMidi = range.lowMidi,
                    maxMidi = range.highMidi,
                    beatDurationMs = beatMs(bpm),
                    beatsPerNote = 1.0,
                    breathBeats = 1.5,
                    velocity = 0.72,
                )
                createPatternStep(
                    id = "r1_s${index + 1}",
                    round = RoundType.ROUND_1_SOVT,
                    title = "5-Tone Lip Trill Glide",
                    vowelOrSyllable = if (index % 2 == 0) "lip trill" else "hum",
                    bpm = bpm,
                    notes = notes,
                    fallbackMidi = anchor,
                )
            }
            out += step
            elapsedMs += step.durationMs
            index += 1
        }
    }

    private fun buildRound2Resonance(
        out: MutableList<DrillStep>,
        range: VocalRange,
    ) {
        out += DrillStep(
            id = "r2_cue",
            round = RoundType.ROUND_2_RESONANCE,
            kind = StepKind.SPOKEN_CUE,
            title = "Resonance & Pure Vowels",
            spokenCue = "Round 2: Resonance, clean onset, and pure vowels. Relax your jaw and hit each note dead-center without scooping.",
            vowelOrSyllable = "mah-meh-mee-moh-moo",
            targetMidi = range.passaggioMidi,
            targetNoteName = NoteMath.formatMidiNote(range.passaggioMidi),
            bpm = 100,
            notes = emptyList(),
            durationMs = CUE_DURATION_MS,
        )

        val midLow = (range.lowMidi + 2).coerceAtMost(range.passaggioMidi)
        val midHigh = range.passaggioMidi.coerceIn(range.lowMidi, range.highMidi)
        val holdAnchors = oscillateAnchors(midLow, midHigh)
        val patternMaxAnchor = (midHigh - 4).coerceAtLeast(range.lowMidi)
        val patternAnchors = oscillateAnchors(range.lowMidi, patternMaxAnchor)

        val exerciseBudgetMs = 210_000
        var elapsedMs = 0
        var index = 0
        while (elapsedMs < exerciseBudgetMs) {
            val isHold = index % 3 == 0
            val step = if (isHold) {
                val anchor = holdAnchors[index % holdAnchors.size].coerceIn(range.lowMidi, range.highMidi)
                val bpm = 76
                val bMs = beatMs(bpm)
                val vowel = SUSTAIN_VOWELS[index % SUSTAIN_VOWELS.size]
                val notes = listOf(
                    NoteEvent(midiNote = anchor, durationMs = (bMs * 4.0).roundToInt(), velocity = 0.78),
                    NoteEvent(midiNote = null, durationMs = (bMs * 1.5).roundToInt(), velocity = 0.0),
                )
                createPatternStep(
                    id = "r2_s${index + 1}",
                    round = RoundType.ROUND_2_RESONANCE,
                    title = "Clean-Onset Sustained Hold",
                    vowelOrSyllable = vowel,
                    bpm = bpm,
                    notes = notes,
                    fallbackMidi = anchor,
                )
            } else {
                val anchor = patternAnchors[index % patternAnchors.size]
                val bpm = 100
                val syllable = VOWEL_CYCLE[index % VOWEL_CYCLE.size]
                val notes = patternEvents(
                    anchorMidi = anchor,
                    intervals = FIVE_TONE_INTERVALS,
                    minMidi = range.lowMidi,
                    maxMidi = midHigh,
                    beatDurationMs = beatMs(bpm),
                    beatsPerNote = 1.0,
                    breathBeats = 1.5,
                    velocity = 0.80,
                )
                createPatternStep(
                    id = "r2_s${index + 1}",
                    round = RoundType.ROUND_2_RESONANCE,
                    title = "5-Tone Pure Vowels",
                    vowelOrSyllable = syllable,
                    bpm = bpm,
                    notes = notes,
                    fallbackMidi = anchor,
                )
            }
            out += step
            elapsedMs += step.durationMs
            index += 1
        }
    }

    private fun buildRound3Bridge(
        out: MutableList<DrillStep>,
        range: VocalRange,
        level: Int,
        isRecovery: Boolean,
    ) {
        val roundCeiling = if (isRecovery && range.spanSemitones >= 10) {
            minOf(range.highMidi, range.passaggioMidi + 3).coerceAtLeast(range.lowMidi + VocalRange.MIN_SPAN_SEMITONES)
        } else {
            range.highMidi
        }
        val cueText = if (isRecovery) {
            "Round 3: Gentle bridge and mix. Stay light as pitch rises, narrow your vowel slightly, and respect today's recovery ceiling."
        } else {
            "Round 3: Bridge, mix, and agility. Stay light as pitch rises and narrow the vowel slightly through your passaggio."
        }
        out += DrillStep(
            id = "r3_cue",
            round = RoundType.ROUND_3_BRIDGE,
            kind = StepKind.SPOKEN_CUE,
            title = "Bridge, Mix & Agility",
            spokenCue = cueText,
            vowelOrSyllable = "narrow mix",
            targetMidi = roundCeiling,
            targetNoteName = NoteMath.formatMidiNote(roundCeiling),
            bpm = 108,
            notes = emptyList(),
            durationMs = CUE_DURATION_MS,
        )

        val bridgeBaseLow = (range.passaggioMidi - 9).coerceAtLeast(range.lowMidi)
        val arpMaxAnchor = (roundCeiling - 12).coerceAtLeast(range.lowMidi)
        val runMaxAnchor = (roundCeiling - 14).coerceAtLeast(range.lowMidi)
        val arpAnchors = oscillateAnchors(minOf(bridgeBaseLow, arpMaxAnchor), arpMaxAnchor)
        val runAnchors = oscillateAnchors(range.lowMidi, runMaxAnchor)
        val swellAnchors = oscillateAnchors(range.passaggioMidi - 2, roundCeiling)

        val exerciseBudgetMs = if (isRecovery) 205_000 else 240_000
        val enableEarChecks = level >= 3
        var elapsedMs = 0
        var index = 0
        var earCheckCount = 0

        while (elapsedMs < exerciseBudgetMs) {
            val shouldInsertEarCheck = enableEarChecks && (index % 6 == 4 || (earCheckCount == 0 && elapsedMs > exerciseBudgetMs / 2))
            val step = if (shouldInsertEarCheck) {
                val anchor = arpAnchors[earCheckCount % arpAnchors.size].coerceIn(range.lowMidi, roundCeiling)
                val targetInterval = if (earCheckCount % 2 == 0) 7 else 12
                val targetMidi = (anchor + targetInterval).coerceIn(range.lowMidi, roundCeiling)
                earCheckCount += 1
                createEarCheckStep(
                    id = "r3_ear_$earCheckCount",
                    rootMidi = anchor,
                    targetMidi = targetMidi,
                )
            } else {
                when (index % 3) {
                    0 -> {
                        val anchor = arpAnchors[index % arpAnchors.size]
                        val bpm = 108
                        val notes = patternEvents(
                            anchorMidi = anchor,
                            intervals = ARPEGGIO_INTERVALS,
                            minMidi = range.lowMidi,
                            maxMidi = roundCeiling,
                            beatDurationMs = beatMs(bpm),
                            beatsPerNote = 1.0,
                            breathBeats = 1.5,
                            velocity = if (isRecovery) 0.72 else 0.82,
                        )
                        createPatternStep(
                            id = "r3_s${index + 1}",
                            round = RoundType.ROUND_3_BRIDGE,
                            title = "1-3-5-8-5-3-1 Arpeggio",
                            vowelOrSyllable = "gug / mum",
                            bpm = bpm,
                            notes = notes,
                            fallbackMidi = anchor,
                        )
                    }

                    1 -> {
                        val anchor = runAnchors[index % runAnchors.size]
                        val bpm = if (level >= 3) 128 else 116
                        val notes = patternEvents(
                            anchorMidi = anchor,
                            intervals = NINE_TONE_INTERVALS,
                            minMidi = range.lowMidi,
                            maxMidi = roundCeiling,
                            beatDurationMs = beatMs(bpm),
                            beatsPerNote = 0.75,
                            breathBeats = 1.5,
                            velocity = if (isRecovery) 0.70 else 0.82,
                        )
                        createPatternStep(
                            id = "r3_s${index + 1}",
                            round = RoundType.ROUND_3_BRIDGE,
                            title = "9-Tone Bridge Agility Run",
                            vowelOrSyllable = "narrow oo-oh",
                            bpm = bpm,
                            notes = notes,
                            fallbackMidi = anchor,
                        )
                    }

                    else -> {
                        val anchor = swellAnchors[index % swellAnchors.size].coerceIn(range.lowMidi, roundCeiling)
                        val bpm = 80
                        val bMs = beatMs(bpm)
                        val notes = listOf(
                            NoteEvent(midiNote = anchor, durationMs = (bMs * 1.5).roundToInt(), velocity = 0.45),
                            NoteEvent(midiNote = anchor, durationMs = (bMs * 1.5).roundToInt(), velocity = 0.82),
                            NoteEvent(midiNote = anchor, durationMs = (bMs * 1.5).roundToInt(), velocity = 0.45),
                            NoteEvent(midiNote = null, durationMs = (bMs * 1.5).roundToInt(), velocity = 0.0),
                        )
                        createPatternStep(
                            id = "r3_s${index + 1}",
                            round = RoundType.ROUND_3_BRIDGE,
                            title = "Dynamic Bridge Swell",
                            vowelOrSyllable = "oo → ah → oo",
                            bpm = bpm,
                            notes = notes,
                            fallbackMidi = anchor,
                        )
                    }
                }
            }
            out += step
            elapsedMs += step.durationMs
            index += 1
        }
    }

    private fun buildRound4Cooldown(
        out: MutableList<DrillStep>,
        range: VocalRange,
    ) {
        out += DrillStep(
            id = "r4_cue",
            round = RoundType.ROUND_4_COOLDOWN,
            kind = StepKind.SPOKEN_CUE,
            title = "Gentle Cool-Down",
            spokenCue = "Round 4: Cool-down. Easy descending hums to leave your voice relaxed and fresh.",
            vowelOrSyllable = "mmm",
            targetMidi = range.lowMidi,
            targetNoteName = NoteMath.formatMidiNote(range.lowMidi),
            bpm = 76,
            notes = emptyList(),
            durationMs = COOLDOWN_CUE_DURATION_MS,
        )

        val highStart = (range.passaggioMidi - 2).coerceIn(range.lowMidi, range.highMidi)
        val anchors = (highStart downTo range.lowMidi).toList().ifEmpty { listOf(range.lowMidi) }
        val bpm = 76
        val bMs = beatMs(bpm)
        val exerciseBudgetMs = 88_000
        var elapsedMs = 0
        var index = 0

        while (elapsedMs < exerciseBudgetMs) {
            val anchor = anchors[index % anchors.size]
            val notes = patternEvents(
                anchorMidi = anchor,
                intervals = DESCENDING_HUM_INTERVALS,
                minMidi = range.lowMidi,
                maxMidi = range.highMidi,
                beatDurationMs = bMs,
                beatsPerNote = 1.0,
                breathBeats = 1.5,
                velocity = 0.55,
            )
            val step = createPatternStep(
                id = "r4_s${index + 1}",
                round = RoundType.ROUND_4_COOLDOWN,
                title = "Descending Cool-Down Hum",
                vowelOrSyllable = "mmm",
                bpm = bpm,
                notes = notes,
                fallbackMidi = anchor,
            )
            out += step
            elapsedMs += step.durationMs
            index += 1
        }
    }

    private fun createEarCheckStep(
        id: String,
        rootMidi: Int,
        targetMidi: Int,
    ): DrillStep {
        val bpm = 80
        val notes = listOf(
            NoteEvent(midiNote = rootMidi, durationMs = 1_200, velocity = 0.85, isChime = false),
            NoteEvent(midiNote = null, durationMs = 2_400, velocity = 0.0, isChime = false),
            NoteEvent(midiNote = targetMidi, durationMs = 1_000, velocity = 0.90, isChime = true),
            NoteEvent(midiNote = null, durationMs = 800, velocity = 0.0, isChime = false),
        )
        return DrillStep(
            id = id,
            round = RoundType.ROUND_3_BRIDGE,
            kind = StepKind.EAR_CHECK,
            title = "Eyes-Free Ear Check",
            spokenCue = "Ear check: root note, sing to ${NoteMath.formatMidiNote(targetMidi)} a cappella, then check the chime.",
            vowelOrSyllable = "a cappella",
            targetMidi = targetMidi,
            targetNoteName = NoteMath.formatMidiNote(targetMidi),
            bpm = bpm,
            notes = notes,
            durationMs = notes.sumOf { it.durationMs },
        )
    }

    private fun createPatternStep(
        id: String,
        round: RoundType,
        title: String,
        vowelOrSyllable: String,
        bpm: Int,
        notes: List<NoteEvent>,
        fallbackMidi: Int,
    ): DrillStep {
        val peakMidi = notes.mapNotNull { it.midiNote }.maxOrNull() ?: fallbackMidi
        return DrillStep(
            id = id,
            round = round,
            kind = StepKind.PATTERN,
            title = title,
            spokenCue = null,
            vowelOrSyllable = vowelOrSyllable,
            targetMidi = peakMidi,
            targetNoteName = NoteMath.formatMidiNote(peakMidi),
            bpm = bpm,
            notes = notes,
            durationMs = notes.sumOf { it.durationMs },
        )
    }

    private fun patternEvents(
        anchorMidi: Int,
        intervals: IntArray,
        minMidi: Int,
        maxMidi: Int,
        beatDurationMs: Int,
        beatsPerNote: Double,
        breathBeats: Double,
        velocity: Double,
    ): List<NoteEvent> {
        val noteDurationMs = (beatDurationMs * beatsPerNote).roundToInt().coerceAtLeast(120)
        val breathMs = (beatDurationMs * breathBeats).roundToInt().coerceAtLeast(250)
        val events = ArrayList<NoteEvent>(intervals.size + 1)
        for (interval in intervals) {
            val midi = (anchorMidi + interval).coerceIn(minMidi, maxMidi)
            events += NoteEvent(midiNote = midi, durationMs = noteDurationMs, velocity = velocity)
        }
        events += NoteEvent(midiNote = null, durationMs = breathMs, velocity = 0.0)
        return events
    }

    private fun oscillateAnchors(startMidi: Int, endMidi: Int): List<Int> {
        if (endMidi <= startMidi) return listOf(startMidi)
        val up = (startMidi..endMidi).toList()
        val down = ((endMidi - 1) downTo (startMidi + 1)).toList()
        return up + down
    }

    private fun beatMs(bpm: Int): Int = (60_000.0 / bpm.coerceIn(40, 220)).roundToInt()
}
