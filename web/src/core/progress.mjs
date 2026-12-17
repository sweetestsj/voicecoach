/**
 * Pure deterministic Progress Comparison Engine, Rule-Based Progression Engine,
 * Spoken Coach Intro Generator, and Android-compatible VoiceCoachBackupV2 codec.
 *
 * Pure ES module — zero DOM, network, or storage dependencies.
 * Mirrors `:core` (`ProgressComparisonEngine`, `ProgressionEngine`, `SpokenCoachIntroGenerator`, `VoiceCoachBackupCodec`).
 */
import {
  DEFAULT_HIGH_MIDI,
  DEFAULT_LOW_MIDI,
  DEFAULT_VOCAL_RANGE,
  MAX_LEVEL,
  MAX_MIDI,
  MAX_SUPPORTED_MIDI,
  MIN_LEVEL,
  MIN_MIDI,
  MIN_SPAN_SEMITONES,
  MIN_SUPPORTED_MIDI,
  VOICE_FEEL,
  adaptRangeForFeel,
  formatNoteName,
  parseVoiceFeel,
  requiresSafetyTrim,
  sanitizeVocalRange,
  voiceFeelLabel,
} from './music.mjs';
import { MAX_RMS_DB, MIN_RMS_DB } from './pitch.mjs';

export const MILLIS_PER_DAY = 86_400_000;

export const COMPARISON_WINDOWS = Object.freeze({
  DAYS_30: 'DAYS_30',
  DAYS_90: 'DAYS_90',
  ALL_TIME: 'ALL_TIME',
});

const WINDOW_DAYS = Object.freeze({
  DAYS_30: 30,
  DAYS_90: 90,
  ALL_TIME: null,
});

export const TOLERANCE_TIER_1_CENTS = 35.0;
export const TOLERANCE_TIER_2_CENTS = 20.0;
export const TOLERANCE_TIER_3_CENTS = 12.0;
export const CONSECUTIVE_FREE_SESSIONS_FOR_NUDGE = 3;
export const SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING = 2;

export const MAX_SPOKEN_WORDS = 35;

export const CURRENT_SCHEMA_VERSION = 2;
export const MIN_SUPPORTED_SCHEMA_VERSION = 1;
export const MAX_BACKUP_CHARS = 2 * 1024 * 1024;
export const MAX_DAILY_SESSIONS = 10_000;
export const MAX_BENCHMARKS = 5_000;
const MAX_CLIP_TRACE_FRAMES = 600;
const MAX_CLIP_PATH_CHARS = 256;

