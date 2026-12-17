/**
 * Pure deterministic music math, vocal range sanitization, Post-Drive check-in feel,
 * and 4-round daily vocal gym routine sequencer.
 *
 * Pure ES module — zero DOM, network, or storage dependencies.
 * Mirrors `:core` (`NoteMath`, `VocalRange`, `VoiceFeel`, `DailyRoutineSequencer`).
 */

export const A4_MIDI = 69;
export const A4_HZ = 440.0;
export const MIN_MIDI = 0;
export const MAX_MIDI = 127;

export const DEFAULT_LOW_MIDI = 45; // A2
export const DEFAULT_HIGH_MIDI = 64; // E4
export const MIN_SUPPORTED_MIDI = 33; // A1
export const MAX_SUPPORTED_MIDI = 96; // C7
export const MIN_SPAN_SEMITONES = 5;
export const SAFETY_TRIM_SEMITONES = 2;

export const MIN_LEVEL = 1;
export const MAX_LEVEL = 5;
export const INTRO_DURATION_MS = 10_000;
export const DEFAULT_SPOKEN_INTRO =
  'Welcome back to VoiceCoach. Keep your eyes on the road, breathe low and easy, and stay free of tension.';

export const VOICE_FEEL = Object.freeze({
  FELT_FREE: 'felt_free',
  SLIGHT_TENSION: 'slight_tension',
  TIRED: 'tired',
});

export const VOICE_FEEL_LABELS = Object.freeze({
  [VOICE_FEEL.FELT_FREE]: 'Felt Free',
  [VOICE_FEEL.SLIGHT_TENSION]: 'Slight Tension',
  [VOICE_FEEL.TIRED]: 'Tired',
});

export const ROUND_TYPES = Object.freeze({
  INTRO: Object.freeze({ id: 'INTRO', displayName: 'Coach Intro' }),
  ROUND_1_SOVT: Object.freeze({ id: 'ROUND_1_SOVT', displayName: 'Round 1 · SOVT & Airflow Warmup' }),
  ROUND_2_RESONANCE: Object.freeze({ id: 'ROUND_2_RESONANCE', displayName: 'Round 2 · Resonance & Pure Vowels' }),
  ROUND_3_BRIDGE: Object.freeze({ id: 'ROUND_3_BRIDGE', displayName: 'Round 3 · Bridge, Mix & Agility' }),
  ROUND_4_COOLDOWN: Object.freeze({ id: 'ROUND_4_COOLDOWN', displayName: 'Round 4 · Cool-Down' }),
});

export const STEP_KINDS = Object.freeze({
  SPOKEN_CUE: 'SPOKEN_CUE',
  PATTERN: 'PATTERN',
  EAR_CHECK: 'EAR_CHECK',
});

const SHARP_NAMES = Object.freeze([
  'C', 'C#', 'D', 'D#', 'E', 'F', 'F#', 'G', 'G#', 'A', 'A#', 'B',
]);

const BASE_SEMITONES = Object.freeze({
  C: 0,
  D: 2,
  E: 4,
  F: 5,
  G: 7,
  A: 9,
  B: 11,
});

const CUE_DURATION_MS = 5_000;
const COOLDOWN_CUE_DURATION_MS = 4_000;

const FIVE_TONE_INTERVALS = Object.freeze([0, 2, 4, 5, 7, 5, 4, 2, 0]);
const OCTAVE_SIREN_INTERVALS = Object.freeze([0, 4, 7, 12, 7, 4, 0]);
const ARPEGGIO_INTERVALS = Object.freeze([0, 4, 7, 12, 7, 4, 0]);
const NINE_TONE_INTERVALS = Object.freeze([0, 2, 4, 5, 7, 9, 11, 12, 14, 12, 11, 9, 7, 5, 4, 2, 0]);
const DESCENDING_HUM_INTERVALS = Object.freeze([7, 5, 4, 2, 0]);
const VOWEL_CYCLE = Object.freeze([
  'mah-meh-mee-moh-moo',
  'nay-nay-nay',
  'mah-meh-mee-moh-moo',
  'nay-nay-nay',
]);
const SUSTAIN_VOWELS = Object.freeze(['mah', 'meh', 'mee', 'moh', 'moo']);

