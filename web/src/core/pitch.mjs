/**
 * Pure deterministic YIN pitch detector, RMS dB Strain Guard, and vocal stability analyzers.
 *
 * Pure ES module — zero DOM, network, or storage dependencies.
 * Mirrors `:core` (`YinPitchDetector`, `ScaleAccuracyAnalyzer`, `SustainedHoldAnalyzer`, `StrainGuardAnalyzer`).
 */
import {
  MAX_MIDI,
  MIN_MIDI,
  centsBetween,
  formatNoteName,
  midiToHz,
  nearestNote,
} from './music.mjs';

export const DEFAULT_SAMPLE_RATE_HZ = 44_100;
export const MIN_SAMPLE_RATE_HZ = 8_000;
export const MAX_SAMPLE_RATE_HZ = 192_000;

export const DEFAULT_MIN_FREQUENCY_HZ = 70.0;
export const DEFAULT_MAX_FREQUENCY_HZ = 1_200.0;
export const DEFAULT_YIN_THRESHOLD = 0.15;
export const DEFAULT_NOISE_FLOOR_RMS_DB = -55.0;

export const MIN_RMS_DB = -120.0;
export const MAX_RMS_DB = 0.0;

export const DEFAULT_HOLD_TOLERANCE_CENTS = 25.0;
export const DEFAULT_SCOOP_THRESHOLD_CENTS = 25.0;
export const DEFAULT_DRIFT_THRESHOLD_CENTS = 20.0;
export const DEFAULT_STRAIN_TOLERANCE_CENTS = 35.0;
export const DEFAULT_MAX_CLEAN_DB_JUMP = 8.0;

const SHORT_SCALE = 32_768.0;
const MIN_SAMPLES_FLOOR = 64;
const MIN_WINDOW_SECONDS = 0.010;
const MIN_FRAMES_FOR_TREND = 6;
const MIN_ON_PITCH_RATIO = 0.5;