function clampNumber(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

function compareByTimestampAndId(a, b) {
  if (a.timestampEpochMs !== b.timestampEpochMs) {
    return a.timestampEpochMs - b.timestampEpochMs;
  }
  return String(a.id).localeCompare(String(b.id));
}

function formatRangeLabel(lowMidi, highMidi) {
  const safeLow =
    typeof lowMidi === 'number' && Number.isInteger(lowMidi) && lowMidi >= MIN_MIDI && lowMidi <= MAX_MIDI
      ? lowMidi
      : null;
  const safeHigh =
    typeof highMidi === 'number' && Number.isInteger(highMidi) && highMidi >= MIN_MIDI && highMidi <= MAX_MIDI
      ? highMidi
      : null;
  if (safeLow !== null && safeHigh !== null && safeLow <= safeHigh) {
    return `${formatNoteName(safeLow)}–${formatNoteName(safeHigh)}`;
  }
  if (safeHigh !== null) {
    return `Top ${formatNoteName(safeHigh)}`;
  }
  return '--';
}

function selectBaseline(nowEpochMs, windowKey, sortedBenchmarks) {
  if (sortedBenchmarks.length < 2) return null;
  const candidates = sortedBenchmarks.slice(0, -1);
  const days = WINDOW_DAYS[windowKey];
  if (days === null || days === undefined) {
    return candidates[0];
  }
  const targetAnchorMs = Math.max(0, nowEpochMs - days * MILLIS_PER_DAY);
  let best = candidates[0];
  let bestDist = Math.abs(best.timestampEpochMs - targetAnchorMs);

  for (let i = 1; i < candidates.length; i += 1) {
    const candidate = candidates[i];
    const dist = Math.abs(candidate.timestampEpochMs - targetAnchorMs);
    if (
      dist < bestDist ||
      (dist === bestDist && compareByTimestampAndId(candidate, best) < 0)
    ) {
      best = candidate;
      bestDist = dist;
    }
  }
  return best;
}

function computeUtcStreakDays(nowEpochMs, completedSessions) {
  if (completedSessions.length === 0) return 0;
  const completedDays = new Set();
  for (const session of completedSessions) {
    completedDays.add(Math.floor(session.timestampEpochMs / MILLIS_PER_DAY));
  }
  const todayDay = Math.floor(nowEpochMs / MILLIS_PER_DAY);
  let cursorDay;
  if (completedDays.has(todayDay)) {
    cursorDay = todayDay;
  } else if (completedDays.has(todayDay - 1)) {
    cursorDay = todayDay - 1;
  } else {
    return 0;
  }
  let streak = 0;
  while (completedDays.has(cursorDay)) {
    streak += 1;
    cursorDay -= 1;
  }
  return streak;
}

/**
 * Pure deterministic Progress Coach comparison engine comparing Today (latest benchmark)
 * against 30 Days Ago, 90 Days Ago, or All-Time earliest using an explicit `nowEpochMs`.
 */
export function compareProgress({
  nowEpochMs = 0,
  window = COMPARISON_WINDOWS.DAYS_30,
  benchmarks = [],
  sessions = [],
} = {}) {
  const safeNowMs =
    typeof nowEpochMs === 'number' && Number.isFinite(nowEpochMs)
      ? Math.max(0, Math.floor(nowEpochMs))
      : 0;
  const safeWindow = Object.prototype.hasOwnProperty.call(WINDOW_DAYS, window)
    ? window
    : COMPARISON_WINDOWS.DAYS_30;

  const sortedBenchmarks = (Array.isArray(benchmarks) ? benchmarks : [])
    .filter(
      (b) =>
        b &&
        typeof b.timestampEpochMs === 'number' &&
        Number.isFinite(b.timestampEpochMs) &&
        b.timestampEpochMs >= 0 &&
        b.timestampEpochMs <= safeNowMs,
    )
    .slice()
    .sort(compareByTimestampAndId);

  const current = sortedBenchmarks.length > 0 ? sortedBenchmarks[sortedBenchmarks.length - 1] : null;
  const baseline = selectBaseline(safeNowMs, safeWindow, sortedBenchmarks);

  const currentPitch =
    current && typeof current.avgPitchErrorCents === 'number' && Number.isFinite(current.avgPitchErrorCents)
      ? Math.max(0.0, current.avgPitchErrorCents)
      : null;
  const baselinePitch =
    baseline && typeof baseline.avgPitchErrorCents === 'number' && Number.isFinite(baseline.avgPitchErrorCents)
      ? Math.max(0.0, baseline.avgPitchErrorCents)
      : null;
  const pitchErrorDeltaCents =
    currentPitch !== null && baselinePitch !== null ? currentPitch - baselinePitch : null;

  const currentStability =
    current && typeof current.holdStabilityPercent === 'number' && Number.isFinite(current.holdStabilityPercent)
      ? clampNumber(current.holdStabilityPercent, 0.0, 100.0)
      : null;
  const baselineStability =
    baseline && typeof baseline.holdStabilityPercent === 'number' && Number.isFinite(baseline.holdStabilityPercent)
      ? clampNumber(baseline.holdStabilityPercent, 0.0, 100.0)
      : null;
  const stabilityDeltaPercent =
    currentStability !== null && baselineStability !== null
      ? currentStability - baselineStability
      : null;

  const currentTop =
    current && Number.isInteger(current.cleanTopMidi) && current.cleanTopMidi >= MIN_MIDI && current.cleanTopMidi <= MAX_MIDI
      ? current.cleanTopMidi
      : null;
  const baselineTop =
    baseline && Number.isInteger(baseline.cleanTopMidi) && baseline.cleanTopMidi >= MIN_MIDI && baseline.cleanTopMidi <= MAX_MIDI
      ? baseline.cleanTopMidi
      : null;
  const cleanTopDeltaSemitones =
    currentTop !== null && baselineTop !== null ? currentTop - baselineTop : null;

  const completedSessions = (Array.isArray(sessions) ? sessions : []).filter(
    (s) =>
      s &&
      s.completed === true &&
      typeof s.timestampEpochMs === 'number' &&
      Number.isFinite(s.timestampEpochMs) &&
      s.timestampEpochMs >= 0 &&
      s.timestampEpochMs <= safeNowMs,
  );

  const days = WINDOW_DAYS[safeWindow];
  const windowStartMs =
    days === null || days === undefined ? 0 : Math.max(0, safeNowMs - days * MILLIS_PER_DAY);
  const sessionsInWindowList = completedSessions.filter((s) => s.timestampEpochMs >= windowStartMs);
  const checkInSessions = sessionsInWindowList.filter((s) => parseVoiceFeel(s.voiceFeel) !== null);
  const freeVoiceSessionRatePercent =
    checkInSessions.length === 0
      ? 0.0
      : (checkInSessions.filter((s) => parseVoiceFeel(s.voiceFeel) === VOICE_FEEL.FELT_FREE).length /
          checkInSessions.length) *
        100.0;

  const currentStreakDays = computeUtcStreakDays(safeNowMs, completedSessions);
  const currentClip =
    current && typeof current.clipRelativePath === 'string' && current.clipRelativePath.trim().length > 0
      ? current.clipRelativePath
      : null;
  const baselineClip =
    baseline && typeof baseline.clipRelativePath === 'string' && baseline.clipRelativePath.trim().length > 0
      ? baseline.clipRelativePath
      : null;

  return Object.freeze({
    window: safeWindow,
    hasBenchmarks: current !== null,
    hasBaselineComparison: current !== null && baseline !== null,
    currentBenchmarkTimestampMs: current ? current.timestampEpochMs : null,
    baselineBenchmarkTimestampMs: baseline ? baseline.timestampEpochMs : null,
    currentPitchErrorCents: currentPitch,
    baselinePitchErrorCents: baselinePitch,
    pitchErrorDeltaCents,
    currentStabilityPercent: currentStability,
    baselineStabilityPercent: baselineStability,
    stabilityDeltaPercent,
    currentRangeLabel: formatRangeLabel(current?.cleanLowMidi ?? null, currentTop),
    baselineRangeLabel: formatRangeLabel(baseline?.cleanLowMidi ?? null, baselineTop),
    cleanTopDeltaSemitones,
    freeVoiceSessionRatePercent,
    sessionsInWindow: sessionsInWindowList.length,
    currentStreakDays,
    totalCompletedSessions: completedSessions.length,
    baselineClipPath: baselineClip,
    baselineClipTimestampMs: baselineClip !== null && baseline ? baseline.timestampEpochMs : null,
    currentClipPath: currentClip,
    currentClipTimestampMs: currentClip !== null && current ? current.timestampEpochMs : null,
  });
}

function tierForTolerance(toleranceCents) {
  if (typeof toleranceCents !== 'number' || !Number.isFinite(toleranceCents) || toleranceCents <= 0.0) {
    return 1;
  }
  if (toleranceCents <= TOLERANCE_TIER_3_CENTS + 0.5) return 3;
  if (toleranceCents <= TOLERANCE_TIER_2_CENTS + 0.5) return 2;
  return 1;
}

function toleranceForTier(tier) {
  if (tier === 3) return TOLERANCE_TIER_3_CENTS;
  if (tier === 2) return TOLERANCE_TIER_2_CENTS;
  return TOLERANCE_TIER_1_CENTS;
}

function evaluateNextToleranceTier(currentTier, validBenchmarks) {
  if (currentTier >= 3 || validBenchmarks.length < SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING) {
    return currentTier;
  }
  const recent = validBenchmarks.slice(-SUSTAINED_BENCHMARKS_FOR_TOLERANCE_TIGHTENING);
  if (currentTier === 1) {
    const meetsTier2 = recent.every(
      (b) => b.avgPitchErrorCents <= TOLERANCE_TIER_2_CENTS && b.holdStabilityPercent >= 80.0,
    );
    return meetsTier2 ? 2 : 1;
  }
  if (currentTier === 2) {
    const meetsTier3 = recent.every(
      (b) => b.avgPitchErrorCents <= TOLERANCE_TIER_3_CENTS && b.holdStabilityPercent >= 88.0,
    );
    return meetsTier3 ? 3 : 2;
  }
  return currentTier;
}

function evaluateLevel(currentLevel, completedSessions, validBenchmarks) {
  const totalCompleted = completedSessions.length;
  const totalFree = completedSessions.filter((s) => parseVoiceFeel(s.voiceFeel) === VOICE_FEEL.FELT_FREE).length;
  const latestBench = validBenchmarks.length > 0 ? validBenchmarks[validBenchmarks.length - 1] : null;

  let earned = 1;
  if (totalCompleted >= 3 && totalFree >= 2) {
    earned = 2;
  }
  if (
    totalCompleted >= 6 &&
    totalFree >= 4 &&
    latestBench !== null &&
    latestBench.avgPitchErrorCents <= 28.0 &&
    latestBench.holdStabilityPercent >= 75.0
  ) {
    earned = 3;
  }
  if (
    totalCompleted >= 12 &&
    totalFree >= 8 &&
    latestBench !== null &&
    latestBench.avgPitchErrorCents <= 20.0 &&
    latestBench.holdStabilityPercent >= 82.0
  ) {
    earned = 4;
  }
  if (
    totalCompleted >= 20 &&
    totalFree >= 14 &&
    latestBench !== null &&
    latestBench.avgPitchErrorCents <= 14.0 &&
    latestBench.holdStabilityPercent >= 88.0
  ) {
    earned = 5;
  }
  return clampNumber(Math.max(currentLevel, earned), MIN_LEVEL, MAX_LEVEL);
}

/**
 * Rule-based vocal progression engine.
 * - Tolerance tightens stepwise (`±35¢ → ±20¢ → ±12¢`) on 2 consecutive qualified benchmarks.
 * - Unlocks Drill Levels `1 → 5` monotonically.
 * - Nudges top note `+1` semitone ONLY after `>= 3` consecutive `felt_free` sessions.
 * - Applies `-2` semitone SOVT recovery trim & pauses all upgrades when latest feel is `slight_tension` or `tired`.
 */
export function evaluateProgression({
  baseRange = DEFAULT_VOCAL_RANGE,
  currentLevel = MIN_LEVEL,
  currentToleranceCents = TOLERANCE_TIER_1_CENTS,
  sessions = [],
  benchmarks = [],
} = {}) {
  const safeBaseRange = sanitizeVocalRange(baseRange);
  const safeCurrentLevel =
    typeof currentLevel === 'number' && Number.isFinite(currentLevel)
      ? clampNumber(Math.round(currentLevel), MIN_LEVEL, MAX_LEVEL)
      : MIN_LEVEL;
  const currentTier = tierForTolerance(currentToleranceCents);

  const completedSessions = (Array.isArray(sessions) ? sessions : [])
    .filter(
      (s) =>
        s &&
        s.completed === true &&
        typeof s.timestampEpochMs === 'number' &&
        Number.isFinite(s.timestampEpochMs) &&
        s.timestampEpochMs >= 0,
    )
    .slice()
    .sort(compareByTimestampAndId);

  const validBenchmarks = (Array.isArray(benchmarks) ? benchmarks : [])
    .filter(
      (b) =>
        b &&
        typeof b.timestampEpochMs === 'number' &&
        Number.isFinite(b.timestampEpochMs) &&
        b.timestampEpochMs >= 0 &&
        typeof b.avgPitchErrorCents === 'number' &&
        Number.isFinite(b.avgPitchErrorCents) &&
        b.avgPitchErrorCents >= 0.0 &&
        typeof b.holdStabilityPercent === 'number' &&
        Number.isFinite(b.holdStabilityPercent),
    )
    .slice()
    .sort(compareByTimestampAndId);

  const latestSession =
    completedSessions.length > 0 ? completedSessions[completedSessions.length - 1] : null;
  const latestFeel = parseVoiceFeel(latestSession?.voiceFeel ?? null);
  const isSovtRecovery = requiresSafetyTrim(latestFeel);

  let consecutiveFree = 0;
  for (let i = completedSessions.length - 1; i >= 0; i -= 1) {
    if (parseVoiceFeel(completedSessions[i].voiceFeel) === VOICE_FEEL.FELT_FREE) {
      consecutiveFree += 1;
    } else {
      break;
    }
  }

  const nextTier = isSovtRecovery
    ? currentTier
    : evaluateNextToleranceTier(currentTier, validBenchmarks);
  const nextToleranceCents = toleranceForTier(nextTier);

  const nextLevel = isSovtRecovery
    ? safeCurrentLevel
    : evaluateLevel(safeCurrentLevel, completedSessions, validBenchmarks);

  const canNudgeUp =
    !isSovtRecovery &&
    consecutiveFree >= CONSECUTIVE_FREE_SESSIONS_FOR_NUDGE &&
    safeBaseRange.highMidi < MAX_SUPPORTED_MIDI;
  const topNoteNudgeSemitones = canNudgeUp ? 1 : 0;
  const recommendedBaseRange =
    topNoteNudgeSemitones > 0
      ? sanitizeVocalRange(safeBaseRange.lowMidi, safeBaseRange.highMidi + topNoteNudgeSemitones)
      : safeBaseRange;

  const todayEffectiveRange = isSovtRecovery
    ? adaptRangeForFeel(recommendedBaseRange, latestFeel)
    : recommendedBaseRange;

  let reasonSummary;
  if (isSovtRecovery) {
    reasonSummary = `Prior ${voiceFeelLabel(latestFeel)}: 2-semitone safety trim to ${formatNoteName(
      todayEffectiveRange.highMidi,
    )} with SOVT recovery.`;
  } else {
    const parts = [];
    if (topNoteNudgeSemitones > 0) {
      parts.push(
        `+1 semitone top-note nudge to ${formatNoteName(
          recommendedBaseRange.highMidi,
        )} after ${consecutiveFree} tension-free sessions.`,
      );
    }
    if (nextTier > currentTier) {
      parts.push(`Pitch tolerance tightened to ±${Math.round(nextToleranceCents)}¢.`);
    }
    if (nextLevel > safeCurrentLevel) {
      parts.push(`Unlocked Drill Level ${nextLevel}.`);
    }
    if (parts.length === 0) {
      parts.push(
        `Maintaining Level ${nextLevel} up to ${formatNoteName(
          todayEffectiveRange.highMidi,
        )} (±${Math.round(nextToleranceCents)}¢).`,
      );
    }
    reasonSummary = parts.join(' ');
  }

  return Object.freeze({
    currentBaseRange: safeBaseRange,
    recommendedBaseRange,
    todayEffectiveRange,
    recommendedLevel: nextLevel,
    pitchToleranceCents: nextToleranceCents,
    toleranceTier: nextTier,
    topNoteNudgeSemitones,
    isSovtRecovery,
    consecutiveFeltFreeSessions: consecutiveFree,
    reasonSummary,
  });
}

/**
 * Generates deterministic ~10-second spoken coach intro (`<= 35 words`, zero LLM/network).
 */
export function generateSpokenCoachIntro(decision, comparison = null) {
  const safeDecision = decision ?? evaluateProgression();
  const level = safeDecision.recommendedLevel;
  const topNote = formatNoteName(safeDecision.todayEffectiveRange.highMidi);

  const rawPitchCurr =
    comparison &&
    typeof comparison.currentPitchErrorCents === 'number' &&
    Number.isFinite(comparison.currentPitchErrorCents)
      ? Math.round(comparison.currentPitchErrorCents)
      : null;
  const rawPitchBase =
    comparison &&
    typeof comparison.baselinePitchErrorCents === 'number' &&
    Number.isFinite(comparison.baselinePitchErrorCents)
      ? Math.round(comparison.baselinePitchErrorCents)
      : null;
  const pitchDelta =
    comparison &&
    typeof comparison.pitchErrorDeltaCents === 'number' &&
    Number.isFinite(comparison.pitchErrorDeltaCents)
      ? comparison.pitchErrorDeltaCents
      : null;

  const rawStabCurr =
    comparison &&
    typeof comparison.currentStabilityPercent === 'number' &&
    Number.isFinite(comparison.currentStabilityPercent)
      ? Math.round(comparison.currentStabilityPercent)
      : null;
  const rawStabBase =
    comparison &&
    typeof comparison.baselineStabilityPercent === 'number' &&
    Number.isFinite(comparison.baselineStabilityPercent)
      ? Math.round(comparison.baselineStabilityPercent)
      : null;
  const stabDelta =
    comparison &&
    typeof comparison.stabilityDeltaPercent === 'number' &&
    Number.isFinite(comparison.stabilityDeltaPercent)
      ? comparison.stabilityDeltaPercent
      : null;

  const rangeDelta = comparison?.cleanTopDeltaSemitones ?? null;

  if (safeDecision.isSovtRecovery) {
    if (
      comparison?.hasBaselineComparison === true &&
      rawPitchBase !== null &&
      rawPitchCurr !== null &&
      pitchDelta !== null &&
      pitchDelta <= -1.0
    ) {
      return `Easy recovery day at level ${level}, topping out at ${topNote}. Over 30 days your pitch tightened from ${rawPitchBase} to ${rawPitchCurr} cents. Stay relaxed on SOVT airflow.`;
    }
    return `Welcome back. Today is an easy SOVT recovery session at level ${level}, topping gently at ${topNote}. Breathe low, keep your throat effortless, and stay tension free.`;
  }

  if (comparison?.hasBaselineComparison === true) {
    if (rawPitchBase !== null && rawPitchCurr !== null && pitchDelta !== null && pitchDelta <= -1.0) {
      return `Welcome back to level ${level}, aiming up to ${topNote}. Your 30-day pitch error tightened from ${rawPitchBase} to ${rawPitchCurr} cents. Eyes on the road, sing clean.`;
    }
    if (rawStabBase !== null && rawStabCurr !== null && stabDelta !== null && stabDelta >= 1.0) {
      return `Welcome back to level ${level}, aiming up to ${topNote}. Your 30-day hold stability climbed from ${rawStabBase}% to ${rawStabCurr}%. Eyes on the road, stay steady.`;
    }
    if (typeof rangeDelta === 'number' && rangeDelta > 0) {
      return `Welcome back to level ${level}, aiming up to ${topNote}. Your clean range grew by ${rangeDelta} semitones over 30 days. Eyes on the road, breathe low.`;
    }
    if (rawStabCurr !== null) {
      return `Welcome back to level ${level}, topping out at ${topNote} with ${rawStabCurr}% hold stability. Keep your eyes on the road and breathe easy.`;
    }
    return `Welcome back to level ${level}, topping out at ${topNote}. Keep your eyes on the road, breathe low, and stay free of tension.`;
  }

  if (comparison?.hasBenchmarks === true && rawStabCurr !== null) {
    return `Welcome back to level ${level}, topping out at ${topNote}. Your latest hold stability is ${rawStabCurr}%. Eyes on the road, keep every vowel relaxed.`;
  }

  return `Welcome to VoiceCoach level ${level}, building your fundamentals up to ${topNote}. Keep your eyes on the road, breathe low, and stay free of tension.`;
}

export function sanitizeThemeModeKey(raw) {
  if (typeof raw !== 'string') return 'dark';
  const normalized = raw.trim().toLowerCase();
  return normalized === 'light' ? 'light' : 'dark';
}

export function sanitizeClipRelativePath(raw) {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (trimmed.length === 0 || trimmed.length > MAX_CLIP_PATH_CHARS) return null;
  if (trimmed.startsWith('/') || trimmed.startsWith('\\')) return null;
  for (let i = 0; i < trimmed.length; i += 1) {
    const code = trimmed.charCodeAt(i);
    if (code <= 0x1f || code === 0x7f || trimmed[i] === '\\' || trimmed[i] === ':') {
      return null;
    }
  }
  const segments = trimmed.split('/');
  for (const seg of segments) {
    if (seg.length === 0 || seg === '.' || seg === '..') {
      return null;
    }
  }
  return trimmed;
}

function sanitizeNullableRange(lowMidi, highMidi) {
  if (lowMidi === null || lowMidi === undefined || highMidi === null || highMidi === undefined) {
    return null;
  }
  if (
    !Number.isInteger(lowMidi) ||
    !Number.isInteger(highMidi) ||
    lowMidi < MIN_SUPPORTED_MIDI ||
    lowMidi > MAX_SUPPORTED_MIDI ||
    highMidi < MIN_SUPPORTED_MIDI ||
    highMidi > MAX_SUPPORTED_MIDI ||
    highMidi - lowMidi < MIN_SPAN_SEMITONES
  ) {
    return null;
  }
  return sanitizeVocalRange(lowMidi, highMidi);
}

function voiceFeelToWireEnum(feel) {
  const parsed = parseVoiceFeel(feel);
  if (parsed === VOICE_FEEL.FELT_FREE) return 'FELT_FREE';
  if (parsed === VOICE_FEEL.SLIGHT_TENSION) return 'SLIGHT_TENSION';
  if (parsed === VOICE_FEEL.TIRED) return 'TIRED';
  return null;
}

/**
 * Serializes a sanitized `VoiceCoachBackupV2` JSON string compatible with Android `VoiceCoachBackupCodec`.
 * Never throws on dirty, non-finite, inverted, or out-of-range fields.
 */
export function encodeBackup(backup = {}) {
  const src = backup && typeof backup === 'object' ? backup : {};
  const safeRange = sanitizeNullableRange(src.calibratedLowMidi ?? null, src.calibratedHighMidi ?? null);
  const rawLevel =
    typeof src.currentLevel === 'number' && Number.isFinite(src.currentLevel)
      ? Math.trunc(src.currentLevel)
      : MIN_LEVEL;
  const rawTolerance =
    typeof src.pitchToleranceCents === 'number' && Number.isFinite(src.pitchToleranceCents)
      ? clampNumber(src.pitchToleranceCents, 10.0, 50.0)
      : TOLERANCE_TIER_1_CENTS;
  const exportedAtEpochMs =
    typeof src.exportedAtEpochMs === 'number' && Number.isFinite(src.exportedAtEpochMs)
      ? Math.max(0, Math.trunc(src.exportedAtEpochMs))
      : 0;

  const dailySessions = (Array.isArray(src.dailySessions) ? src.dailySessions : [])
    .slice(0, MAX_DAILY_SESSIONS)
    .map((s, idx) => {
      const item = s && typeof s === 'object' ? s : {};
      const id =
        typeof item.id === 'string' && item.id.trim().length > 0
          ? item.id.trim()
          : `session_${idx + 1}`;
      const ts =
        typeof item.timestampEpochMs === 'number' && Number.isFinite(item.timestampEpochMs)
          ? Math.max(0, Math.trunc(item.timestampEpochMs))
          : 0;
      const lvl =
        typeof item.level === 'number' && Number.isFinite(item.level)
          ? clampNumber(Math.trunc(item.level), MIN_LEVEL, MAX_LEVEL)
          : MIN_LEVEL;
      const safeSessionRange = sanitizeVocalRange(item.effectiveLowMidi, item.effectiveHighMidi);
      return {
        id,
        timestampEpochMs: ts,
        level: lvl,
        effectiveLowMidi: safeSessionRange.lowMidi,
        effectiveHighMidi: safeSessionRange.highMidi,
        completed: item.completed !== false,
        voiceFeel: voiceFeelToWireEnum(item.voiceFeel),
        wasSovtRecovery: item.wasSovtRecovery === true,
      };
    });

  const benchmarks = (Array.isArray(src.benchmarks) ? src.benchmarks : [])
    .slice(0, MAX_BENCHMARKS)
    .map((b, idx) => {
      const item = b && typeof b === 'object' ? b : {};
      const id =
        typeof item.id === 'string' && item.id.trim().length > 0
          ? item.id.trim()
          : `benchmark_${idx + 1}`;
      const ts =
        typeof item.timestampEpochMs === 'number' && Number.isFinite(item.timestampEpochMs)
          ? Math.max(0, Math.trunc(item.timestampEpochMs))
          : 0;
      const avgPitchErrorCents =
        typeof item.avgPitchErrorCents === 'number' && Number.isFinite(item.avgPitchErrorCents)
          ? Math.max(0.0, item.avgPitchErrorCents)
          : 0.0;
      const holdStabilityPercent =
        typeof item.holdStabilityPercent === 'number' && Number.isFinite(item.holdStabilityPercent)
          ? clampNumber(item.holdStabilityPercent, 0.0, 100.0)
          : 0.0;
      const onsetScoopCents =
        typeof item.onsetScoopCents === 'number' && Number.isFinite(item.onsetScoopCents)
          ? Math.max(0.0, item.onsetScoopCents)
          : 0.0;
      const flatDriftCents =
        typeof item.flatDriftCents === 'number' && Number.isFinite(item.flatDriftCents)
          ? Math.max(0.0, item.flatDriftCents)
          : 0.0;
      const cleanLowMidi =
        Number.isInteger(item.cleanLowMidi) && item.cleanLowMidi >= MIN_MIDI && item.cleanLowMidi <= MAX_MIDI
          ? item.cleanLowMidi
          : null;
      const cleanTopMidi =
        Number.isInteger(item.cleanTopMidi) && item.cleanTopMidi >= MIN_MIDI && item.cleanTopMidi <= MAX_MIDI
          ? item.cleanTopMidi
          : null;
      const strainedAtMidi =
        Number.isInteger(item.strainedAtMidi) && item.strainedAtMidi >= MIN_MIDI && item.strainedAtMidi <= MAX_MIDI
          ? item.strainedAtMidi
          : null;
      const clipPitchTrace = (Array.isArray(item.clipPitchTrace) ? item.clipPitchTrace : [])
        .slice(0, MAX_CLIP_TRACE_FRAMES)
        .filter(
          (f) =>
            f &&
            typeof f === 'object' &&
            typeof f.frequencyHz === 'number' &&
            Number.isFinite(f.frequencyHz) &&
            typeof f.centsError === 'number' &&
            Number.isFinite(f.centsError) &&
            typeof f.confidence === 'number' &&
            Number.isFinite(f.confidence) &&
            typeof f.rmsDb === 'number' &&
            Number.isFinite(f.rmsDb),
        )
        .map((f) => ({
          isVoiced: f.isVoiced === true,
          frequencyHz: Math.max(0.0, f.frequencyHz),
          nearestMidi:
            Number.isInteger(f.nearestMidi) && f.nearestMidi >= MIN_MIDI && f.nearestMidi <= MAX_MIDI
              ? f.nearestMidi
              : null,
          noteName: typeof f.noteName === 'string' ? f.noteName : '--',
          centsError: f.centsError,
          confidence: clampNumber(f.confidence, 0.0, 1.0),
          rmsDb: clampNumber(f.rmsDb, MIN_RMS_DB, MAX_RMS_DB),
        }));

      return {
        id,
        timestampEpochMs: ts,
        avgPitchErrorCents,
        holdStabilityPercent,
        onsetScoopCents,
        hasOnsetScoop: item.hasOnsetScoop === true,
        flatDriftCents,
        hasFlatDrift: item.hasFlatDrift === true,
        cleanLowMidi,
        cleanTopMidi,
        strainedAtMidi,
        clipRelativePath: sanitizeClipRelativePath(item.clipRelativePath ?? null),
        clipPitchTrace,
      };
    });

  return JSON.stringify({
    schemaVersion: CURRENT_SCHEMA_VERSION,
    exportedAtEpochMs,
    themeModeKey: sanitizeThemeModeKey(src.themeModeKey),
    keepScreenOn: src.keepScreenOn === true,
    calibratedLowMidi: safeRange ? safeRange.lowMidi : null,
    calibratedHighMidi: safeRange ? safeRange.highMidi : null,
    currentLevel: clampNumber(rawLevel, MIN_LEVEL, MAX_LEVEL),
    pitchToleranceCents: rawTolerance,
    dailySessions,
    benchmarks,
  });
}

function isPlainObject(val) {
  return val !== null && typeof val === 'object' && !Array.isArray(val);
}

function readStrictInt(obj, key) {
  if (!Object.prototype.hasOwnProperty.call(obj, key)) return null;
  const val = obj[key];
  return typeof val === 'number' && Number.isInteger(val) ? val : null;
}

function readOptionalInt(obj, key, defaultVal) {
  const val = obj[key];
  if (val === undefined || val === null) return defaultVal;
  return typeof val === 'number' && Number.isInteger(val) ? val : null;
}

function readNullableInt(obj, key) {
  const val = obj[key];
  if (val === undefined || val === null) return { value: null, invalidType: false };
  if (typeof val === 'number' && Number.isInteger(val)) {
    return { value: val, invalidType: false };
  }
  return { value: null, invalidType: true };
}

function readStrictNonNegLong(obj, key) {
  if (!Object.prototype.hasOwnProperty.call(obj, key)) return null;
  const val = obj[key];
  return typeof val === 'number' && Number.isSafeInteger(val) && val >= 0 ? val : null;
}

function readOptionalNonNegLong(obj, key, defaultVal) {
  const val = obj[key];
  if (val === undefined || val === null) return defaultVal;
  return typeof val === 'number' && Number.isSafeInteger(val) && val >= 0 ? val : null;
}

function readOptionalBoolean(obj, key, defaultVal) {
  const val = obj[key];
  if (val === undefined || val === null) return defaultVal;
  return typeof val === 'boolean' ? val : null;
}

function readRequiredFiniteNumber(obj, key) {
  if (!Object.prototype.hasOwnProperty.call(obj, key)) return null;
  const val = obj[key];
  return typeof val === 'number' && Number.isFinite(val) ? val : null;
}

function readOptionalFiniteNumber(obj, key, defaultVal) {
  const val = obj[key];
  if (val === undefined || val === null) return defaultVal;
  return typeof val === 'number' && Number.isFinite(val) ? val : null;
}

function readOptionalString(obj, key) {
  const val = obj[key];
  if (val === undefined || val === null) return '';
  return typeof val === 'string' ? val : null;
}

function readRequiredNonBlankString(obj, key) {
  const val = obj[key];
  return typeof val === 'string' && val.trim().length > 0 ? val : null;
}

function readOptionalNullableString(obj, key) {
  const val = obj[key];
  if (val === undefined || val === null) return { value: null, invalidType: false };
  if (typeof val === 'string') return { value: val, invalidType: false };
  return { value: null, invalidType: true };
}

function parsePitchTrace(rawTrace) {
  if (rawTrace === undefined || rawTrace === null) return [];
  if (!Array.isArray(rawTrace) || rawTrace.length > MAX_CLIP_TRACE_FRAMES) return null;
  const out = [];
  for (const item of rawTrace) {
    if (!isPlainObject(item)) return null;
    const isVoiced = readOptionalBoolean(item, 'isVoiced', false);
    if (isVoiced === null) return null;
    const freq = readRequiredFiniteNumber(item, 'frequencyHz');
    if (freq === null) return null;
    const midiRes = readNullableInt(item, 'nearestMidi');
    if (midiRes.invalidType) return null;
    const noteName = readOptionalString(item, 'noteName');
    if (noteName === null) return null;
    const centsError = readRequiredFiniteNumber(item, 'centsError');
    if (centsError === null) return null;
    const confidence = readRequiredFiniteNumber(item, 'confidence');
    if (confidence === null) return null;
    const rmsDb = readRequiredFiniteNumber(item, 'rmsDb');
    if (rmsDb === null) return null;

    out.push({
      isVoiced,
      frequencyHz: Math.max(0.0, freq),
      nearestMidi:
        midiRes.value !== null && midiRes.value >= MIN_MIDI && midiRes.value <= MAX_MIDI
          ? midiRes.value
          : null,
      noteName,
      centsError,
      confidence: clampNumber(confidence, 0.0, 1.0),
      rmsDb: clampNumber(rmsDb, MIN_RMS_DB, MAX_RMS_DB),
    });
  }
  return out;
}

function parseDailySessions(rawSessions, isLegacyV1) {
  if (rawSessions === undefined || rawSessions === null) return [];
  if (!Array.isArray(rawSessions) || rawSessions.length > MAX_DAILY_SESSIONS) return null;
  const result = [];
  for (const item of rawSessions) {
    if (!isPlainObject(item)) return null;
    const id = readRequiredNonBlankString(item, 'id');
    if (id === null) return null;
    const ts = readStrictNonNegLong(item, 'timestampEpochMs');
    if (ts === null) return null;
    const rawLevel = readOptionalInt(item, 'level', MIN_LEVEL);
    if (rawLevel === null) return null;
    const level = clampNumber(rawLevel, MIN_LEVEL, MAX_LEVEL);

    let rawEffLow = readNullableInt(item, 'effectiveLowMidi');
    if (rawEffLow.value === null && !rawEffLow.invalidType && isLegacyV1) {
      rawEffLow = readNullableInt(item, 'lowMidi');
    }
    let rawEffHigh = readNullableInt(item, 'effectiveHighMidi');
    if (rawEffHigh.value === null && !rawEffHigh.invalidType && isLegacyV1) {
      rawEffHigh = readNullableInt(item, 'highMidi');
    }
    if (rawEffLow.invalidType || rawEffHigh.invalidType) return null;

    const safeRange = sanitizeVocalRange(
      rawEffLow.value ?? DEFAULT_LOW_MIDI,
      rawEffHigh.value ?? DEFAULT_HIGH_MIDI,
    );
    const completed = readOptionalBoolean(item, 'completed', true);
    if (completed === null) return null;

    const feelRaw =
      item.voiceFeel !== undefined ? item.voiceFeel : isLegacyV1 ? item.feel : undefined;
    let voiceFeel = null;
    if (feelRaw !== undefined && feelRaw !== null) {
      if (typeof feelRaw !== 'string') return null;
      voiceFeel = parseVoiceFeel(feelRaw);
    }

    const wasSovtRecovery = readOptionalBoolean(item, 'wasSovtRecovery', false);
    if (wasSovtRecovery === null) return null;

    result.push({
      id,
      timestampEpochMs: ts,
      level,
      effectiveLowMidi: safeRange.lowMidi,
      effectiveHighMidi: safeRange.highMidi,
      completed,
      voiceFeel,
      wasSovtRecovery,
    });
  }
  return result;
}

function parseBenchmarks(rawBenchmarks, isLegacyV1) {
  if (rawBenchmarks === undefined || rawBenchmarks === null) return [];
  if (!Array.isArray(rawBenchmarks) || rawBenchmarks.length > MAX_BENCHMARKS) return null;
  const result = [];
  for (const item of rawBenchmarks) {
    if (!isPlainObject(item)) return null;
    const id = readRequiredNonBlankString(item, 'id');
    if (id === null) return null;
    const ts = readStrictNonNegLong(item, 'timestampEpochMs');
    if (ts === null) return null;

    const rawAvgErr = readRequiredFiniteNumber(item, 'avgPitchErrorCents');
    if (rawAvgErr === null) return null;
    const rawStability = readRequiredFiniteNumber(item, 'holdStabilityPercent');
    if (rawStability === null) return null;

    const rawScoop = isLegacyV1
      ? readOptionalFiniteNumber(item, 'onsetScoopCents', 0.0)
      : readRequiredFiniteNumber(item, 'onsetScoopCents');
    if (rawScoop === null) return null;
    const hasOnsetScoop = readOptionalBoolean(item, 'hasOnsetScoop', false);
    if (hasOnsetScoop === null) return null;

    const rawDrift = isLegacyV1
      ? readOptionalFiniteNumber(item, 'flatDriftCents', 0.0)
      : readRequiredFiniteNumber(item, 'flatDriftCents');
    if (rawDrift === null) return null;
    const hasFlatDrift = readOptionalBoolean(item, 'hasFlatDrift', false);
    if (hasFlatDrift === null) return null;

    const rawLow = readNullableInt(item, 'cleanLowMidi');
    let rawTop = readNullableInt(item, 'cleanTopMidi');
    if (rawTop.value === null && !rawTop.invalidType && isLegacyV1) {
      rawTop = readNullableInt(item, 'topMidi');
    }
    const rawStrain = readNullableInt(item, 'strainedAtMidi');
    if (rawLow.invalidType || rawTop.invalidType || rawStrain.invalidType) return null;

    const clipPath = readOptionalNullableString(item, 'clipRelativePath');
    if (clipPath.invalidType) return null;

    const trace = parsePitchTrace(item.clipPitchTrace);
    if (trace === null) return null;

    result.push({
      id,
      timestampEpochMs: ts,
      avgPitchErrorCents: Math.max(0.0, rawAvgErr),
      holdStabilityPercent: clampNumber(rawStability, 0.0, 100.0),
      onsetScoopCents: Math.max(0.0, rawScoop),
      hasOnsetScoop,
      flatDriftCents: Math.max(0.0, rawDrift),
      hasFlatDrift,
      cleanLowMidi:
        rawLow.value !== null && rawLow.value >= MIN_MIDI && rawLow.value <= MAX_MIDI
          ? rawLow.value
          : null,
      cleanTopMidi:
        rawTop.value !== null && rawTop.value >= MIN_MIDI && rawTop.value <= MAX_MIDI
          ? rawTop.value
          : null,
      strainedAtMidi:
        rawStrain.value !== null && rawStrain.value >= MIN_MIDI && rawStrain.value <= MAX_MIDI
          ? rawStrain.value
          : null,
      clipRelativePath: sanitizeClipRelativePath(clipPath.value),
      clipPitchTrace: trace,
    });
  }
  return result;
}

function decodeV2(root) {
  const exportedAt = readStrictNonNegLong(root, 'exportedAtEpochMs');
  if (exportedAt === null) {
    return { ok: false, reason: 'Invalid exportedAtEpochMs' };
  }
  const rawTheme = readOptionalNullableString(root, 'themeModeKey');
  if (rawTheme.invalidType) {
    return { ok: false, reason: 'Invalid themeModeKey' };
  }
  const keepScreenOn = readOptionalBoolean(root, 'keepScreenOn', false);
  if (keepScreenOn === null) {
    return { ok: false, reason: 'Invalid keepScreenOn' };
  }
  const rawLow = readNullableInt(root, 'calibratedLowMidi');
  const rawHigh = readNullableInt(root, 'calibratedHighMidi');
  if (rawLow.invalidType || rawHigh.invalidType) {
    return { ok: false, reason: 'Invalid calibrated range MIDI type' };
  }
  const safeRange = sanitizeNullableRange(rawLow.value, rawHigh.value);

  const rawLevel = readOptionalInt(root, 'currentLevel', MIN_LEVEL);
  if (rawLevel === null) {
    return { ok: false, reason: 'Invalid currentLevel' };
  }
  const rawTolerance = readOptionalFiniteNumber(root, 'pitchToleranceCents', TOLERANCE_TIER_1_CENTS);
  if (rawTolerance === null) {
    return { ok: false, reason: 'Invalid pitchToleranceCents' };
  }
  const dailySessions = parseDailySessions(root.dailySessions, false);
  if (dailySessions === null) {
    return { ok: false, reason: 'Invalid dailySessions' };
  }
  const benchmarks = parseBenchmarks(root.benchmarks, false);
  if (benchmarks === null) {
    return { ok: false, reason: 'Invalid benchmarks' };
  }

  return {
    ok: true,
    migratedFromVersion: null,
    backup: {
      schemaVersion: CURRENT_SCHEMA_VERSION,
      exportedAtEpochMs: exportedAt,
      themeModeKey: sanitizeThemeModeKey(rawTheme.value),
      keepScreenOn,
      calibratedLowMidi: safeRange ? safeRange.lowMidi : null,
      calibratedHighMidi: safeRange ? safeRange.highMidi : null,
      currentLevel: clampNumber(rawLevel, MIN_LEVEL, MAX_LEVEL),
      pitchToleranceCents: clampNumber(rawTolerance, 10.0, 50.0),
      dailySessions,
      benchmarks,
    },
  };
}

function decodeV1(root) {
  const exportedAt = readOptionalNonNegLong(root, 'exportedAtEpochMs', 0);
  if (exportedAt === null) {
    return { ok: false, reason: 'Invalid exportedAtEpochMs in v1 backup' };
  }
  const primaryTheme = readOptionalNullableString(root, 'themeModeKey');
  const rawTheme =
    primaryTheme.invalidType || primaryTheme.value !== null
      ? primaryTheme
      : readOptionalNullableString(root, 'theme');
  if (rawTheme.invalidType) {
    return { ok: false, reason: 'Invalid theme in v1 backup' };
  }
  const keepScreenOn = readOptionalBoolean(root, 'keepScreenOn', false);
  if (keepScreenOn === null) {
    return { ok: false, reason: 'Invalid keepScreenOn in v1 backup' };
  }
  let rawLow = readNullableInt(root, 'calibratedLowMidi');
  if (rawLow.value === null && !rawLow.invalidType) {
    rawLow = readNullableInt(root, 'rangeLow');
  }
  let rawHigh = readNullableInt(root, 'calibratedHighMidi');
  if (rawHigh.value === null && !rawHigh.invalidType) {
    rawHigh = readNullableInt(root, 'rangeHigh');
  }
  if (rawLow.invalidType || rawHigh.invalidType) {
    return { ok: false, reason: 'Invalid calibrated range in v1 backup' };
  }
  const safeRange = sanitizeNullableRange(rawLow.value, rawHigh.value);

  const rawLevel = readOptionalInt(root, 'currentLevel', MIN_LEVEL);
  if (rawLevel === null) {
    return { ok: false, reason: 'Invalid currentLevel in v1 backup' };
  }
  const rawTolerance = readOptionalFiniteNumber(root, 'pitchToleranceCents', TOLERANCE_TIER_1_CENTS);
  if (rawTolerance === null) {
    return { ok: false, reason: 'Invalid pitchToleranceCents in v1 backup' };
  }
  const dailySessions = parseDailySessions(root.dailySessions, true);
  if (dailySessions === null) {
    return { ok: false, reason: 'Invalid dailySessions in v1 backup' };
  }
  const benchmarks = parseBenchmarks(root.benchmarks, true);
  if (benchmarks === null) {
    return { ok: false, reason: 'Invalid benchmarks in v1 backup' };
  }

  return {
    ok: true,
    migratedFromVersion: 1,
    backup: {
      schemaVersion: CURRENT_SCHEMA_VERSION,
      exportedAtEpochMs: exportedAt,
      themeModeKey: sanitizeThemeModeKey(rawTheme.value),
      keepScreenOn,
      calibratedLowMidi: safeRange ? safeRange.lowMidi : null,
      calibratedHighMidi: safeRange ? safeRange.highMidi : null,
      currentLevel: clampNumber(rawLevel, MIN_LEVEL, MAX_LEVEL),
      pitchToleranceCents: clampNumber(rawTolerance, 10.0, 50.0),
      dailySessions,
      benchmarks,
    },
  };
}

/**
 * Parses and validates a `VoiceCoachBackupV2` (or migrates `V1`) strictly fail-closed.
 * Never throws on malformed, oversized, wrong-type, or future-version JSON payloads.
 * @param {unknown} rawJson
 * @returns {{ ok: true, backup: object, migratedFromVersion: number | null } | { ok: false, reason: string }}
 */
export function decodeBackup(rawJson) {
  if (typeof rawJson !== 'string' || rawJson.trim().length === 0) {
    return { ok: false, reason: 'Backup payload is empty' };
  }
  if (rawJson.length > MAX_BACKUP_CHARS) {
    return { ok: false, reason: 'Backup payload exceeds maximum allowed size' };
  }

  let parsed;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    return { ok: false, reason: 'Malformed JSON object' };
  }

  if (!isPlainObject(parsed)) {
    return { ok: false, reason: 'Malformed JSON object' };
  }

  const schemaVersion = readStrictInt(parsed, 'schemaVersion');
  if (schemaVersion === null) {
    return { ok: false, reason: 'Missing or invalid schemaVersion' };
  }
  if (schemaVersion < MIN_SUPPORTED_SCHEMA_VERSION || schemaVersion > CURRENT_SCHEMA_VERSION) {
    return { ok: false, reason: `Unsupported backup schemaVersion: ${schemaVersion}` };
  }

  if (schemaVersion === 1) return decodeV1(parsed);
  return decodeV2(parsed);
}
