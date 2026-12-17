import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

import { BenchmarkFlowGuard, MonotonicGeneration } from '../src/core/generation.mjs';
import {
  DEFAULT_VOCAL_RANGE,
  ROUND_TYPES,
  STEP_KINDS,
  VOICE_FEEL,
  adaptRangeForFeel,
  buildDailyRoutine,
  centsBetween,
  estimatePassaggioMidi,
  formatNoteName,
  hzToFractionalMidi,
  midiToHz,
  nearestNote,
  parseNoteName,
  parseVoiceFeel,
  sanitizeVocalRange,
} from '../src/core/music.mjs';
import {
  MIN_RMS_DB,
  analyzeScaleAccuracy,
  analyzeStrainGuard,
  analyzeSustainedHold,
  computeRmsDb,
  detectPitch,
} from '../src/core/pitch.mjs';
import {
  COMPARISON_WINDOWS,
  MAX_BACKUP_CHARS,
  MAX_SPOKEN_WORDS,
  TOLERANCE_TIER_1_CENTS,
  TOLERANCE_TIER_2_CENTS,
  TOLERANCE_TIER_3_CENTS,
  compareProgress,
  decodeBackup,
  encodeBackup,
  evaluateProgression,
  generateSpokenCoachIntro,
} from '../src/core/progress.mjs';

function synthSine(freqHz, sampleRateHz, durationSec, amplitude = 0.5, centsOffset = 0) {
  const actualHz = freqHz * Math.pow(2, centsOffset / 1200);
  const count = Math.round(sampleRateHz * durationSec);
  const buf = new Float32Array(count);
  for (let i = 0; i < count; i += 1) {
    const t = i / sampleRateHz;
    buf[i] = amplitude * Math.sin(2 * Math.PI * actualHz * t);
  }
  return buf;
}

test('MonotonicGeneration enforces positive tokens, rejects stale tokens, and wraps safely', () => {
  const gen = new MonotonicGeneration(-5);
  assert.equal(gen.current(), 0);
  assert.equal(gen.isCurrent(0), false);
  assert.equal(gen.isCurrent(-1), false);
  assert.equal(gen.isCurrent(Number.NaN), false);
  assert.equal(gen.isCurrent('1'), false);

  const t1 = gen.next();
  const t2 = gen.next();
  assert.equal(t1, 1);
  assert.equal(t2, 2);
  assert.equal(gen.isCurrent(t1), false);
  assert.equal(gen.isCurrent(t2), true);

  const maxGen = new MonotonicGeneration(Number.MAX_SAFE_INTEGER);
  assert.equal(maxGen.isCurrent(Number.MAX_SAFE_INTEGER), true);
  const wrapped = maxGen.next();
  assert.equal(wrapped, 1);
  assert.equal(maxGen.isCurrent(Number.MAX_SAFE_INTEGER), false);
  assert.equal(maxGen.isCurrent(1), true);
});

test('music math converts MIDI <-> Hz, cents, note names, and fails closed on invalid inputs', () => {
  assert.ok(Math.abs(midiToHz(69) - 440.0) < 1e-9);
  assert.ok(Math.abs(midiToHz(60) - 261.625565) < 1e-4);
  assert.equal(midiToHz(-1), 0.0);
  assert.equal(midiToHz(128), 0.0);
  assert.equal(midiToHz(Number.NaN), 0.0);
  assert.equal(midiToHz(Number.POSITIVE_INFINITY), 0.0);

  assert.ok(Math.abs(hzToFractionalMidi(440.0) - 69.0) < 1e-9);
  assert.equal(hzToFractionalMidi(0), null);
  assert.equal(hzToFractionalMidi(-220), null);
  assert.equal(hzToFractionalMidi(Number.NaN), null);

  assert.ok(Math.abs(centsBetween(440.0 * Math.pow(2, 1 / 12), 440.0) - 100.0) < 1e-6);
  assert.equal(centsBetween(0, 440), null);
  assert.equal(centsBetween(440, Number.NaN), null);

  assert.equal(formatNoteName(69), 'A4');
  assert.equal(formatNoteName(64), 'E4');
  assert.equal(formatNoteName(49), 'C#3');
  assert.equal(formatNoteName(0), 'C-1');
  assert.equal(formatNoteName(127), 'G9');
  assert.equal(formatNoteName(-1), '--');
  assert.equal(formatNoteName(128), '--');
  assert.equal(formatNoteName(60.5), '--');

  assert.equal(parseNoteName('E4'), 64);
  assert.equal(parseNoteName('c#3'), 49);
  assert.equal(parseNoteName('Bb2'), 46);
  assert.equal(parseNoteName('C-1'), 0);
  assert.equal(parseNoteName('G9'), 127);
  assert.equal(parseNoteName(null), null);
  assert.equal(parseNoteName(''), null);
  assert.equal(parseNoteName('H4'), null);
  assert.equal(parseNoteName('C10'), null);
  assert.equal(parseNoteName('G#9'), null);

  const match = nearestNote(329.6275569);
  assert.ok(match);
  assert.equal(match.midi, 64);
  assert.equal(match.noteName, 'E4');
  assert.ok(Math.abs(match.centsError) < 0.1);
});