function clampNumber(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

/**
 * Returns an unvoiced pitch frame with fail-closed finite RMS dB.
 * @param {number} [rmsDb=-120]
 */
export function unvoicedFrame(rmsDb = MIN_RMS_DB) {
  const safeRms =
    typeof rmsDb === 'number' && Number.isFinite(rmsDb)
      ? clampNumber(rmsDb, MIN_RMS_DB, MAX_RMS_DB)
      : MIN_RMS_DB;
  return Object.freeze({
    isVoiced: false,
    frequencyHz: 0.0,
    nearestMidi: null,
    noteName: '--',
    centsError: 0.0,
    confidence: 0.0,
    rmsDb: safeRms,
  });
}

function toNormalizedSamples(samples) {
  if (!samples || typeof samples.length !== 'number' || samples.length <= 0) {
    return null;
  }
  const len = samples.length;
  const isInt16 = typeof Int16Array !== 'undefined' && samples instanceof Int16Array;
  const out = new Float64Array(len);
  for (let i = 0; i < len; i += 1) {
    const raw = samples[i];
    if (typeof raw !== 'number' || !Number.isFinite(raw)) {
      return null;
    }
    out[i] = isInt16 ? raw / SHORT_SCALE : raw;
  }
  return out;
}

/**
 * Computes mean-centered AC RMS level in dBFS (`[-120, 0]`).
 * Fails closed to `-120.0` on invalid, empty, NaN/Infinity, or DC-only signals.
 * @param {ArrayLike<number>} samples
 * @returns {number}
 */
export function computeRmsDb(samples) {
  const normalized = toNormalizedSamples(samples);
  if (!normalized) return MIN_RMS_DB;

  let sum = 0.0;
  for (let i = 0; i < normalized.length; i += 1) {
    sum += normalized[i];
  }
  const mean = sum / normalized.length;
  let sumSq = 0.0;
  for (let i = 0; i < normalized.length; i += 1) {
    const centered = normalized[i] - mean;
    sumSq += centered * centered;
  }
  const rms = Math.sqrt(sumSq / normalized.length);
  if (!Number.isFinite(rms) || rms <= 1e-6) {
    return MIN_RMS_DB;
  }
  return clampNumber(20.0 * Math.log10(rms), MIN_RMS_DB, MAX_RMS_DB);
}

/**
 * Pure YIN pitch detector (difference function + CMND + absolute threshold + parabolic interpolation).
 * Strictly fail-closed on silence, DC offset, below-noise-floor RMS, NaN/Infinity, short buffers,
 * or invalid sample rates without throwing.
 *
 * @param {Float32Array | Float64Array | Int16Array | number[]} samples
 * @param {number} [sampleRateHz=44100]
 * @param {object} [options]
 * @param {number} [options.minFrequencyHz=70]
 * @param {number} [options.maxFrequencyHz=1200]
 * @param {number} [options.threshold=0.15]
 * @param {number} [options.noiseFloorRmsDb=-55]
 */
export function detectPitch(
  samples,
  sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
  {
    minFrequencyHz = DEFAULT_MIN_FREQUENCY_HZ,
    maxFrequencyHz = DEFAULT_MAX_FREQUENCY_HZ,
    threshold = DEFAULT_YIN_THRESHOLD,
    noiseFloorRmsDb = DEFAULT_NOISE_FLOOR_RMS_DB,
  } = {},
) {
  if (
    typeof sampleRateHz !== 'number' ||
    !Number.isFinite(sampleRateHz) ||
    sampleRateHz < MIN_SAMPLE_RATE_HZ ||
    sampleRateHz > MAX_SAMPLE_RATE_HZ
  ) {
    return unvoicedFrame();
  }

  const normalized = toNormalizedSamples(samples);
  if (!normalized) {
    return unvoicedFrame();
  }

  const safeMinFreq =
    typeof minFrequencyHz === 'number' && Number.isFinite(minFrequencyHz) && minFrequencyHz > 10.0
      ? clampNumber(minFrequencyHz, 20.0, 500.0)
      : DEFAULT_MIN_FREQUENCY_HZ;

  const safeMaxFreq =
    typeof maxFrequencyHz === 'number' && Number.isFinite(maxFrequencyHz) && maxFrequencyHz > safeMinFreq
      ? clampNumber(maxFrequencyHz, safeMinFreq + 10.0, 4_000.0)
      : DEFAULT_MAX_FREQUENCY_HZ;

  const safeThreshold =
    typeof threshold === 'number' && Number.isFinite(threshold)
      ? clampNumber(threshold, 0.01, 0.99)
      : DEFAULT_YIN_THRESHOLD;

  const safeNoiseFloor =
    typeof noiseFloorRmsDb === 'number' && Number.isFinite(noiseFloorRmsDb)
      ? clampNumber(noiseFloorRmsDb, MIN_RMS_DB, -5.0)
      : DEFAULT_NOISE_FLOOR_RMS_DB;

  const minSamplesForWindow = Math.max(
    MIN_SAMPLES_FLOOR,
    Math.round(sampleRateHz * MIN_WINDOW_SECONDS),
  );
  if (normalized.length < minSamplesForWindow) {
    return unvoicedFrame();
  }

  const minPeriod = Math.max(2, Math.floor(sampleRateHz / safeMaxFreq));
  const maxPeriod = Math.ceil(sampleRateHz / safeMinFreq);
  const halfWindow = Math.floor(normalized.length / 2);
  const tauMax = Math.min(maxPeriod, halfWindow - 1);
  if (tauMax < minPeriod + 2) {
    return unvoicedFrame();
  }

  // Mean-centered AC RMS so constant DC bias fails closed as unvoiced silence (-120 dB).
  let sum = 0.0;
  for (let i = 0; i < normalized.length; i += 1) {
    sum += normalized[i];
  }
  const mean = sum / normalized.length;
  let sumSq = 0.0;
  for (let i = 0; i < normalized.length; i += 1) {
    const centered = normalized[i] - mean;
    sumSq += centered * centered;
  }
  const rms = Math.sqrt(sumSq / normalized.length);
  if (!Number.isFinite(rms) || rms <= 1e-6) {
    return unvoicedFrame();
  }
  const rmsDb = clampNumber(20.0 * Math.log10(rms), MIN_RMS_DB, MAX_RMS_DB);
  if (rmsDb < safeNoiseFloor) {
    return unvoicedFrame(rmsDb);
  }

  // Step 1 & 2: Difference function + Cumulative Mean Normalized Difference (CMND).
  const cmnd = new Float64Array(tauMax + 1);
  cmnd[0] = 1.0;
  let runningSum = 0.0;
  for (let tau = 1; tau <= tauMax; tau += 1) {
    let diffSum = 0.0;
    for (let j = 0; j < halfWindow; j += 1) {
      const delta = normalized[j] - normalized[j + tau];
      diffSum += delta * delta;
    }
    runningSum += diffSum;
    cmnd[tau] = runningSum <= 0.0 ? 1.0 : (diffSum * tau) / runningSum;
  }

  // Step 3: First valley below absolute threshold within [minPeriod, tauMax - 1].
  let tauEstimate = -1;
  let tau = minPeriod;
  while (tau < tauMax) {
    if (cmnd[tau] < safeThreshold) {
      while (tau + 1 < tauMax && cmnd[tau + 1] < cmnd[tau]) {
        tau += 1;
      }
      tauEstimate = tau;
      break;
    }
    tau += 1;
  }
  if (tauEstimate < minPeriod || tauEstimate >= tauMax) {
    return unvoicedFrame(rmsDb);
  }

  const confidence = clampNumber(1.0 - cmnd[tauEstimate], 0.0, 1.0);

  // Step 4: Parabolic interpolation around cmnd[tauEstimate].
  const s0 = cmnd[tauEstimate - 1];
  const s1 = cmnd[tauEstimate];
  const s2 = cmnd[tauEstimate + 1];
  const denominator = 2.0 * (s0 - 2.0 * s1 + s2);
  const shift =
    denominator > 1e-12 ? clampNumber((s0 - s2) / denominator, -0.5, 0.5) : 0.0;
  const betterTau = tauEstimate + shift;
  if (!Number.isFinite(betterTau) || betterTau <= 0.0) {
    return unvoicedFrame(rmsDb);
  }

  const frequencyHz = sampleRateHz / betterTau;
  if (!Number.isFinite(frequencyHz) || frequencyHz < safeMinFreq || frequencyHz > safeMaxFreq) {
    return unvoicedFrame(rmsDb);
  }

  const nearest = nearestNote(frequencyHz);
  if (!nearest) {
    return unvoicedFrame(rmsDb);
  }

  return Object.freeze({
    isVoiced: true,
    frequencyHz,
    nearestMidi: nearest.midi,
    noteName: nearest.noteName,
    centsError: nearest.centsError,
    confidence,
    rmsDb,
  });
}

/**
 * Evaluates pitch accuracy across the 5-tone scale stage of the Weekly Benchmark Check.
 * @param {Array<{ targetMidi: number, frame: ReturnType<typeof detectPitch> }>} frames
 */
export function analyzeScaleAccuracy(frames) {
  if (!Array.isArray(frames) || frames.length === 0) {
    return Object.freeze({
      avgAbsCentsError: 0.0,
      voicedFrameCount: 0,
      totalFrameCount: 0,
      perNoteBreakdown: Object.freeze([]),
      isValid: false,
    });
  }

  const perNoteErrors = new Map();
  let totalAbsError = 0.0;
  let voicedCount = 0;

  for (const entry of frames) {
    if (!entry || typeof entry !== 'object') continue;
    const { targetMidi, frame } = entry;
    if (!Number.isInteger(targetMidi) || targetMidi < MIN_MIDI || targetMidi > MAX_MIDI) continue;
    if (
      !frame ||
      !frame.isVoiced ||
      typeof frame.frequencyHz !== 'number' ||
      !Number.isFinite(frame.frequencyHz) ||
      frame.frequencyHz <= 0.0
    ) {
      continue;
    }

    const targetHz = midiToHz(targetMidi);
    const signedCents = centsBetween(frame.frequencyHz, targetHz);
    if (signedCents === null) continue;

    voicedCount += 1;
    totalAbsError += Math.abs(signedCents);
    let bucket = perNoteErrors.get(targetMidi);
    if (!bucket) {
      bucket = [];
      perNoteErrors.set(targetMidi, bucket);
    }
    bucket.push(signedCents);
  }

  if (voicedCount === 0) {
    return Object.freeze({
      avgAbsCentsError: 0.0,
      voicedFrameCount: 0,
      totalFrameCount: frames.length,
      perNoteBreakdown: Object.freeze([]),
      isValid: false,
    });
  }

  const breakdown = [];
  for (const [midi, errors] of perNoteErrors.entries()) {
    const count = errors.length;
    let absSum = 0.0;
    let signedSum = 0.0;
    for (const c of errors) {
      absSum += Math.abs(c);
      signedSum += c;
    }
    breakdown.push(
      Object.freeze({
        targetMidi: midi,
        noteName: formatNoteName(midi),
        avgAbsCentsError: absSum / count,
        signedMeanCentsError: signedSum / count,
        voicedFrameCount: count,
      }),
    );
  }

  return Object.freeze({
    avgAbsCentsError: totalAbsError / voicedCount,
    voicedFrameCount: voicedCount,
    totalFrameCount: frames.length,
    perNoteBreakdown: Object.freeze(breakdown),
    isValid: true,
  });
}

function invalidHoldResult(targetMidi, totalCount) {
  return Object.freeze({
    targetMidi,
    targetNoteName: formatNoteName(targetMidi),
    stabilityPercent: 0.0,
    onsetScoopCents: 0.0,
    hasOnsetScoop: false,
    flatDriftCents: 0.0,
    hasFlatDrift: false,
    voicedFrameCount: 0,
    totalFrameCount: totalCount,
    isValid: false,
  });
}

function averageSlice(arr, start, end) {
  let sum = 0.0;
  const count = Math.max(1, end - start);
  for (let i = start; i < end; i += 1) {
    sum += arr[i];
  }
  return sum / count;
}

/**
 * Evaluates a sustained note hold for pitch stability %, onset scoop, and late flat drift.
 * @param {number} targetMidi
 * @param {Array<ReturnType<typeof detectPitch>>} frames
 * @param {object} [options]
 */
export function analyzeSustainedHold(
  targetMidi,
  frames,
  {
    toleranceCents = DEFAULT_HOLD_TOLERANCE_CENTS,
    scoopThresholdCents = DEFAULT_SCOOP_THRESHOLD_CENTS,
    driftThresholdCents = DEFAULT_DRIFT_THRESHOLD_CENTS,
  } = {},
) {
  if (!Number.isInteger(targetMidi) || targetMidi < MIN_MIDI || targetMidi > MAX_MIDI || !Array.isArray(frames) || frames.length === 0) {
    return invalidHoldResult(targetMidi, Array.isArray(frames) ? frames.length : 0);
  }

  const safeTolerance =
    typeof toleranceCents === 'number' && Number.isFinite(toleranceCents) && toleranceCents > 0.0
      ? clampNumber(toleranceCents, 1.0, 200.0)
      : DEFAULT_HOLD_TOLERANCE_CENTS;
  const safeScoop =
    typeof scoopThresholdCents === 'number' && Number.isFinite(scoopThresholdCents) && scoopThresholdCents > 0.0
      ? clampNumber(scoopThresholdCents, 5.0, 200.0)
      : DEFAULT_SCOOP_THRESHOLD_CENTS;
  const safeDrift =
    typeof driftThresholdCents === 'number' && Number.isFinite(driftThresholdCents) && driftThresholdCents > 0.0
      ? clampNumber(driftThresholdCents, 5.0, 200.0)
      : DEFAULT_DRIFT_THRESHOLD_CENTS;

  const targetHz = midiToHz(targetMidi);
  const voicedCents = [];
  let onPitchCount = 0;

  for (const frame of frames) {
    if (
      !frame ||
      !frame.isVoiced ||
      typeof frame.frequencyHz !== 'number' ||
      !Number.isFinite(frame.frequencyHz) ||
      frame.frequencyHz <= 0.0
    ) {
      continue;
    }
    const cents = centsBetween(frame.frequencyHz, targetHz);
    if (cents === null) continue;
    voicedCents.push(cents);
    if (Math.abs(cents) <= safeTolerance) {
      onPitchCount += 1;
    }
  }

  const voicedCount = voicedCents.length;
  if (voicedCount === 0) {
    return invalidHoldResult(targetMidi, frames.length);
  }

  const stabilityPercent = clampNumber((onPitchCount / voicedCount) * 100.0, 0.0, 100.0);
  if (voicedCount < MIN_FRAMES_FOR_TREND) {
    return Object.freeze({
      targetMidi,
      targetNoteName: formatNoteName(targetMidi),
      stabilityPercent,
      onsetScoopCents: 0.0,
      hasOnsetScoop: false,
      flatDriftCents: 0.0,
      hasFlatDrift: false,
      voicedFrameCount: voicedCount,
      totalFrameCount: frames.length,
      isValid: true,
    });
  }

  const onsetEnd = clampNumber(Math.round(voicedCount * 0.15), 2, Math.floor(voicedCount / 3));
  const bodyStart = clampNumber(Math.round(voicedCount * 0.20), onsetEnd, voicedCount - 2);
  const bodyEnd = clampNumber(Math.round(voicedCount * 0.70), bodyStart + 1, voicedCount);
  const onsetMean = averageSlice(voicedCents, 0, onsetEnd);
  const settledBodyMean = averageSlice(voicedCents, bodyStart, bodyEnd);
  const onsetScoopCents = Math.max(0.0, settledBodyMean - onsetMean);
  const hasOnsetScoop = onsetScoopCents >= safeScoop && onsetMean < -10.0;

  const earlyMidEnd = clampNumber(Math.round(voicedCount * 0.60), bodyStart + 1, voicedCount - 1);
  const lateStart = clampNumber(Math.round(voicedCount * 0.70), earlyMidEnd, voicedCount - 1);
  const earlyMidMean = averageSlice(voicedCents, bodyStart, earlyMidEnd);
  const lateMean = averageSlice(voicedCents, lateStart, voicedCount);
  const flatDriftCents = Math.max(0.0, earlyMidMean - lateMean);
  const hasFlatDrift = flatDriftCents >= safeDrift;

  return Object.freeze({
    targetMidi,
    targetNoteName: formatNoteName(targetMidi),
    stabilityPercent,
    onsetScoopCents,
    hasOnsetScoop,
    flatDriftCents,
    hasFlatDrift,
    voicedFrameCount: voicedCount,
    totalFrameCount: frames.length,
    isValid: true,
  });
}

function medianValue(values) {
  if (!values || values.length === 0) return MIN_RMS_DB;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2.0;
}

function invalidStrainResult() {
  return Object.freeze({
    baselineDb: MIN_RMS_DB,
    cleanTopMidi: null,
    cleanTopNoteName: '--',
    strainedAtMidi: null,
    strainedAtNoteName: null,
    noteReports: Object.freeze([]),
    isValid: false,
  });
}

/**
 * Evaluates ascending scale frames for the highest on-pitch note sung comfortably without a
 * sharp RMS dB jump (`rmsDb - baselineDb > maxCleanDbJump`) indicating vocal pushing/strain.
 * @param {Array<{ targetMidi: number, frame: ReturnType<typeof detectPitch> }>} frames
 * @param {object} [options]
 */
export function analyzeStrainGuard(
  frames,
  {
    toleranceCents = DEFAULT_STRAIN_TOLERANCE_CENTS,
    maxCleanDbJump = DEFAULT_MAX_CLEAN_DB_JUMP,
  } = {},
) {
  if (!Array.isArray(frames) || frames.length === 0) {
    return invalidStrainResult();
  }

  const safeTolerance =
    typeof toleranceCents === 'number' && Number.isFinite(toleranceCents) && toleranceCents > 0.0
      ? clampNumber(toleranceCents, 1.0, 200.0)
      : DEFAULT_STRAIN_TOLERANCE_CENTS;
  const safeMaxJumpDb =
    typeof maxCleanDbJump === 'number' && Number.isFinite(maxCleanDbJump) && maxCleanDbJump > 0.0
      ? clampNumber(maxCleanDbJump, 1.0, 40.0)
      : DEFAULT_MAX_CLEAN_DB_JUMP;

  const grouped = new Map();
  for (const entry of frames) {
    if (!entry || typeof entry !== 'object') continue;
    const { targetMidi, frame } = entry;
    if (!Number.isInteger(targetMidi) || targetMidi < MIN_MIDI || targetMidi > MAX_MIDI) continue;
    if (
      !frame ||
      !frame.isVoiced ||
      typeof frame.frequencyHz !== 'number' ||
      !Number.isFinite(frame.frequencyHz) ||
      frame.frequencyHz <= 0.0 ||
      typeof frame.rmsDb !== 'number' ||
      !Number.isFinite(frame.rmsDb)
    ) {
      continue;
    }
    let list = grouped.get(targetMidi);
    if (!list) {
      list = [];
      grouped.set(targetMidi, list);
    }
    list.push(frame);
  }

  if (grouped.size === 0) {
    return invalidStrainResult();
  }

  const sortedMidis = [...grouped.keys()].sort((a, b) => a - b);
  const sortedNotes = sortedMidis.map((midi) => {
    const noteFrames = grouped.get(midi);
    const targetHz = midiToHz(midi);
    let onPitchCount = 0;
    const rmsValues = [];
    for (const f of noteFrames) {
      const cents = centsBetween(f.frequencyHz, targetHz);
      if (cents !== null && Math.abs(cents) <= safeTolerance) {
        onPitchCount += 1;
      }
      rmsValues.push(f.rmsDb);
    }
    const onPitchRatio = onPitchCount / noteFrames.length;
    return {
      midi,
      rmsDb: medianValue(rmsValues),
      onPitchRatio,
      isOnPitch: onPitchRatio >= MIN_ON_PITCH_RATIO,
    };
  });

  const onPitchNotes = sortedNotes.filter((n) => n.isOnPitch);
  const baselinePoolSource = onPitchNotes.length > 0 ? onPitchNotes : sortedNotes;
  const baselineCount = Math.max(1, Math.floor(baselinePoolSource.length / 2));
  const baselineDb = medianValue(baselinePoolSource.slice(0, baselineCount).map((n) => n.rmsDb));

  let cleanTopMidi = null;
  let strainedAtMidi = null;
  let hitStrainCeiling = false;
  const reports = [];

  for (const note of sortedNotes) {
    const deltaDb = note.rmsDb - baselineDb;
    const isStrained = deltaDb > safeMaxJumpDb;
    if (isStrained) {
      if (strainedAtMidi === null) {
        strainedAtMidi = note.midi;
      }
      hitStrainCeiling = true;
    } else if (!hitStrainCeiling && note.isOnPitch) {
      cleanTopMidi = note.midi;
    }

    reports.push(
      Object.freeze({
        targetMidi: note.midi,
        noteName: formatNoteName(note.midi),
        rmsDb: note.rmsDb,
        deltaFromBaselineDb: deltaDb,
        onPitchRatio: note.onPitchRatio,
        isOnPitch: note.isOnPitch,
        isStrained,
      }),
    );
  }

  return Object.freeze({
    baselineDb,
    cleanTopMidi,
    cleanTopNoteName: cleanTopMidi !== null ? formatNoteName(cleanTopMidi) : '--',
    strainedAtMidi,
    strainedAtNoteName: strainedAtMidi !== null ? formatNoteName(strainedAtMidi) : null,
    noteReports: Object.freeze(reports),
    isValid: cleanTopMidi !== null,
  });
}