function clampNumber(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

/**
 * Converts a MIDI note (`0..127`, integer or fractional) to Hz (`A4 = 440.0`).
 * Fails closed to `0.0` on non-finite or out-of-range inputs.
 * @param {number} midi
 * @returns {number}
 */
export function midiToHz(midi) {
  if (typeof midi !== 'number' || !Number.isFinite(midi) || midi < MIN_MIDI || midi > MAX_MIDI) {
    return 0.0;
  }
  return A4_HZ * Math.pow(2.0, (midi - A4_MIDI) / 12.0);
}

/**
 * Converts a positive finite frequency in Hz to fractional MIDI (`A4 = 69.0`).
 * Fails closed to `null` on non-positive or non-finite inputs.
 * @param {number} hz
 * @returns {number | null}
 */
export function hzToFractionalMidi(hz) {
  if (typeof hz !== 'number' || !Number.isFinite(hz) || hz <= 0.0) {
    return null;
  }
  const midi = A4_MIDI + 12.0 * Math.log2(hz / A4_HZ);
  return Number.isFinite(midi) ? midi : null;
}

/**
 * Returns signed pitch error in cents (`actualHz` relative to `referenceHz`).
 * Fails closed to `null` if either input is non-finite or `<= 0`.
 * @param {number} actualHz
 * @param {number} referenceHz
 * @returns {number | null}
 */
export function centsBetween(actualHz, referenceHz) {
  if (
    typeof actualHz !== 'number' ||
    typeof referenceHz !== 'number' ||
    !Number.isFinite(actualHz) ||
    !Number.isFinite(referenceHz) ||
    actualHz <= 0.0 ||
    referenceHz <= 0.0
  ) {
    return null;
  }
  const cents = 1200.0 * Math.log2(actualHz / referenceHz);
  return Number.isFinite(cents) ? cents : null;
}

/**
 * Formats an integer MIDI note (`0..127`) using canonical sharp names (e.g. `64 -> "E4"`).
 * Fails closed to `'--'` on invalid/non-integer/out-of-range values.
 * @param {number} midi
 * @returns {string}
 */
export function formatNoteName(midi) {
  if (typeof midi !== 'number' || !Number.isInteger(midi) || midi < MIN_MIDI || midi > MAX_MIDI) {
    return '--';
  }
  const pitchClass = midi % 12;
  const octave = Math.floor(midi / 12) - 1;
  return `${SHARP_NAMES[pitchClass]}${octave}`;
}

export const formatMidiNote = formatNoteName;

/**
 * Finds the nearest equal-temperament MIDI note and signed cents error for `hz`.
 * Fails closed to `null` on invalid inputs.
 * @param {number} hz
 * @returns {{ midi: number, noteName: string, centsError: number, targetHz: number } | null}
 */
export function nearestNote(hz) {
  const fractional = hzToFractionalMidi(hz);
  if (fractional === null) return null;
  const midi = clampNumber(Math.round(fractional), MIN_MIDI, MAX_MIDI);
  const targetHz = midiToHz(midi);
  const centsError = centsBetween(hz, targetHz);
  if (centsError === null) return null;
  return {
    midi,
    noteName: formatNoteName(midi),
    centsError,
    targetHz,
  };
}

/**
 * Parses a note string like `"E4"`, `"C#3"`, `"Bb2"`, `"C-1"` into MIDI (`0..127`).
 * Fails closed to `null` on null, blank, malformed, or out-of-range inputs.
 * @param {unknown} input
 * @returns {number | null}
 */
export function parseNoteName(input) {
  if (typeof input !== 'string') return null;
  const trimmed = input.trim();
  if (trimmed.length < 2) return null;

  const letter = trimmed[0].toUpperCase();
  const baseSemitone = BASE_SEMITONES[letter];
  if (baseSemitone === undefined) return null;

  const rest = trimmed.slice(1);
  let accidentalOffset = 0;
  let octavePart = rest;
  if (rest.startsWith('#')) {
    accidentalOffset = 1;
    octavePart = rest.slice(1);
  } else if (rest.startsWith('b') || rest.startsWith('B')) {
    accidentalOffset = -1;
    octavePart = rest.slice(1);
  }

  if (octavePart.length === 0) return null;
  const isNegative = octavePart.startsWith('-');
  const digits = isNegative ? octavePart.slice(1) : octavePart;
  if (digits.length === 0 || digits.length > 2 || !/^[0-9]+$/.test(digits)) {
    return null;
  }

  const octave = Number.parseInt(octavePart, 10);
  if (!Number.isInteger(octave) || octave < -1 || octave > 9) {
    return null;
  }

  const midi = (octave + 1) * 12 + baseSemitone + accidentalOffset;
  return midi >= MIN_MIDI && midi <= MAX_MIDI ? midi : null;
}

/**
 * Parses a persisted VoiceFeel key case-insensitively, failing closed to `null`.
 * @param {unknown} key
 * @returns {'felt_free' | 'slight_tension' | 'tired' | null}
 */
export function parseVoiceFeel(key) {
  if (typeof key !== 'string') return null;
  const normalized = key.trim().toLowerCase();
  if (
    normalized === VOICE_FEEL.FELT_FREE ||
    normalized === VOICE_FEEL.SLIGHT_TENSION ||
    normalized === VOICE_FEEL.TIRED
  ) {
    return normalized;
  }
  return null;
}

/**
 * @param {unknown} feel
 * @returns {boolean}
 */
export function requiresSafetyTrim(feel) {
  const parsed = parseVoiceFeel(feel);
  return parsed === VOICE_FEEL.SLIGHT_TENSION || parsed === VOICE_FEEL.TIRED;
}

/**
 * @param {unknown} feel
 * @returns {string | null}
 */
export function voiceFeelLabel(feel) {
  const parsed = parseVoiceFeel(feel);
  return parsed ? VOICE_FEEL_LABELS[parsed] : null;
}

/**
 * Estimates *passaggio* around ~67% up the usable range, clamped to `[lowMidi + 2, highMidi - 2]`.
 * Fails closed to default range estimate if bounds are invalid.
 * @param {number} lowMidi
 * @param {number} highMidi
 * @returns {number}
 */
export function estimatePassaggioMidi(lowMidi, highMidi) {
  if (
    !Number.isInteger(lowMidi) ||
    !Number.isInteger(highMidi) ||
    lowMidi < MIN_SUPPORTED_MIDI ||
    lowMidi > MAX_SUPPORTED_MIDI ||
    highMidi < MIN_SUPPORTED_MIDI ||
    highMidi > MAX_SUPPORTED_MIDI ||
    highMidi - lowMidi < MIN_SPAN_SEMITONES
  ) {
    return DEFAULT_LOW_MIDI + Math.round((DEFAULT_HIGH_MIDI - DEFAULT_LOW_MIDI) * 0.67);
  }
  const span = highMidi - lowMidi;
  const raw = lowMidi + Math.round(span * 0.67);
  return clampNumber(raw, lowMidi + 2, highMidi - 2);
}

export const DEFAULT_VOCAL_RANGE = Object.freeze({
  lowMidi: DEFAULT_LOW_MIDI,
  highMidi: DEFAULT_HIGH_MIDI,
  passaggioMidi: estimatePassaggioMidi(DEFAULT_LOW_MIDI, DEFAULT_HIGH_MIDI),
  spanSemitones: DEFAULT_HIGH_MIDI - DEFAULT_LOW_MIDI,
});

/**
 * Sanitizes a vocal range (`A1..C7`, minimum 5-semitone span), failing closed to `DEFAULT_VOCAL_RANGE` (`A2..E4`).
 * Accepts either `(lowMidi, highMidi, passaggioMidi)` or `({ lowMidi, highMidi, passaggioMidi })`.
 * @param {number | { lowMidi?: unknown, highMidi?: unknown, passaggioMidi?: unknown }} lowOrRange
 * @param {number} [highMidi]
 * @param {number | null} [passaggioMidi]
 * @returns {{ lowMidi: number, highMidi: number, passaggioMidi: number, spanSemitones: number }}
 */
export function sanitizeVocalRange(lowOrRange, highMidi, passaggioMidi = null) {
  let low = lowOrRange;
  let high = highMidi;
  let pass = passaggioMidi;

  if (lowOrRange !== null && typeof lowOrRange === 'object' && !Array.isArray(lowOrRange)) {
    low = lowOrRange.lowMidi;
    high = lowOrRange.highMidi;
    pass = lowOrRange.passaggioMidi ?? null;
  }

  if (
    typeof low !== 'number' ||
    typeof high !== 'number' ||
    !Number.isInteger(low) ||
    !Number.isInteger(high) ||
    low < MIN_SUPPORTED_MIDI ||
    low > MAX_SUPPORTED_MIDI ||
    high < MIN_SUPPORTED_MIDI ||
    high > MAX_SUPPORTED_MIDI ||
    high - low < MIN_SPAN_SEMITONES
  ) {
    return DEFAULT_VOCAL_RANGE;
  }

  const candidatePassaggio =
    typeof pass === 'number' && Number.isInteger(pass)
      ? pass
      : estimatePassaggioMidi(low, high);
  const safePassaggio = clampNumber(candidatePassaggio, low + 2, high - 2);
  return Object.freeze({
    lowMidi: low,
    highMidi: high,
    passaggioMidi: safePassaggio,
    spanSemitones: high - low,
  });
}

/**
 * Adapts a vocal range for today's session.
 * When `priorVoiceFeel` is `slight_tension` or `tired`, trims 2 semitones off the top note
 * while preserving at least `MIN_SPAN_SEMITONES` above `lowMidi`.
 * @param {unknown} range
 * @param {unknown} priorVoiceFeel
 */
export function adaptRangeForFeel(range, priorVoiceFeel) {
  const safeBase = sanitizeVocalRange(range);
  if (!requiresSafetyTrim(priorVoiceFeel)) {
    return safeBase;
  }
  const trimmedHigh = Math.max(
    safeBase.lowMidi + MIN_SPAN_SEMITONES,
    safeBase.highMidi - SAFETY_TRIM_SEMITONES,
  );
  const trimmedPassaggio = Math.min(
    estimatePassaggioMidi(safeBase.lowMidi, trimmedHigh),
    safeBase.passaggioMidi,
  );
  return sanitizeVocalRange(safeBase.lowMidi, trimmedHigh, trimmedPassaggio);
}

/**
 * Parses note names (e.g. `"A2"`, `"E4"`) into a sanitized VocalRange, failing closed to `DEFAULT_VOCAL_RANGE`.
 */
export function rangeFromNoteNames(lowNote, highNote, passaggioNote = null) {
  const low = parseNoteName(lowNote);
  const high = parseNoteName(highNote);
  if (low === null || high === null) return DEFAULT_VOCAL_RANGE;
  const pass = parseNoteName(passaggioNote);
  return sanitizeVocalRange(low, high, pass);
}

function beatMs(bpm) {
  return Math.round(60_000.0 / clampNumber(bpm, 40, 220));
}

function oscillateAnchors(startMidi, endMidi) {
  if (endMidi <= startMidi) return [startMidi];
  const anchors = [];
  for (let m = startMidi; m <= endMidi; m += 1) anchors.push(m);
  for (let m = endMidi - 1; m >= startMidi + 1; m -= 1) anchors.push(m);
  return anchors;
}

function patternEvents({
  anchorMidi,
  intervals,
  minMidi,
  maxMidi,
  beatDurationMs,
  beatsPerNote,
  breathBeats,
  velocity,
}) {
  const noteDurationMs = Math.max(120, Math.round(beatDurationMs * beatsPerNote));
  const breathMs = Math.max(250, Math.round(beatDurationMs * breathBeats));
  const events = [];
  for (const interval of intervals) {
    const midiNote = clampNumber(anchorMidi + interval, minMidi, maxMidi);
    events.push(Object.freeze({ midiNote, durationMs: noteDurationMs, velocity, isChime: false }));
  }
  events.push(Object.freeze({ midiNote: null, durationMs: breathMs, velocity: 0.0, isChime: false }));
  return Object.freeze(events);
}

function createPatternStep({ id, round, title, vowelOrSyllable, bpm, notes, fallbackMidi }) {
  let peakMidi = null;
  let durationMs = 0;
  for (const n of notes) {
    durationMs += n.durationMs;
    if (n.midiNote !== null && (peakMidi === null || n.midiNote > peakMidi)) {
      peakMidi = n.midiNote;
    }
  }
  const targetMidi = peakMidi ?? fallbackMidi;
  return Object.freeze({
    id,
    round,
    kind: STEP_KINDS.PATTERN,
    title,
    spokenCue: null,
    vowelOrSyllable,
    targetMidi,
    targetNoteName: formatNoteName(targetMidi),
    bpm,
    notes,
    durationMs,
  });
}

function createEarCheckStep({ id, rootMidi, targetMidi }) {
  const notes = Object.freeze([
    Object.freeze({ midiNote: rootMidi, durationMs: 1_200, velocity: 0.85, isChime: false }),
    Object.freeze({ midiNote: null, durationMs: 2_400, velocity: 0.0, isChime: false }),
    Object.freeze({ midiNote: targetMidi, durationMs: 1_000, velocity: 0.90, isChime: true }),
    Object.freeze({ midiNote: null, durationMs: 800, velocity: 0.0, isChime: false }),
  ]);
  const targetNoteName = formatNoteName(targetMidi);
  return Object.freeze({
    id,
    round: ROUND_TYPES.ROUND_3_BRIDGE,
    kind: STEP_KINDS.EAR_CHECK,
    title: 'Eyes-Free Ear Check',
    spokenCue: `Ear check: root note, sing to ${targetNoteName} a cappella, then check the chime.`,
    vowelOrSyllable: 'a cappella',
    targetMidi,
    targetNoteName,
    bpm: 80,
    notes,
    durationMs: 5_400,
  });
}

function buildRound1Sovt(out, range, isRecovery) {
  const cueText = isRecovery
    ? 'Round 1: Extended SOVT recovery warmup. Easy lip trills and hums with steady airflow and zero throat squeeze.'
    : 'Round 1: SOVT and airflow warmup. Gentle lip trills and hums with steady airflow and zero throat squeeze.';
  out.push(
    Object.freeze({
      id: 'r1_cue',
      round: ROUND_TYPES.ROUND_1_SOVT,
      kind: STEP_KINDS.SPOKEN_CUE,
      title: 'SOVT & Airflow Warmup',
      spokenCue: cueText,
      vowelOrSyllable: 'lip trill / hum',
      targetMidi: range.lowMidi,
      targetNoteName: formatNoteName(range.lowMidi),
      bpm: 96,
      notes: Object.freeze([]),
      durationMs: CUE_DURATION_MS,
    }),
  );

  const exerciseBudgetMs = isRecovery ? 215_000 : 185_000;
  const fiveToneAnchors = oscillateAnchors(range.lowMidi, Math.max(range.lowMidi, range.highMidi - 7));
  const sirenAnchors = oscillateAnchors(range.lowMidi, Math.max(range.lowMidi, range.highMidi - 12));

  let elapsedMs = 0;
  let index = 0;
  while (elapsedMs < exerciseBudgetMs) {
    const useSiren = index % 3 === 2;
    let step;
    if (useSiren) {
      const anchor = sirenAnchors[index % sirenAnchors.length];
      const bpm = 92;
      const notes = patternEvents({
        anchorMidi: anchor,
        intervals: OCTAVE_SIREN_INTERVALS,
        minMidi: range.lowMidi,
        maxMidi: range.highMidi,
        beatDurationMs: beatMs(bpm),
        beatsPerNote: 1.25,
        breathBeats: 1.5,
        velocity: 0.72,
      });
      step = createPatternStep({
        id: `r1_s${index + 1}`,
        round: ROUND_TYPES.ROUND_1_SOVT,
        title: 'Octave SOVT Siren',
        vowelOrSyllable: index % 2 === 0 ? 'lip trill' : 'gentle hum',
        bpm,
        notes,
        fallbackMidi: anchor,
      });
    } else {
      const anchor = fiveToneAnchors[index % fiveToneAnchors.length];
      const bpm = 104;
      const notes = patternEvents({
        anchorMidi: anchor,
        intervals: FIVE_TONE_INTERVALS,
        minMidi: range.lowMidi,
        maxMidi: range.highMidi,
        beatDurationMs: beatMs(bpm),
        beatsPerNote: 1.0,
        breathBeats: 1.5,
        velocity: 0.72,
      });
      step = createPatternStep({
        id: `r1_s${index + 1}`,
        round: ROUND_TYPES.ROUND_1_SOVT,
        title: '5-Tone Lip Trill Glide',
        vowelOrSyllable: index % 2 === 0 ? 'lip trill' : 'hum',
        bpm,
        notes,
        fallbackMidi: anchor,
      });
    }
    out.push(step);
    elapsedMs += step.durationMs;
    index += 1;
  }
}

function buildRound2Resonance(out, range) {
  out.push(
    Object.freeze({
      id: 'r2_cue',
      round: ROUND_TYPES.ROUND_2_RESONANCE,
      kind: STEP_KINDS.SPOKEN_CUE,
      title: 'Resonance & Pure Vowels',
      spokenCue:
        'Round 2: Resonance, clean onset, and pure vowels. Relax your jaw and hit each note dead-center without scooping.',
      vowelOrSyllable: 'mah-meh-mee-moh-moo',
      targetMidi: range.passaggioMidi,
      targetNoteName: formatNoteName(range.passaggioMidi),
      bpm: 100,
      notes: Object.freeze([]),
      durationMs: CUE_DURATION_MS,
    }),
  );

  const midLow = Math.min(range.lowMidi + 2, range.passaggioMidi);
  const midHigh = clampNumber(range.passaggioMidi, range.lowMidi, range.highMidi);
  const holdAnchors = oscillateAnchors(midLow, midHigh);
  const patternAnchors = oscillateAnchors(range.lowMidi, Math.max(range.lowMidi, midHigh - 4));

  const exerciseBudgetMs = 210_000;
  let elapsedMs = 0;
  let index = 0;
  while (elapsedMs < exerciseBudgetMs) {
    const isHold = index % 3 === 0;
    let step;
    if (isHold) {
      const anchor = clampNumber(holdAnchors[index % holdAnchors.length], range.lowMidi, range.highMidi);
      const bpm = 76;
      const bMs = beatMs(bpm);
      const vowel = SUSTAIN_VOWELS[index % SUSTAIN_VOWELS.length];
      const notes = Object.freeze([
        Object.freeze({ midiNote: anchor, durationMs: Math.round(bMs * 4.0), velocity: 0.78, isChime: false }),
        Object.freeze({ midiNote: null, durationMs: Math.round(bMs * 1.5), velocity: 0.0, isChime: false }),
      ]);
      step = createPatternStep({
        id: `r2_s${index + 1}`,
        round: ROUND_TYPES.ROUND_2_RESONANCE,
        title: 'Clean-Onset Sustained Hold',
        vowelOrSyllable: vowel,
        bpm,
        notes,
        fallbackMidi: anchor,
      });
    } else {
      const anchor = patternAnchors[index % patternAnchors.length];
      const bpm = 100;
      const syllable = VOWEL_CYCLE[index % VOWEL_CYCLE.length];
      const notes = patternEvents({
        anchorMidi: anchor,
        intervals: FIVE_TONE_INTERVALS,
        minMidi: range.lowMidi,
        maxMidi: midHigh,
        beatDurationMs: beatMs(bpm),
        beatsPerNote: 1.0,
        breathBeats: 1.5,
        velocity: 0.80,
      });
      step = createPatternStep({
        id: `r2_s${index + 1}`,
        round: ROUND_TYPES.ROUND_2_RESONANCE,
        title: '5-Tone Pure Vowels',
        vowelOrSyllable: syllable,
        bpm,
        notes,
        fallbackMidi: anchor,
      });
    }
    out.push(step);
    elapsedMs += step.durationMs;
    index += 1;
  }
}

function buildRound3Bridge(out, range, level, isRecovery) {
  const roundCeiling =
    isRecovery && range.spanSemitones >= 10
      ? Math.max(
          range.lowMidi + MIN_SPAN_SEMITONES,
          Math.min(range.highMidi, range.passaggioMidi + 3),
        )
      : range.highMidi;

  const cueText = isRecovery
    ? "Round 3: Gentle bridge and mix. Stay light as pitch rises, narrow your vowel slightly, and respect today's recovery ceiling."
    : 'Round 3: Bridge, mix, and agility. Stay light as pitch rises and narrow the vowel slightly through your passaggio.';

  out.push(
    Object.freeze({
      id: 'r3_cue',
      round: ROUND_TYPES.ROUND_3_BRIDGE,
      kind: STEP_KINDS.SPOKEN_CUE,
      title: 'Bridge, Mix & Agility',
      spokenCue: cueText,
      vowelOrSyllable: 'narrow mix',
      targetMidi: roundCeiling,
      targetNoteName: formatNoteName(roundCeiling),
      bpm: 108,
      notes: Object.freeze([]),
      durationMs: CUE_DURATION_MS,
    }),
  );

  const bridgeBaseLow = Math.max(range.lowMidi, range.passaggioMidi - 9);
  const arpMaxAnchor = Math.max(range.lowMidi, roundCeiling - 12);
  const runMaxAnchor = Math.max(range.lowMidi, roundCeiling - 14);
  const arpAnchors = oscillateAnchors(Math.min(bridgeBaseLow, arpMaxAnchor), arpMaxAnchor);
  const runAnchors = oscillateAnchors(range.lowMidi, runMaxAnchor);
  const swellAnchors = oscillateAnchors(range.passaggioMidi - 2, roundCeiling);

  const exerciseBudgetMs = isRecovery ? 205_000 : 240_000;
  const enableEarChecks = level >= 3;
  let elapsedMs = 0;
  let index = 0;
  let earCheckCount = 0;

  while (elapsedMs < exerciseBudgetMs) {
    const shouldInsertEarCheck =
      enableEarChecks &&
      (index % 6 === 4 || (earCheckCount === 0 && elapsedMs > Math.floor(exerciseBudgetMs / 2)));

    let step;
    if (shouldInsertEarCheck) {
      const anchor = clampNumber(arpAnchors[earCheckCount % arpAnchors.length], range.lowMidi, roundCeiling);
      const targetInterval = earCheckCount % 2 === 0 ? 7 : 12;
      const targetMidi = clampNumber(anchor + targetInterval, range.lowMidi, roundCeiling);
      earCheckCount += 1;
      step = createEarCheckStep({
        id: `r3_ear_${earCheckCount}`,
        rootMidi: anchor,
        targetMidi,
      });
    } else {
      const variant = index % 3;
      if (variant === 0) {
        const anchor = arpAnchors[index % arpAnchors.length];
        const bpm = 108;
        const notes = patternEvents({
          anchorMidi: anchor,
          intervals: ARPEGGIO_INTERVALS,
          minMidi: range.lowMidi,
          maxMidi: roundCeiling,
          beatDurationMs: beatMs(bpm),
          beatsPerNote: 1.0,
          breathBeats: 1.5,
          velocity: isRecovery ? 0.72 : 0.82,
        });
        step = createPatternStep({
          id: `r3_s${index + 1}`,
          round: ROUND_TYPES.ROUND_3_BRIDGE,
          title: '1-3-5-8-5-3-1 Arpeggio',
          vowelOrSyllable: 'gug / mum',
          bpm,
          notes,
          fallbackMidi: anchor,
        });
      } else if (variant === 1) {
        const anchor = runAnchors[index % runAnchors.length];
        const bpm = level >= 3 ? 128 : 116;
        const notes = patternEvents({
          anchorMidi: anchor,
          intervals: NINE_TONE_INTERVALS,
          minMidi: range.lowMidi,
          maxMidi: roundCeiling,
          beatDurationMs: beatMs(bpm),
          beatsPerNote: 0.75,
          breathBeats: 1.5,
          velocity: isRecovery ? 0.70 : 0.82,
        });
        step = createPatternStep({
          id: `r3_s${index + 1}`,
          round: ROUND_TYPES.ROUND_3_BRIDGE,
          title: '9-Tone Bridge Agility Run',
          vowelOrSyllable: 'narrow oo-oh',
          bpm,
          notes,
          fallbackMidi: anchor,
        });
      } else {
        const anchor = clampNumber(swellAnchors[index % swellAnchors.length], range.lowMidi, roundCeiling);
        const bpm = 80;
        const bMs = beatMs(bpm);
        const notes = Object.freeze([
          Object.freeze({ midiNote: anchor, durationMs: Math.round(bMs * 1.5), velocity: 0.45, isChime: false }),
          Object.freeze({ midiNote: anchor, durationMs: Math.round(bMs * 1.5), velocity: 0.82, isChime: false }),
          Object.freeze({ midiNote: anchor, durationMs: Math.round(bMs * 1.5), velocity: 0.45, isChime: false }),
          Object.freeze({ midiNote: null, durationMs: Math.round(bMs * 1.5), velocity: 0.0, isChime: false }),
        ]);
        step = createPatternStep({
          id: `r3_s${index + 1}`,
          round: ROUND_TYPES.ROUND_3_BRIDGE,
          title: 'Dynamic Bridge Swell',
          vowelOrSyllable: 'oo → ah → oo',
          bpm,
          notes,
          fallbackMidi: anchor,
        });
      }
    }
    out.push(step);
    elapsedMs += step.durationMs;
    index += 1;
  }
}

function buildRound4Cooldown(out, range) {
  out.push(
    Object.freeze({
      id: 'r4_cue',
      round: ROUND_TYPES.ROUND_4_COOLDOWN,
      kind: STEP_KINDS.SPOKEN_CUE,
      title: 'Gentle Cool-Down',
      spokenCue: 'Round 4: Cool-down. Easy descending hums to leave your voice relaxed and fresh.',
      vowelOrSyllable: 'mmm',
      targetMidi: range.lowMidi,
      targetNoteName: formatNoteName(range.lowMidi),
      bpm: 76,
      notes: Object.freeze([]),
      durationMs: COOLDOWN_CUE_DURATION_MS,
    }),
  );

  const highStart = clampNumber(range.passaggioMidi - 2, range.lowMidi, range.highMidi);
  const anchors = [];
  for (let m = highStart; m >= range.lowMidi; m -= 1) {
    anchors.push(m);
  }
  if (anchors.length === 0) anchors.push(range.lowMidi);

  const bpm = 76;
  const bMs = beatMs(bpm);
  const exerciseBudgetMs = 88_000;
  let elapsedMs = 0;
  let index = 0;

  while (elapsedMs < exerciseBudgetMs) {
    const anchor = anchors[index % anchors.length];
    const notes = patternEvents({
      anchorMidi: anchor,
      intervals: DESCENDING_HUM_INTERVALS,
      minMidi: range.lowMidi,
      maxMidi: range.highMidi,
      beatDurationMs: bMs,
      beatsPerNote: 1.0,
      breathBeats: 1.5,
      velocity: 0.55,
    });
    const step = createPatternStep({
      id: `r4_s${index + 1}`,
      round: ROUND_TYPES.ROUND_4_COOLDOWN,
      title: 'Descending Cool-Down Hum',
      vowelOrSyllable: 'mmm',
      bpm,
      notes,
      fallbackMidi: anchor,
    });
    out.push(step);
    elapsedMs += step.durationMs;
    index += 1;
  }
}

/**
 * Builds a deterministic 4-round 12–15 min daily vocal routine (+10s intro).
 * Invalid ranges fail closed to `DEFAULT_VOCAL_RANGE` (`A2..E4`) and `level` clamps to `1..5`.
 * @param {object} [options]
 * @param {unknown} [options.range]
 * @param {number} [options.level=1]
 * @param {unknown} [options.priorVoiceFeel=null]
 * @param {string} [options.spokenIntroText]
 */
export function buildDailyRoutine({
  range = DEFAULT_VOCAL_RANGE,
  level = MIN_LEVEL,
  priorVoiceFeel = null,
  spokenIntroText = DEFAULT_SPOKEN_INTRO,
} = {}) {
  const safeBaseRange = sanitizeVocalRange(range);
  const safeLevel =
    typeof level === 'number' && Number.isFinite(level)
      ? clampNumber(Math.round(level), MIN_LEVEL, MAX_LEVEL)
      : MIN_LEVEL;
  const parsedFeel = parseVoiceFeel(priorVoiceFeel);
  const isSovtRecoveryMode = requiresSafetyTrim(parsedFeel);
  const effectiveRange = adaptRangeForFeel(safeBaseRange, parsedFeel);
  const safeIntro =
    typeof spokenIntroText === 'string' && spokenIntroText.trim().length > 0
      ? spokenIntroText.trim()
      : DEFAULT_SPOKEN_INTRO;

  const steps = [];

  steps.push(
    Object.freeze({
      id: 'intro_0',
      round: ROUND_TYPES.INTRO,
      kind: STEP_KINDS.SPOKEN_CUE,
      title: '10-Second Coach Intro',
      spokenCue: safeIntro,
      vowelOrSyllable: 'listen',
      targetMidi: effectiveRange.highMidi,
      targetNoteName: formatNoteName(effectiveRange.highMidi),
      bpm: 60,
      notes: Object.freeze([]),
      durationMs: INTRO_DURATION_MS,
    }),
  );

  buildRound1Sovt(steps, effectiveRange, isSovtRecoveryMode);
  buildRound2Resonance(steps, effectiveRange);
  buildRound3Bridge(steps, effectiveRange, safeLevel, isSovtRecoveryMode);
  buildRound4Cooldown(steps, effectiveRange);

  const totalDurationMs = steps.reduce((sum, s) => sum + s.durationMs, 0);

  return Object.freeze({
    baseRange: safeBaseRange,
    effectiveRange,
    level: safeLevel,
    priorVoiceFeel: parsedFeel,
    isSovtRecoveryMode,
    steps: Object.freeze(steps),
    totalDurationMs,
    hasEarChecks: steps.some((s) => s.kind === STEP_KINDS.EAR_CHECK),
  });
}