test('sanitizeVocalRange, passaggio estimation, and SOVT safety trim enforce vocal bounds', () => {
  assert.equal(DEFAULT_VOCAL_RANGE.lowMidi, 45);
  assert.equal(DEFAULT_VOCAL_RANGE.highMidi, 64);
  assert.equal(DEFAULT_VOCAL_RANGE.passaggioMidi, 58);

  const custom = sanitizeVocalRange(43, 67); // G2..G4
  assert.equal(custom.lowMidi, 43);
  assert.equal(custom.highMidi, 67);
  assert.equal(custom.passaggioMidi, estimatePassaggioMidi(43, 67));

  // Inverted, narrow (< 5 st), and out-of-range inputs fail closed to DEFAULT
  assert.deepEqual(sanitizeVocalRange(67, 43), DEFAULT_VOCAL_RANGE);
  assert.deepEqual(sanitizeVocalRange(60, 62), DEFAULT_VOCAL_RANGE);
  assert.deepEqual(sanitizeVocalRange(10, 64), DEFAULT_VOCAL_RANGE);
  assert.deepEqual(sanitizeVocalRange(Number.NaN, 64), DEFAULT_VOCAL_RANGE);

  // Tension/tired trims 2 semitones; minimum 5-semitone span preserved
  assert.equal(parseVoiceFeel('SLIGHT_TENSION'), VOICE_FEEL.SLIGHT_TENSION);
  assert.equal(parseVoiceFeel('invalid'), null);
  const trimmed = adaptRangeForFeel(custom, VOICE_FEEL.SLIGHT_TENSION);
  assert.equal(trimmed.lowMidi, 43);
  assert.equal(trimmed.highMidi, 65); // 67 - 2
  const tight = sanitizeVocalRange(45, 50); // 5 semitones
  assert.equal(adaptRangeForFeel(tight, VOICE_FEEL.TIRED).highMidi, 50);
});

test('buildDailyRoutine produces deterministic 4-round 12-15m plan with Lv 3-5 Ear Checks and SOVT recovery', () => {
  const customRange = sanitizeVocalRange(43, 67); // G2..G4
  const lv2 = buildDailyRoutine({ range: customRange, level: 2, priorVoiceFeel: VOICE_FEEL.FELT_FREE });
  assert.equal(lv2.steps[0].round, ROUND_TYPES.INTRO);
  assert.equal(lv2.steps[0].durationMs, 10_000);
  assert.equal(lv2.hasEarChecks, false);
  assert.equal(lv2.isSovtRecoveryMode, false);
  assert.ok(lv2.totalDurationMs >= 720_000 && lv2.totalDurationMs <= 900_000);

  const lv3 = buildDailyRoutine({ range: customRange, level: 3, priorVoiceFeel: VOICE_FEEL.FELT_FREE });
  assert.equal(lv3.hasEarChecks, true);
  const earSteps = lv3.steps.filter((s) => s.kind === STEP_KINDS.EAR_CHECK);
  assert.ok(earSteps.length >= 1);
  assert.ok(earSteps.every((s) => s.notes.some((n) => n.isChime)));

  const recovery = buildDailyRoutine({ range: customRange, level: 4, priorVoiceFeel: VOICE_FEEL.TIRED });
  assert.equal(recovery.isSovtRecoveryMode, true);
  assert.equal(recovery.effectiveRange.highMidi, 65); // -2 semitones from G4 -> F4
  for (const step of recovery.steps) {
    for (const ev of step.notes) {
      if (ev.midiNote !== null) {
        assert.ok(ev.midiNote >= recovery.effectiveRange.lowMidi);
        assert.ok(ev.midiNote <= recovery.effectiveRange.highMidi);
      }
    }
  }
});

test('detectPitch (YIN) tracks real synthesized tones across E2..C6 and fails closed on invalid buffers', () => {
  const midis = [40, 45, 57, 64, 72, 84]; // E2, A2, A3, E4, C5, C6
  for (const midi of midis) {
    const hz = midiToHz(midi);
    const pcm = synthSine(hz, 44_100, 0.08, 0.45);
    const res = detectPitch(pcm, 44_100);
    assert.equal(res.isVoiced, true, `Expected voiced pitch for MIDI ${midi}`);
    assert.equal(res.nearestMidi, midi);
    assert.ok(Math.abs(res.centsError) < 3.0, `Expected <3c error, got ${res.centsError}`);
    assert.ok(res.confidence > 0.9);
  }

  // Int16Array input at 48kHz
  const float48 = synthSine(midiToHz(64), 48_000, 0.08, 0.5);
  const int16 = new Int16Array(float48.length);
  for (let i = 0; i < float48.length; i += 1) {
    int16[i] = Math.round(float48[i] * 32_767);
  }
  const intRes = detectPitch(int16, 48_000);
  assert.equal(intRes.isVoiced, true);
  assert.equal(intRes.nearestMidi, 64);

  // Fail-closed cases: silence, DC offset, below noise floor, NaN, Infinity, short, invalid rate
  assert.equal(detectPitch(new Float32Array(2048), 44_100).isVoiced, false);
  assert.equal(detectPitch(new Float32Array(2048).fill(0.45), 44_100).isVoiced, false);
  assert.equal(computeRmsDb(new Float32Array(2048).fill(0.45)), MIN_RMS_DB);
  assert.equal(detectPitch(synthSine(220, 44_100, 0.06, 0.0002), 44_100).isVoiced, false);

  const nanBuf = synthSine(220, 44_100, 0.06, 0.4);
  nanBuf[100] = Number.NaN;
  assert.equal(detectPitch(nanBuf, 44_100).isVoiced, false);

  const infBuf = synthSine(220, 44_100, 0.06, 0.4);
  infBuf[10] = Number.POSITIVE_INFINITY;
  assert.equal(detectPitch(infBuf, 44_100).isVoiced, false);

  assert.equal(detectPitch(new Float32Array(32), 44_100).isVoiced, false);
  assert.equal(detectPitch(synthSine(220, 44_100, 0.06, 0.4), 1000).isVoiced, false);
  assert.equal(detectPitch(null, 44_100).isVoiced, false);
});

test('ScaleAccuracy, SustainedHold, and StrainGuard analyzers detect scoop, drift, and dB spikes', () => {
  // Scale accuracy
  const scaleTargets = [45, 47, 49, 50, 52];
  const scaleFrames = scaleTargets.map((midi) => {
    const pcm = synthSine(midiToHz(midi), 44_100, 0.08, 0.4, 8); // +8 cents sharp
    return { targetMidi: midi, frame: detectPitch(pcm, 44_100) };
  });
  const scaleRes = analyzeScaleAccuracy(scaleFrames);
  assert.equal(scaleRes.isValid, true);
  assert.ok(Math.abs(scaleRes.avgAbsCentsError - 8.0) < 2.0);

  // Sustained hold with onset scoop (-45c) + late flat drift (-35c)
  const targetMidi = 57; // A3
  const baseHz = midiToHz(targetMidi);
  const holdFrames = [];
  for (let i = 0; i < 20; i += 1) {
    const cents = i < 3 ? -45 : i >= 14 ? -35 : 0;
    holdFrames.push(detectPitch(synthSine(baseHz, 44_100, 0.06, 0.4, cents), 44_100));
  }
  const holdRes = analyzeSustainedHold(targetMidi, holdFrames);
  assert.equal(holdRes.isValid, true);
  assert.equal(holdRes.hasOnsetScoop, true);
  assert.equal(holdRes.hasFlatDrift, true);
  assert.ok(holdRes.stabilityPercent > 40 && holdRes.stabilityPercent < 70);

  // Strain guard: ascending A3..E4 where E4 jumps +12 dB -> cleanTop D#4, strainedAt E4
  const strainFrames = [
    { midi: 57, amp: 0.12 }, // A3
    { midi: 59, amp: 0.13 }, // B3
    { midi: 61, amp: 0.14 }, // C#4
    { midi: 63, amp: 0.15 }, // D#4
    { midi: 64, amp: 0.72 }, // E4 (+14 dB jump)
  ].flatMap(({ midi, amp }) => {
    const f = detectPitch(synthSine(midiToHz(midi), 44_100, 0.08, amp), 44_100);
    return [
      { targetMidi: midi, frame: f },
      { targetMidi: midi, frame: f },
    ];
  });
  const strainRes = analyzeStrainGuard(strainFrames);
  assert.equal(strainRes.isValid, true);
  assert.equal(strainRes.cleanTopMidi, 63);
  assert.equal(strainRes.strainedAtMidi, 64);
});

test('ProgressComparisonEngine, ProgressionEngine, and SpokenCoachIntroGenerator behave deterministically', () => {
  const dayMs = 86_400_000;
  const baseEpochMs = 1_766_000_000_000;
  const nowMs = baseEpochMs + 100 * dayMs;

  const bDay0 = {
    id: 'b0',
    timestampEpochMs: baseEpochMs,
    avgPitchErrorCents: 32.0,
    holdStabilityPercent: 70.0,
    onsetScoopCents: 20.0,
    hasOnsetScoop: false,
    flatDriftCents: 10.0,
    hasFlatDrift: false,
    cleanLowMidi: 45,
    cleanTopMidi: 62,
    strainedAtMidi: 64,
  };
  const bDay69 = {
    id: 'b69',
    timestampEpochMs: baseEpochMs + 69 * dayMs,
    avgPitchErrorCents: 24.0,
    holdStabilityPercent: 81.0,
    onsetScoopCents: 10.0,
    hasOnsetScoop: false,
    flatDriftCents: 5.0,
    hasFlatDrift: false,
    cleanLowMidi: 45,
    cleanTopMidi: 64,
    strainedAtMidi: 65,
  };
  const bToday = {
    id: 'btoday',
    timestampEpochMs: nowMs,
    avgPitchErrorCents: 14.0,
    holdStabilityPercent: 90.0,
    onsetScoopCents: 5.0,
    hasOnsetScoop: false,
    flatDriftCents: 3.0,
    hasFlatDrift: false,
    cleanLowMidi: 45,
    cleanTopMidi: 66,
    strainedAtMidi: 67,
  };

  const utcTodayStart = Math.floor(nowMs / dayMs) * dayMs + 3600_000;
  const sessions = [
    { id: 's1', timestampEpochMs: utcTodayStart - 2 * dayMs, level: 1, effectiveLowMidi: 45, effectiveHighMidi: 64, completed: true, voiceFeel: VOICE_FEEL.FELT_FREE },
    { id: 's2', timestampEpochMs: utcTodayStart - 1 * dayMs, level: 2, effectiveLowMidi: 45, effectiveHighMidi: 64, completed: true, voiceFeel: VOICE_FEEL.FELT_FREE },
    { id: 's3', timestampEpochMs: utcTodayStart, level: 2, effectiveLowMidi: 45, effectiveHighMidi: 64, completed: true, voiceFeel: VOICE_FEEL.FELT_FREE },
  ];

  const snap30 = compareProgress({
    nowEpochMs: nowMs,
    window: COMPARISON_WINDOWS.DAYS_30,
    benchmarks: [bToday, bDay0, bDay69],
    sessions,
  });
  assert.equal(snap30.hasBaselineComparison, true);
  assert.equal(snap30.baselineBenchmarkTimestampMs, bDay69.timestampEpochMs);
  assert.equal(snap30.pitchErrorDeltaCents, -10.0);
  assert.equal(snap30.stabilityDeltaPercent, 9.0);
  assert.equal(snap30.cleanTopDeltaSemitones, 2);
  assert.equal(snap30.currentStreakDays, 3);
  assert.equal(snap30.freeVoiceSessionRatePercent, 100.0);

  const snapAll = compareProgress({
    nowEpochMs: nowMs,
    window: COMPARISON_WINDOWS.ALL_TIME,
    benchmarks: [bDay0, bDay69, bToday],
    sessions,
  });
  assert.equal(snapAll.baselineBenchmarkTimestampMs, bDay0.timestampEpochMs);

  // Progression rules: Tier 1 -> Tier 2 -> Tier 3, +1 semitone nudge after 3 consecutive felt_free, SOVT recovery override
  const decision = evaluateProgression({
    baseRange: sanitizeVocalRange(45, 64),
    currentLevel: 1,
    currentToleranceCents: TOLERANCE_TIER_1_CENTS,
    sessions,
    benchmarks: [
      { ...bDay69, avgPitchErrorCents: 18.0, holdStabilityPercent: 83.0 },
      { ...bToday, avgPitchErrorCents: 11.0, holdStabilityPercent: 90.0 },
    ],
  });
  assert.equal(decision.toleranceTier, 2);
  assert.equal(decision.pitchToleranceCents, TOLERANCE_TIER_2_CENTS);
  assert.equal(decision.recommendedLevel, 2);
  assert.equal(decision.topNoteNudgeSemitones, 1);
  assert.equal(decision.recommendedBaseRange.highMidi, 65);
  assert.equal(decision.isSovtRecovery, false);

  const tier3 = evaluateProgression({
    baseRange: sanitizeVocalRange(45, 64),
    currentLevel: 3,
    currentToleranceCents: TOLERANCE_TIER_2_CENTS,
    sessions,
    benchmarks: [
      { ...bDay69, avgPitchErrorCents: 11.0, holdStabilityPercent: 89.0 },
      { ...bToday, avgPitchErrorCents: 10.0, holdStabilityPercent: 91.0 },
    ],
  });
  assert.equal(tier3.pitchToleranceCents, TOLERANCE_TIER_3_CENTS);

  const recovery = evaluateProgression({
    baseRange: sanitizeVocalRange(45, 64),
    currentLevel: 2,
    currentToleranceCents: TOLERANCE_TIER_1_CENTS,
    sessions: [
      ...sessions,
      { id: 's4', timestampEpochMs: utcTodayStart + 5000, level: 2, effectiveLowMidi: 45, effectiveHighMidi: 64, completed: true, voiceFeel: VOICE_FEEL.SLIGHT_TENSION },
    ],
    benchmarks: [bDay69, bToday],
  });
  assert.equal(recovery.isSovtRecovery, true);
  assert.equal(recovery.todayEffectiveRange.highMidi, 62); // -2 semitones
  assert.equal(recovery.topNoteNudgeSemitones, 0);

  const intro = generateSpokenCoachIntro(decision, snap30);
  const words = intro.trim().split(/\s+/);
  assert.ok(words.length > 5 && words.length <= MAX_SPOKEN_WORDS);
});

test('VoiceCoachBackupV2 round-trips Android schema, migrates V1, and fails closed on invalid JSON', () => {
  const backup = {
    schemaVersion: 2,
    exportedAtEpochMs: 1_766_500_000_000,
    themeModeKey: 'light',
    keepScreenOn: true,
    calibratedLowMidi: 43,
    calibratedHighMidi: 67,
    currentLevel: 4,
    pitchToleranceCents: 20.0,
    dailySessions: [
      {
        id: 's1',
        timestampEpochMs: 1_766_400_000_000,
        level: 4,
        effectiveLowMidi: 43,
        effectiveHighMidi: 67,
        completed: true,
        voiceFeel: 'felt_free',
        wasSovtRecovery: false,
      },
    ],
    benchmarks: [
      {
        id: 'b1',
        timestampEpochMs: 1_766_450_000_000,
        avgPitchErrorCents: 14.5,
        holdStabilityPercent: 91.2,
        onsetScoopCents: 8.0,
        hasOnsetScoop: false,
        flatDriftCents: 5.0,
        hasFlatDrift: false,
        cleanLowMidi: 43,
        cleanTopMidi: 66,
        strainedAtMidi: 67,
        clipRelativePath: 'voice_clips/clip_1766450000000.m4a',
        clipPitchTrace: [
          {
            isVoiced: true,
            frequencyHz: 220.0,
            nearestMidi: 57,
            noteName: 'A3',
            centsError: 0.0,
            confidence: 0.96,
            rmsDb: -18.0,
          },
        ],
      },
    ],
  };

  const encoded = encodeBackup(backup);
  const rawObj = JSON.parse(encoded);
  assert.equal(rawObj.dailySessions[0].voiceFeel, 'FELT_FREE'); // Matches Android kotlinx.serialization enum wire format

  const decoded = decodeBackup(encoded);
  assert.equal(decoded.ok, true);
  assert.equal(decoded.migratedFromVersion, null);
  assert.deepEqual(decoded.backup, backup);

  // V1 legacy migration
  const v1 = JSON.stringify({
    schemaVersion: 1,
    theme: 'light',
    rangeLow: 45,
    rangeHigh: 65,
    currentLevel: 2,
    dailySessions: [
      { id: 'ls1', timestampEpochMs: 1_700_000_000_000, level: 2, lowMidi: 45, highMidi: 65, completed: true, feel: 'slight_tension' },
    ],
    benchmarks: [
      { id: 'lb1', timestampEpochMs: 1_700_050_000_000, avgPitchErrorCents: 23.0, holdStabilityPercent: 82.0, topMidi: 64 },
    ],
  });
  const migrated = decodeBackup(v1);
  assert.equal(migrated.ok, true);
  assert.equal(migrated.migratedFromVersion, 1);
  assert.equal(migrated.backup.themeModeKey, 'light');
  assert.equal(migrated.backup.calibratedLowMidi, 45);
  assert.equal(migrated.backup.calibratedHighMidi, 65);
  assert.equal(migrated.backup.dailySessions[0].voiceFeel, VOICE_FEEL.SLIGHT_TENSION);
  assert.equal(migrated.backup.benchmarks[0].cleanTopMidi, 64);

  // Fail-closed invalid inputs
  for (const invalid of [
    null,
    '',
    '   ',
    '{not-json',
    '[]',
    JSON.stringify({ exportedAtEpochMs: 1000 }),
    JSON.stringify({ schemaVersion: '2', exportedAtEpochMs: 1000 }),
    JSON.stringify({ schemaVersion: 0, exportedAtEpochMs: 1000 }),
    JSON.stringify({ schemaVersion: 99, exportedAtEpochMs: 1000 }),
    JSON.stringify({ schemaVersion: 2, exportedAtEpochMs: -1 }),
    JSON.stringify({ schemaVersion: 2, exportedAtEpochMs: 1000, dailySessions: 'bad' }),
  ]) {
    assert.equal(decodeBackup(invalid).ok, false);
  }
  assert.equal(decodeBackup('{' + ' '.repeat(MAX_BACKUP_CHARS + 10) + '}').ok, false);

  // Unsafe clipRelativePath stripped + dirty encode sanitizes safely
  const dirtyEncoded = encodeBackup({
    schemaVersion: 99,
    exportedAtEpochMs: -50,
    themeModeKey: 'neon',
    calibratedLowMidi: 80,
    calibratedHighMidi: 40,
    pitchToleranceCents: Number.NaN,
    benchmarks: [
      {
        id: '',
        timestampEpochMs: -10,
        avgPitchErrorCents: Number.NaN,
        holdStabilityPercent: 200,
        clipRelativePath: '../../etc/passwd',
      },
    ],
  });
  const dirtyDecoded = decodeBackup(dirtyEncoded);
  assert.equal(dirtyDecoded.ok, true);
  assert.equal(dirtyDecoded.backup.schemaVersion, 2);
  assert.equal(dirtyDecoded.backup.themeModeKey, 'dark');
  assert.equal(dirtyDecoded.backup.calibratedLowMidi, null);
  assert.equal(dirtyDecoded.backup.benchmarks[0].clipRelativePath, null);
});

test('web/src/core modules contain zero DOM, network, storage, or Node-specific imports', async () => {
  const coreDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../src/core');
  const files = (await fs.readdir(coreDir)).filter((f) => f.endsWith('.mjs')).sort();
  assert.deepEqual(files, ['generation.mjs', 'music.mjs', 'pitch.mjs', 'progress.mjs']);

  const forbidden = /\b(window\.|document\.|localStorage\b|sessionStorage\b|navigator\.|fetch\s*\(|XMLHttpRequest\b|WebSocket\b)|['"]node:/;
  for (const file of files) {
    const src = await fs.readFile(path.join(coreDir, file), 'utf8');
    assert.equal(forbidden.test(src), false, `Forbidden browser/Node reference found in ${file}`);
  }
});

test('BenchmarkFlowGuard blocks stale Start #1 rejection from clobbering Cancel -> Start #2 session', async () => {
  const flow = new BenchmarkFlowGuard();

  // Regression 1: Calibration Start #1 (pending getUserMedia) -> Cancel -> Start #2 -> #1 settles false
  const cal1 = flow.beginCalibration();
  assert.equal(flow.calibrationPhase, 'CAPTURING_LOW');
  flow.invalidate(); // Cancel
  assert.equal(flow.calibrationPhase, 'IDLE');
  const cal2 = flow.beginCalibration();
  assert.equal(flow.calibrationPhase, 'CAPTURING_LOW');

  // Stale Start #1 fails/cancels asynchronously
  const staleRes1 = flow.resolveMicStart(cal1, false);
  assert.equal(staleRes1.accepted, false);
  assert.equal(flow.calibrationPhase, 'CAPTURING_LOW'); // Start #2 stays active!

  // Start #2 succeeds cleanly
  const activeRes2 = flow.resolveMicStart(cal2, true);
  assert.equal(activeRes2.accepted, true);
  assert.equal(activeRes2.ok, true);
  assert.equal(flow.calibrationPhase, 'CAPTURING_LOW');

  // Regression 2: Weekly Benchmark Start #1 -> Cancel -> Start #2 -> #1 settles false
  flow.invalidate();
  const week1 = flow.beginWeeklyBenchmark();
  assert.equal(flow.weeklyStage, 'STAGE_1');
  flow.invalidate();
  assert.equal(flow.weeklyStage, 'IDLE');
  const week2 = flow.beginWeeklyBenchmark();
  assert.equal(flow.weeklyStage, 'STAGE_1');

  const staleWeek1 = flow.resolveMicStart(week1, false);
  assert.equal(staleWeek1.accepted, false);
  assert.equal(flow.weeklyStage, 'STAGE_1');

  // Regression 3: Cross-mode StartCalibration #1 -> StartWeeklyBenchmark #2 -> Cal #1 settles false
  flow.invalidate();
  const calPending = flow.beginCalibration();
  const weekActive = flow.beginWeeklyBenchmark();
  assert.equal(flow.resolveMicStart(calPending, false).accepted, false);
  assert.equal(flow.weeklyStage, 'STAGE_1');
  assert.equal(flow.calibrationPhase, 'IDLE');
  assert.equal(flow.resolveMicStart(weekActive, true).ok, true);

  // Completion invalidates pending mic tokens while preserving COMPLETED
  const completedToken = flow.completeWeeklyBenchmark();
  assert.equal(flow.weeklyStage, 'COMPLETED');
  assert.equal(flow.resolveMicStart(weekActive, false).accepted, false);
  assert.equal(flow.isCurrent(completedToken), true);

  // Current token failing mic permission resets cleanly to IDLE
  const deniedCal = flow.beginCalibration();
  const deniedRes = flow.resolveMicStart(deniedCal, false);
  assert.equal(deniedRes.accepted, true);
  assert.equal(deniedRes.ok, false);
  assert.equal(flow.calibrationPhase, 'IDLE');
});
