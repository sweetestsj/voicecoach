import { BenchmarkFlowGuard, MonotonicGeneration } from './src/core/generation.mjs';
import {
  DEFAULT_LOW_MIDI,
  DEFAULT_HIGH_MIDI,
  DEFAULT_VOCAL_RANGE,
  MIN_LEVEL,
  ROUND_TYPES,
  STEP_KINDS,
  VOICE_FEEL,
  buildDailyRoutine,
  centsBetween,
  formatNoteName,
  midiToHz,
  parseVoiceFeel,
  sanitizeVocalRange,
  voiceFeelLabel,
} from './src/core/music.mjs';
import {
  DEFAULT_NOISE_FLOOR_RMS_DB,
  analyzeScaleAccuracy,
  analyzeStrainGuard,
  analyzeSustainedHold,
  detectPitch,
} from './src/core/pitch.mjs';
import {
  COMPARISON_WINDOWS,
  TOLERANCE_TIER_1_CENTS,
  compareProgress,
  decodeBackup,
  encodeBackup,
  evaluateProgression,
  generateSpokenCoachIntro,
  sanitizeThemeModeKey,
} from './src/core/progress.mjs';

const STORAGE_KEY_V2 = 'voicecoach.backup.v2';
const LEGACY_THEME_KEY = 'voicecoach.theme';
const MAX_RIBBON_TRACE = 120;
const MAX_CLIP_TRACE = 600;
const MAX_STAGE_FRAMES = 2000;
const PIANO_HARMONICS = [1.0, 0.36, 0.16, 0.07, 0.03];
const PIANO_DECAY_RATES = [1.15, 2.2, 3.6, 5.2, 7.0];
const CHIME_HARMONICS = [1.0, 0.42, 0.14];
const CHIME_DECAY_RATES = [2.4, 4.2, 6.5];

const dom = {
  themeToggleBtn: document.getElementById('theme-toggle-btn'),
  headerLevelPill: document.getElementById('header-level-pill'),
  headerMotionPill: document.getElementById('header-motion-pill'),
  headerRangeSub: document.getElementById('header-range-sub'),
  tabButtons: Array.from(document.querySelectorAll('.tab-btn')),
  panels: {
    drive: document.getElementById('panel-drive'),
    benchmark: document.getElementById('panel-benchmark'),
    progress: document.getElementById('panel-progress'),
  },

  // Drive Mode
  driveRoundLabel: document.getElementById('drive-round-label'),
  driveRecoveryBadge: document.getElementById('drive-recovery-badge'),
  driveTargetEyebrow: document.getElementById('drive-target-eyebrow'),
  driveTargetNote: document.getElementById('drive-target-note'),
  driveCueSubtitle: document.getElementById('drive-cue-subtitle'),
  driveSyllableChip: document.getElementById('drive-syllable-chip'),
  driveBpmChip: document.getElementById('drive-bpm-chip'),
  driveProgressBlock: document.getElementById('drive-progress-block'),
  driveProgressTrack: document.querySelector('#drive-progress-block .progress-track'),
  driveProgressFill: document.getElementById('drive-progress-fill'),
  driveStepCounter: document.getElementById('drive-step-counter'),
  driveTimeRemaining: document.getElementById('drive-time-remaining'),
  driveControlsIdle: document.getElementById('drive-controls-idle'),
  driveControlsActive: document.getElementById('drive-controls-active'),
  driveStartBtn: document.getElementById('drive-start-btn'),
  drivePlayPauseBtn: document.getElementById('drive-play-pause-btn'),
  drivePrevBtn: document.getElementById('drive-prev-btn'),
  driveNextBtn: document.getElementById('drive-next-btn'),
  driveEndBtn: document.getElementById('drive-end-btn'),
  driveCheckinCard: document.getElementById('drive-checkin-card'),
  driveFeelButtons: Array.from(document.querySelectorAll('#drive-checkin-card [data-feel]')),
  driveFeedbackBanner: document.getElementById('drive-feedback-banner'),
  keepScreenToggle: document.getElementById('keep-screen-toggle'),

  // Benchmark Mode
  benchMicBadge: document.getElementById('bench-mic-badge'),
  benchModeButtons: Array.from(document.querySelectorAll('[data-bench-mode]')),
  benchSubCalibration: document.getElementById('bench-sub-calibration'),
  benchSubWeekly: document.getElementById('bench-sub-weekly'),
  benchLiveNote: document.getElementById('bench-live-note'),
  benchLiveCents: document.getElementById('bench-live-cents'),
  benchLiveHz: document.getElementById('bench-live-hz'),
  benchLiveDb: document.getElementById('bench-live-db'),
  pitchRibbonCanvas: document.getElementById('pitch-ribbon'),
  benchErrorBanner: document.getElementById('bench-error-banner'),
  benchStatusBanner: document.getElementById('bench-status-banner'),
  calLowVal: document.getElementById('cal-low-val'),
  calPassVal: document.getElementById('cal-pass-val'),
  calHighVal: document.getElementById('cal-high-val'),
  calStartBtn: document.getElementById('cal-start-btn'),
  calLockLowBtn: document.getElementById('cal-lock-low-btn'),
  calLockHighBtn: document.getElementById('cal-lock-high-btn'),
  calCancelBtn: document.getElementById('cal-cancel-btn'),
  weeklyStageDesc: document.getElementById('weekly-stage-desc'),
  weeklyActiveBox: document.getElementById('weekly-active-box'),
  weeklyIdleActions: document.getElementById('weekly-idle-actions'),
  weeklyStageBadge: document.getElementById('weekly-stage-badge'),
  weeklyPromptCounter: document.getElementById('weekly-prompt-counter'),
  weeklyInstruction: document.getElementById('weekly-instruction'),
  weeklyStepBtn: document.getElementById('weekly-step-btn'),
  weeklyCancelBtn: document.getElementById('weekly-cancel-btn'),
  weeklyStartBtn: document.getElementById('weekly-start-btn'),
  weeklySummaryBox: document.getElementById('weekly-summary-box'),
  sumPitchErr: document.getElementById('sum-pitch-err'),
  sumHoldStab: document.getElementById('sum-hold-stab'),
  sumCleanTop: document.getElementById('sum-clean-top'),
  sumOnsetDrift: document.getElementById('sum-onset-drift'),

  // Progress Mode
  progSessionsPill: document.getElementById('prog-sessions-pill'),
  progWindowButtons: Array.from(document.querySelectorAll('[data-window]')),
  progPitchVal: document.getElementById('prog-pitch-val'),
  progPitchDelta: document.getElementById('prog-pitch-delta'),
  progStabVal: document.getElementById('prog-stab-val'),
  progStabDelta: document.getElementById('prog-stab-delta'),
  progRangeVal: document.getElementById('prog-range-val'),
  progRangeDelta: document.getElementById('prog-range-delta'),
  progFreeVal: document.getElementById('prog-free-val'),
  progStreakDelta: document.getElementById('prog-streak-delta'),
  progTierBadge: document.getElementById('prog-tier-badge'),
  progReasonText: document.getElementById('prog-reason-text'),
  progStreakFreeChip: document.getElementById('prog-streak-free-chip'),
  progModeChip: document.getElementById('prog-mode-chip'),
  progIntroPreview: document.getElementById('prog-intro-preview'),
  backupExportBtn: document.getElementById('backup-export-btn'),
  backupImportInput: document.getElementById('backup-import-input'),
  backupStatusBanner: document.getElementById('backup-status-banner'),
  resetDataBtn: document.getElementById('reset-data-btn'),
  resetConfirmGroup: document.getElementById('reset-confirm-group'),
  resetConfirmBtn: document.getElementById('reset-confirm-btn'),
  resetCancelBtn: document.getElementById('reset-cancel-btn'),
  apkStatusBadge: document.getElementById('apk-status-badge'),
  apkStatusDesc: document.getElementById('apk-status-desc'),
  apkDownloadLink: document.getElementById('apk-download-link'),
  apkRefreshBtn: document.getElementById('apk-refresh-btn'),
  apkBuildHint: document.getElementById('apk-build-hint'),
};

const apkStatusGen = new MonotonicGeneration(0);
const backupImportGen = new MonotonicGeneration(0);
const driveSessionGen = new MonotonicGeneration(0);
const driveStepGen = new MonotonicGeneration(0);
const micGen = new MonotonicGeneration(0);
const wakeLockGen = new MonotonicGeneration(0);

const reducedMotionQuery =
  typeof window.matchMedia === 'function'
    ? window.matchMedia('(prefers-reduced-motion: reduce)')
    : null;

const appState = {
  activeTab: 'drive',
  reducedMotion: Boolean(reducedMotionQuery && reducedMotionQuery.matches),
  progressWindow: COMPARISON_WINDOWS.DAYS_30,
  store: loadInitialStore(),
  progression: null,
  comparison: null,
  spokenIntro: '',
  drive: {
    status: 'IDLE', // IDLE | ACTIVE | PAUSED | COMPLETED
    plan: null,
    stepIndex: 0,
    activeNoteText: null,
    sessionToken: 0,
    stepTimers: [],
    audioCtx: null,
    activeGains: new Set(),
    wakeLockSentinel: null,
  },
  bench: {
    subMode: 'calibration', // calibration | weekly
    flowGen: new BenchmarkFlowGuard(),
    micActive: false,
    stream: null,
    audioCtx: null,
    analyser: null,
    timeBuffer: null,
    rafId: 0,
    lastAnalyzeAt: 0,
    ribbonTrace: [],
    latestFrame: null,
    targetMidi: DEFAULT_VOCAL_RANGE.lowMidi,
    calibrationPhase: 'IDLE', // IDLE | CAPTURING_LOW | CAPTURING_HIGH
    capturedLowMidi: null,
    calibrationMidis: [],
    weeklyStage: 'IDLE', // IDLE | STAGE_1 | STAGE_2 | STAGE_3 | STAGE_4 | COMPLETED
    weeklyTargets: [],
    weeklyTargetIndex: 0,
    weeklyStartedAt: 0,
    scaleFrames: [],
    holdFrames: [],
    strainFrames: [],
    clipTrace: [],
    weeklyTimerId: 0,
  },
};

function createEmptyStore() {
  return {
    schemaVersion: 2,
    exportedAtEpochMs: Date.now(),
    themeModeKey: 'dark',
    keepScreenOn: false,
    calibratedLowMidi: null,
    calibratedHighMidi: null,
    currentLevel: MIN_LEVEL,
    pitchToleranceCents: TOLERANCE_TIER_1_CENTS,
    dailySessions: [],
    benchmarks: [],
  };
}

function loadInitialStore() {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY_V2);
    if (raw) {
      const decoded = decodeBackup(raw);
      if (decoded.ok) {
        return decoded.backup;
      }
    }
    const legacyTheme = window.localStorage.getItem(LEGACY_THEME_KEY);
    const fresh = createEmptyStore();
    if (legacyTheme) {
      fresh.themeModeKey = sanitizeThemeModeKey(legacyTheme);
    }
    return fresh;
  } catch {
    return createEmptyStore();
  }
}

function persistStore() {
  appState.store.exportedAtEpochMs = Date.now();
  const serialized = encodeBackup(appState.store);
  try {
    window.localStorage.setItem(STORAGE_KEY_V2, serialized);
    window.localStorage.setItem(LEGACY_THEME_KEY, appState.store.themeModeKey);
  } catch {
    // Fail closed if storage quota exceeded or private mode blocks writes.
  }
  const reparsed = decodeBackup(serialized);
  if (reparsed.ok) {
    appState.store = reparsed.backup;
  }
}

function getBaseRange() {
  if (
    appState.store.calibratedLowMidi !== null &&
    appState.store.calibratedHighMidi !== null
  ) {
    return sanitizeVocalRange(
      appState.store.calibratedLowMidi,
      appState.store.calibratedHighMidi,
    );
  }
  return DEFAULT_VOCAL_RANGE;
}

function getPriorVoiceFeel() {
  const sessions = appState.store.dailySessions;
  for (let i = sessions.length - 1; i >= 0; i -= 1) {
    if (sessions[i].completed) {
      return parseVoiceFeel(sessions[i].voiceFeel);
    }
  }
  return null;
}

function recomputeDomainModels() {
  const baseRange = getBaseRange();
  const decision = evaluateProgression({
    baseRange,
    currentLevel: appState.store.currentLevel,
    currentToleranceCents: appState.store.pitchToleranceCents,
    sessions: appState.store.dailySessions,
    benchmarks: appState.store.benchmarks,
  });

  appState.store.currentLevel = decision.recommendedLevel;
  appState.store.pitchToleranceCents = decision.pitchToleranceCents;

  const nowMs = Date.now();
  const comparison30 = compareProgress({
    nowEpochMs: nowMs,
    window: COMPARISON_WINDOWS.DAYS_30,
    benchmarks: appState.store.benchmarks,
    sessions: appState.store.dailySessions,
  });
  const activeComparison =
    appState.progressWindow === COMPARISON_WINDOWS.DAYS_30
      ? comparison30
      : compareProgress({
          nowEpochMs: nowMs,
          window: appState.progressWindow,
          benchmarks: appState.store.benchmarks,
          sessions: appState.store.dailySessions,
        });

  appState.progression = decision;
  appState.comparison = activeComparison;
  appState.spokenIntro = generateSpokenCoachIntro(decision, comparison30);
}

function applyTheme(themeKey) {
  const safe = sanitizeThemeModeKey(themeKey);
  const root = document.documentElement;
  if (root.dataset.theme !== safe) {
    root.dataset.theme = safe;
  }
  root.style.colorScheme = safe;
  root.style.backgroundColor = safe === 'light' ? '#FAF6F0' : '#0B0F14';
  dom.themeToggleBtn.textContent = safe === 'dark' ? 'Warm Light' : 'Glare-Free Dark';
  dom.themeToggleBtn.setAttribute('aria-pressed', String(safe === 'light'));
}

function setTextIfChanged(el, nextText) {
  if (el && el.textContent !== nextText) {
    el.textContent = nextText;
  }
}

function setHidden(el, hidden) {
  if (el) {
    el.classList.toggle('hidden', Boolean(hidden));
  }
}

function formatDurationClock(ms) {
  const totalSec = Math.max(0, Math.round(ms / 1000));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${mins}:${String(secs).padStart(2, '0')}`;
}

function showNotice(el, message, variantClass = 'notice-info') {
  if (!el) return;
  if (!message) {
    el.textContent = '';
    el.classList.add('hidden');
    return;
  }
  el.classList.remove('hidden', 'notice-success', 'notice-info', 'notice-error');
  el.classList.add(variantClass);
  el.textContent = message;
}

/* ---------------- DRIVE MODE (AUDIO-OUT ONLY, ZERO MIC ACCESS) ---------------- */

function ensureDriveAudioContext() {
  if (appState.drive.audioCtx && appState.drive.audioCtx.state !== 'closed') {
    if (appState.drive.audioCtx.state === 'suspended') {
      appState.drive.audioCtx.resume().catch(() => {});
    }
    return appState.drive.audioCtx;
  }
  const AudioCtx = window.AudioContext || window.webkitAudioContext;
  if (!AudioCtx) return null;
  const ctx = new AudioCtx();
  appState.drive.audioCtx = ctx;
  return ctx;
}

function clearDriveTimers() {
  for (const id of appState.drive.stepTimers) {
    window.clearTimeout(id);
  }
  appState.drive.stepTimers = [];
}

function stopDriveAudio() {
  clearDriveTimers();
  const ctx = appState.drive.audioCtx;
  if (ctx) {
    const now = ctx.currentTime;
    for (const gain of appState.drive.activeGains) {
      try {
        gain.gain.cancelScheduledValues(now);
        gain.gain.setValueAtTime(gain.gain.value, now);
        gain.gain.linearRampToValueAtTime(0.0001, now + 0.03);
      } catch {
        // Ignore already-stopped nodes.
      }
    }
    appState.drive.activeGains.clear();
  }
  if ('speechSynthesis' in window && typeof window.speechSynthesis?.cancel === 'function') {
    try {
      window.speechSynthesis.cancel();
    } catch {
      // Graceful fallback when speechSynthesis fails.
    }
  }
}

function scheduleWarmPianoNote(ctx, frequencyHz, durationMs, velocity, isChime) {
  if (!ctx || !Number.isFinite(frequencyHz) || frequencyHz <= 0) return;
  if (!Number.isFinite(durationMs) || durationMs <= 0) return;
  const nyquist = ctx.sampleRate * 0.48;
  if (frequencyHz >= nyquist) return;

  const harmonics = isChime ? CHIME_HARMONICS : PIANO_HARMONICS;
  const decayRates = isChime ? CHIME_DECAY_RATES : PIANO_DECAY_RATES;
  const attackSec = isChime ? 0.006 : 0.01;
  const releaseSec = isChime ? 0.045 : 0.03;
  const durSec = Math.max(0.08, durationMs / 1000);
  const startTime = ctx.currentTime + 0.005;
  const endTime = startTime + durSec;
  const safeVelocity = Math.min(1, Math.max(0.05, velocity));

  let weightSum = 0;
  for (let h = 0; h < harmonics.length; h += 1) {
    if (frequencyHz * (h + 1) < nyquist) {
      weightSum += harmonics[h];
    }
  }
  if (weightSum <= 0) return;

  const masterGain = ctx.createGain();
  masterGain.gain.setValueAtTime(0.0001, startTime);
  masterGain.gain.linearRampToValueAtTime(0.32 * safeVelocity, startTime + attackSec);
  const releaseStart = Math.max(startTime + attackSec, endTime - releaseSec);
  masterGain.gain.setValueAtTime(0.32 * safeVelocity, releaseStart);
  masterGain.gain.linearRampToValueAtTime(0.0001, endTime);
  masterGain.connect(ctx.destination);
  appState.drive.activeGains.add(masterGain);

  let activeOscCount = 0;
  for (let h = 0; h < harmonics.length; h += 1) {
    const partialHz = frequencyHz * (h + 1);
    if (partialHz >= nyquist) break;

    const osc = ctx.createOscillator();
    const partGain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(partialHz, startTime);

    const relWeight = harmonics[h] / weightSum;
    const sustainFactor = isChime ? 0.15 : 0.42;
    partGain.gain.setValueAtTime(relWeight, startTime);
    partGain.gain.exponentialRampToValueAtTime(
      Math.max(0.0005, relWeight * (sustainFactor + (1 - sustainFactor) * Math.exp(-decayRates[h] * durSec))),
      endTime,
    );

    osc.connect(partGain);
    partGain.connect(masterGain);
    osc.start(startTime);
    osc.stop(endTime + 0.02);
    activeOscCount += 1;

    if (activeOscCount === 1) {
      osc.onended = () => {
        appState.drive.activeGains.delete(masterGain);
        try {
          masterGain.disconnect();
        } catch {
          // Ignore cleanup errors.
        }
      };
    }
  }
}

function speakCoachText(text, fallbackMs, onDone) {
  let settled = false;
  const finish = () => {
    if (settled) return;
    settled = true;
    onDone();
  };

  const fallbackTimer = window.setTimeout(finish, Math.max(800, fallbackMs));
  appState.drive.stepTimers.push(fallbackTimer);

  if (
    typeof window.speechSynthesis === 'object' &&
    window.speechSynthesis !== null &&
    typeof window.SpeechSynthesisUtterance === 'function'
  ) {
    try {
      window.speechSynthesis.cancel();
      const utter = new window.SpeechSynthesisUtterance(text);
      utter.rate = 0.96;
      utter.pitch = 1.0;
      utter.onend = () => {
        window.clearTimeout(fallbackTimer);
        finish();
      };
      utter.onerror = () => {
        window.clearTimeout(fallbackTimer);
        finish();
      };
      window.speechSynthesis.speak(utter);
    } catch {
      // Fallback timer will complete cleanly.
    }
  }
}

function updateMediaSessionMetadata() {
  if (!('mediaSession' in navigator)) return;
  const { drive } = appState;
  const step = drive.plan?.steps?.[drive.stepIndex] ?? null;

  try {
    if (typeof window.MediaMetadata === 'function' && step) {
      navigator.mediaSession.metadata = new window.MediaMetadata({
        title: step.title,
        artist: `VoiceCoach · Target ${drive.activeNoteText || step.targetNoteName}`,
        album: step.round.displayName,
      });
    }
    navigator.mediaSession.playbackState =
      drive.status === 'ACTIVE' ? 'playing' : drive.status === 'PAUSED' ? 'paused' : 'none';
  } catch {
    // Graceful fallback on browsers with partial MediaSession support.
  }
}

function setupMediaSessionHandlers() {
  if (!('mediaSession' in navigator)) return;
  const actions = {
    play: () => {
      if (appState.drive.status === 'PAUSED') {
        resumeDriveSession();
      } else if (appState.drive.status === 'IDLE' || appState.drive.status === 'COMPLETED') {
        startDriveSession();
      }
    },
    pause: () => {
      if (appState.drive.status === 'ACTIVE') pauseDriveSession();
    },
    previoustrack: () => {
      if (appState.drive.status === 'ACTIVE' || appState.drive.status === 'PAUSED') {
        skipDriveStep(-1);
      }
    },
    nexttrack: () => {
      if (appState.drive.status === 'ACTIVE' || appState.drive.status === 'PAUSED') {
        skipDriveStep(1);
      }
    },
    stop: () => {
      if (appState.drive.status === 'ACTIVE' || appState.drive.status === 'PAUSED') {
        endDriveSessionForCheckIn();
      }
    },
  };
  for (const [action, handler] of Object.entries(actions)) {
    try {
      navigator.mediaSession.setActionHandler(action, handler);
    } catch {
      // Some platforms do not support every media key action.
    }
  }
}

async function syncWakeLock() {
  const token = wakeLockGen.next();
  const shouldLock =
    appState.store.keepScreenOn &&
    appState.drive.status === 'ACTIVE' &&
    document.visibilityState === 'visible' &&
    'wakeLock' in navigator &&
    typeof navigator.wakeLock?.request === 'function';

  if (!shouldLock) {
    if (appState.drive.wakeLockSentinel) {
      try {
        await appState.drive.wakeLockSentinel.release();
      } catch {
        // Ignore release errors.
      }
      if (wakeLockGen.isCurrent(token)) {
        appState.drive.wakeLockSentinel = null;
      }
    }
    return;
  }

  if (appState.drive.wakeLockSentinel) return;

  try {
    const sentinel = await navigator.wakeLock.request('screen');
    if (!wakeLockGen.isCurrent(token)) {
      await sentinel.release().catch(() => {});
      return;
    }
    appState.drive.wakeLockSentinel = sentinel;
    sentinel.addEventListener?.('release', () => {
      if (appState.drive.wakeLockSentinel === sentinel) {
        appState.drive.wakeLockSentinel = null;
      }
    });
  } catch {
    // Wake Lock denied or unsupported in this context; fail closed silently.
  }
}

function runDriveStep(index, sessionToken) {
  if (!driveSessionGen.isCurrent(sessionToken)) return;
  const plan = appState.drive.plan;
  if (!plan || !plan.steps || plan.steps.length === 0) return;

  if (index >= plan.steps.length) {
    completeDriveRoutine(sessionToken);
    return;
  }

  stopDriveAudio();
  const clampedIndex = Math.max(0, Math.min(index, plan.steps.length - 1));
  const stepToken = driveStepGen.next();
  const step = plan.steps[clampedIndex];

  appState.drive.stepIndex = clampedIndex;
  appState.drive.activeNoteText = step.targetNoteName;
  renderDriveUI();
  updateMediaSessionMetadata();

  const advanceToNext = () => {
    if (!driveSessionGen.isCurrent(sessionToken) || !driveStepGen.isCurrent(stepToken)) return;
    if (appState.drive.status !== 'ACTIVE') return;
    runDriveStep(clampedIndex + 1, sessionToken);
  };

  const playNoteSequence = (notes) => {
    if (!notes || notes.length === 0) {
      advanceToNext();
      return;
    }
    const ctx = ensureDriveAudioContext();
    let offsetMs = 0;

    for (const event of notes) {
      const triggerAt = offsetMs;
      const tId = window.setTimeout(() => {
        if (!driveSessionGen.isCurrent(sessionToken) || !driveStepGen.isCurrent(stepToken)) return;
        if (appState.drive.status !== 'ACTIVE') return;
        if (event.midiNote !== null && event.midiNote !== undefined) {
          appState.drive.activeNoteText = formatNoteName(event.midiNote);
          renderDriveUI();
          if (ctx) {
            scheduleWarmPianoNote(
              ctx,
              midiToHz(event.midiNote),
              Math.max(120, event.durationMs - 20),
              event.velocity,
              event.isChime,
            );
          }
        }
      }, triggerAt);
      appState.drive.stepTimers.push(tId);
      offsetMs += event.durationMs;
    }

    const doneId = window.setTimeout(advanceToNext, Math.max(300, offsetMs));
    appState.drive.stepTimers.push(doneId);
  };

  if (step.kind === STEP_KINDS.SPOKEN_CUE) {
    speakCoachText(step.spokenCue || step.title, step.durationMs, advanceToNext);
  } else if (step.kind === STEP_KINDS.EAR_CHECK) {
    speakCoachText(step.spokenCue || 'Ear check', 2800, () => {
      if (!driveSessionGen.isCurrent(sessionToken) || !driveStepGen.isCurrent(stepToken)) return;
      if (appState.drive.status !== 'ACTIVE') return;
      playNoteSequence(step.notes);
    });
  } else {
    playNoteSequence(step.notes);
  }
}

function startDriveSession() {
  stopMicrophone();
  recomputeDomainModels();
  const decision = appState.progression;
  const priorFeel = getPriorVoiceFeel();
  const plan = buildDailyRoutine({
    range: decision.recommendedBaseRange,
    level: decision.recommendedLevel,
    priorVoiceFeel: priorFeel,
    spokenIntroText: appState.spokenIntro,
  });

  const sessionToken = driveSessionGen.next();
  appState.drive.sessionToken = sessionToken;
  appState.drive.plan = plan;
  appState.drive.status = 'ACTIVE';
  appState.drive.stepIndex = 0;
  appState.drive.activeNoteText = null;
  showNotice(dom.driveFeedbackBanner, null);
  ensureDriveAudioContext();
  setupMediaSessionHandlers();
  syncWakeLock();
  runDriveStep(0, sessionToken);
}

function pauseDriveSession() {
  if (appState.drive.status !== 'ACTIVE') return;
  driveStepGen.next();
  stopDriveAudio();
  appState.drive.status = 'PAUSED';
  syncWakeLock();
  updateMediaSessionMetadata();
  renderDriveUI();
}

function resumeDriveSession() {
  if (appState.drive.status !== 'PAUSED' || !appState.drive.plan) return;
  ensureDriveAudioContext();
  appState.drive.status = 'ACTIVE';
  syncWakeLock();
  runDriveStep(appState.drive.stepIndex, appState.drive.sessionToken);
}

function skipDriveStep(delta) {
  const { drive } = appState;
  if (!drive.plan || (drive.status !== 'ACTIVE' && drive.status !== 'PAUSED')) return;
  const nextIdx = Math.max(0, Math.min(drive.plan.steps.length - 1, drive.stepIndex + delta));
  driveStepGen.next();
  stopDriveAudio();
  drive.stepIndex = nextIdx;
  drive.activeNoteText = drive.plan.steps[nextIdx].targetNoteName;
  if (drive.status === 'ACTIVE') {
    runDriveStep(nextIdx, drive.sessionToken);
  } else {
    updateMediaSessionMetadata();
    renderDriveUI();
  }
}

function completeDriveRoutine(sessionToken) {
  if (!driveSessionGen.isCurrent(sessionToken)) return;
  driveStepGen.next();
  stopDriveAudio();
  appState.drive.status = 'COMPLETED';
  syncWakeLock();
  updateMediaSessionMetadata();
  renderDriveUI();
}

function endDriveSessionForCheckIn() {
  if (appState.drive.status !== 'ACTIVE' && appState.drive.status !== 'PAUSED') return;
  driveSessionGen.next();
  driveStepGen.next();
  stopDriveAudio();
  appState.drive.status = 'COMPLETED';
  syncWakeLock();
  updateMediaSessionMetadata();
  renderDriveUI();
}

function submitDriveCheckIn(feelKey) {
  const feel = parseVoiceFeel(feelKey);
  if (!feel) return;
  const plan = appState.drive.plan;
  const effRange = plan ? plan.effectiveRange : appState.progression.todayEffectiveRange;
  const nowMs = Date.now();
  const record = {
    id: `web_session_${nowMs}_${appState.store.dailySessions.length + 1}`,
    timestampEpochMs: nowMs,
    level: plan ? plan.level : appState.store.currentLevel,
    effectiveLowMidi: effRange.lowMidi,
    effectiveHighMidi: effRange.highMidi,
    completed: true,
    voiceFeel: feel,
    wasSovtRecovery: plan ? plan.isSovtRecoveryMode : appState.progression.isSovtRecovery,
  };
  appState.store.dailySessions.push(record);
  recomputeDomainModels();
  persistStore();

  appState.drive.status = 'IDLE';
  appState.drive.plan = null;
  appState.drive.stepIndex = 0;
  appState.drive.activeNoteText = null;
  updateMediaSessionMetadata();

  const updatedDecision = appState.progression;
  const label = voiceFeelLabel(feel);
  const recoveryMsg = updatedDecision.isSovtRecovery
    ? `Saved "${label}". SOVT Recovery active (-2 semitones, top ${formatNoteName(
        updatedDecision.todayEffectiveRange.highMidi,
      )}).`
    : updatedDecision.topNoteNudgeSemitones > 0
      ? `Saved "${label}". +1 semitone nudge unlocked -> ${formatNoteName(
          updatedDecision.recommendedBaseRange.highMidi,
        )}!`
      : `Saved "${label}". ${updatedDecision.reasonSummary}`;

  showNotice(dom.driveFeedbackBanner, recoveryMsg, 'notice-success');
  renderAll();
}

function renderDriveUI() {
  const { drive, progression } = appState;
  const status = drive.status;
  const plan = drive.plan;
  const step = plan?.steps?.[drive.stepIndex] ?? null;

  let roundLabel = 'Daily 4-Round Routine · Audio-Out Only';
  if (status === 'ACTIVE' || status === 'PAUSED') {
    roundLabel = step?.round?.displayName ?? 'Drive Mode';
  } else if (status === 'COMPLETED') {
    roundLabel = 'Session Complete · 1-Tap Check-In';
  }
  setTextIfChanged(dom.driveRoundLabel, roundLabel);

  const recoveryActive = plan ? plan.isSovtRecoveryMode : progression.isSovtRecovery;
  const topNoteName = formatNoteName(
    plan ? plan.effectiveRange.highMidi : progression.todayEffectiveRange.highMidi,
  );
  setHidden(dom.driveRecoveryBadge, !recoveryActive);
  if (recoveryActive) {
    setTextIfChanged(dom.driveRecoveryBadge, `SOVT Recovery · -2 Semitones (Top ${topNoteName})`);
  }

  let eyebrow = "TODAY'S TOP NOTE";
  let giantNote = topNoteName;
  let subtitle =
    '12–15 min eyes-free warmup & bridge gym. Zero mic access preserves stereo Bluetooth A2DP.';
  let syllableChip = `Lv. ${progression.recommendedLevel} · 4 Rounds`;
  let bpmChip = 'Warm Piano + TTS';

  if (status === 'COMPLETED') {
    eyebrow = 'CHECK-IN';
    giantNote = 'DONE';
    subtitle = 'Tap how your voice felt today so tomorrow adapts safely.';
    syllableChip = 'Session Logged';
    bpmChip = 'Ready for 1-Tap Check-In';
  } else if ((status === 'ACTIVE' || status === 'PAUSED') && step) {
    eyebrow = status === 'PAUSED' ? 'PAUSED · TARGET' : 'TARGET';
    if (step.round === ROUND_TYPES.INTRO) {
      giantNote = 'INTRO';
    } else if (step.kind === STEP_KINDS.EAR_CHECK) {
      giantNote = 'EAR CHECK';
    } else {
      giantNote = drive.activeNoteText || step.targetNoteName;
    }
    subtitle = step.spokenCue ? step.spokenCue : `${step.title} · ${step.vowelOrSyllable}`;
    syllableChip = step.vowelOrSyllable;
    bpmChip = `${step.bpm} BPM`;
  }

  setTextIfChanged(dom.driveTargetEyebrow, eyebrow);
  setTextIfChanged(dom.driveTargetNote, giantNote);
  setTextIfChanged(dom.driveCueSubtitle, subtitle);
  setTextIfChanged(dom.driveSyllableChip, syllableChip);
  setTextIfChanged(dom.driveBpmChip, bpmChip);

  const showProgress = (status === 'ACTIVE' || status === 'PAUSED') && Boolean(plan);
  setHidden(dom.driveProgressBlock, !showProgress);
  if (showProgress && plan) {
    const total = plan.steps.length;
    const pct = Math.min(100, Math.max(0, Math.round(((drive.stepIndex + 1) / total) * 100)));
    dom.driveProgressFill.style.width = `${pct}%`;
    dom.driveProgressTrack?.setAttribute('aria-valuenow', String(pct));
    setTextIfChanged(dom.driveStepCounter, `Step ${drive.stepIndex + 1} of ${total}`);
    let remainingMs = 0;
    for (let i = drive.stepIndex; i < total; i += 1) {
      remainingMs += plan.steps[i].durationMs;
    }
    setTextIfChanged(dom.driveTimeRemaining, `${formatDurationClock(remainingMs)} left`);
  }

  setHidden(dom.driveControlsIdle, status !== 'IDLE');
  setHidden(dom.driveControlsActive, status !== 'ACTIVE' && status !== 'PAUSED');
  setHidden(dom.driveCheckinCard, status !== 'COMPLETED');
  setTextIfChanged(dom.drivePlayPauseBtn, status === 'PAUSED' ? 'Resume' : 'Pause');
  dom.keepScreenToggle.checked = Boolean(appState.store.keepScreenOn);
}

/* ---------------- BENCHMARK MODE (PARKED-ONLY MICROPHONE) ---------------- */

function teardownMicHardware() {
  const { bench } = appState;
  micGen.next();
  if (bench.rafId) {
    window.cancelAnimationFrame(bench.rafId);
    bench.rafId = 0;
  }
  if (bench.weeklyTimerId) {
    window.clearTimeout(bench.weeklyTimerId);
    bench.weeklyTimerId = 0;
  }
  if (bench.stream) {
    for (const track of bench.stream.getTracks()) {
      try {
        track.stop();
      } catch {
        // Ignore stop errors.
      }
    }
    bench.stream = null;
  }
  if (bench.audioCtx) {
    try {
      Promise.resolve(bench.audioCtx.close()).catch(() => {});
    } catch {
      // Ignore close errors.
    }
    bench.audioCtx = null;
  }
  bench.analyser = null;
  bench.timeBuffer = null;
  bench.micActive = false;
}

function stopMicrophone() {
  teardownMicHardware();
  appState.bench.flowGen.invalidate();
}

async function startMicrophone() {
  if (appState.activeTab !== 'benchmark') return false;
  if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== 'function') {
    showNotice(
      dom.benchErrorBanner,
      'Microphone access is unavailable in this browser context (HTTPS or localhost required).',
      'notice-error',
    );
    return false;
  }

  teardownMicHardware();
  const token = micGen.next();

  let stream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
      },
    });
  } catch {
    if (micGen.isCurrent(token)) {
      showNotice(
        dom.benchErrorBanner,
        'Microphone permission denied. Allow microphone access while parked to run pitch analysis.',
        'notice-error',
      );
    }
    return false;
  }

  if (!micGen.isCurrent(token) || appState.activeTab !== 'benchmark') {
    for (const track of stream.getTracks()) {
      try {
        track.stop();
      } catch {
        // Ignore stop errors.
      }
    }
    return false;
  }

  const AudioCtx = window.AudioContext || window.webkitAudioContext;
  if (!AudioCtx) {
    for (const track of stream.getTracks()) track.stop();
    showNotice(dom.benchErrorBanner, 'Web Audio API is unavailable in this browser.', 'notice-error');
    return false;
  }

  const audioCtx = new AudioCtx();
  try {
    await audioCtx.resume();
  } catch {
    // Continue if resume fails or already running.
  }

  if (!micGen.isCurrent(token) || appState.activeTab !== 'benchmark') {
    for (const track of stream.getTracks()) track.stop();
    try {
      Promise.resolve(audioCtx.close()).catch(() => {});
    } catch {
      // Ignore close errors.
    }
    return false;
  }

  const source = audioCtx.createMediaStreamSource(stream);
  const analyser = audioCtx.createAnalyser();
  analyser.fftSize = 2048;
  analyser.smoothingTimeConstant = 0;
  source.connect(analyser);

  const timeBuffer = new Float32Array(analyser.fftSize);
  appState.bench.stream = stream;
  appState.bench.audioCtx = audioCtx;
  appState.bench.analyser = analyser;
  appState.bench.timeBuffer = timeBuffer;
  appState.bench.micActive = true;
  appState.bench.lastAnalyzeAt = 0;
  showNotice(dom.benchErrorBanner, null);

  const tick = (now) => {
    if (!micGen.isCurrent(token) || !appState.bench.micActive || appState.activeTab !== 'benchmark') {
      return;
    }
    if (now - appState.bench.lastAnalyzeAt >= 42) {
      appState.bench.lastAnalyzeAt = now;
      analyser.getFloatTimeDomainData(timeBuffer);
      const frame = detectPitch(timeBuffer, audioCtx.sampleRate, {
        noiseFloorRmsDb: DEFAULT_NOISE_FLOOR_RMS_DB,
      });
      handleLivePitchFrame(frame);
    }
    appState.bench.rafId = window.requestAnimationFrame(tick);
  };

  appState.bench.rafId = window.requestAnimationFrame(tick);
  renderBenchmarkUI();
  return true;
}

function handleLivePitchFrame(frame) {
  const { bench } = appState;
  bench.latestFrame = frame;
  bench.ribbonTrace.push(frame);
  if (bench.ribbonTrace.length > MAX_RIBBON_TRACE) {
    bench.ribbonTrace.shift();
  }

  if (
    (bench.calibrationPhase === 'CAPTURING_LOW' || bench.calibrationPhase === 'CAPTURING_HIGH') &&
    frame.isVoiced &&
    frame.confidence >= 0.72 &&
    frame.nearestMidi !== null
  ) {
    bench.calibrationMidis.push(frame.nearestMidi);
    if (bench.calibrationMidis.length > 120) {
      bench.calibrationMidis.shift();
    }
  }

  if (bench.weeklyStage === 'STAGE_1') {
    if (bench.scaleFrames.length < MAX_STAGE_FRAMES) {
      bench.scaleFrames.push({ targetMidi: bench.targetMidi, frame });
    }
  } else if (bench.weeklyStage === 'STAGE_2') {
    if (bench.holdFrames.length < MAX_STAGE_FRAMES) {
      bench.holdFrames.push(frame);
    }
  } else if (bench.weeklyStage === 'STAGE_3') {
    if (bench.strainFrames.length < MAX_STAGE_FRAMES) {
      bench.strainFrames.push({ targetMidi: bench.targetMidi, frame });
    }
  } else if (bench.weeklyStage === 'STAGE_4') {
    if (bench.clipTrace.length < MAX_CLIP_TRACE) {
      bench.clipTrace.push(frame);
    }
  }

  renderLivePitchReadout();
  drawPitchRibbon();
}

function pickStableMidi(midis) {
  if (!midis || midis.length === 0) return null;
  const counts = new Map();
  let bestMidi = null;
  let bestCount = 0;
  for (const m of midis) {
    const next = (counts.get(m) ?? 0) + 1;
    counts.set(m, next);
    if (next >= bestCount) {
      bestCount = next;
      bestMidi = m;
    }
  }
  return bestMidi;
}

async function startCalibration() {
  if (appState.drive.status === 'ACTIVE') {
    pauseDriveSession();
  }
  resetBenchmarkFlows(false);
  const baseRange = getBaseRange();
  const { bench } = appState;
  const flowToken = bench.flowGen.beginCalibration();
  bench.subMode = 'calibration';
  bench.calibrationPhase = bench.flowGen.calibrationPhase;
  bench.weeklyStage = bench.flowGen.weeklyStage;
  bench.capturedLowMidi = null;
  bench.calibrationMidis = [];
  bench.ribbonTrace = [];
  bench.latestFrame = null;
  bench.targetMidi = baseRange.lowMidi;
  showNotice(
    dom.benchStatusBanner,
    'Sing your lowest comfortable note cleanly, then tap Lock Low Note.',
    'notice-info',
  );
  renderBenchmarkUI();
  const ok = await startMicrophone();
  if (!bench.flowGen.isCurrent(flowToken)) {
    return;
  }
  const resolved = bench.flowGen.resolveMicStart(flowToken, ok);
  if (!resolved.accepted) {
    return;
  }
  if (!resolved.ok) {
    bench.calibrationPhase = resolved.calibrationPhase;
    bench.weeklyStage = resolved.weeklyStage;
    renderBenchmarkUI();
  }
}

function lockCalibrationLow() {
  const { bench } = appState;
  if (bench.calibrationPhase !== 'CAPTURING_LOW') return;
  const picked =
    pickStableMidi(bench.calibrationMidis) ??
    (bench.latestFrame?.isVoiced ? bench.latestFrame.nearestMidi : null);

  if (picked === null || picked < 33 || picked > 96) {
    showNotice(
      dom.benchErrorBanner,
      'No steady low note detected yet — sing comfortably and try again.',
      'notice-error',
    );
    return;
  }

  bench.capturedLowMidi = picked;
  bench.calibrationMidis = [];
  bench.latestFrame = null;
  bench.ribbonTrace = [];
  bench.flowGen.advanceCalibrationHigh();
  bench.calibrationPhase = bench.flowGen.calibrationPhase;
  bench.targetMidi = Math.min(96, Math.max(picked + 12, getBaseRange().highMidi));
  showNotice(dom.benchErrorBanner, null);
  showNotice(
    dom.benchStatusBanner,
    `Low note locked (${formatNoteName(picked)}). Now sing your highest comfortable note and tap Lock High Note.`,
    'notice-info',
  );
  renderBenchmarkUI();
}

function lockCalibrationHighAndSave() {
  const { bench } = appState;
  if (bench.calibrationPhase !== 'CAPTURING_HIGH' || bench.capturedLowMidi === null) return;
  const pickedHigh =
    pickStableMidi(bench.calibrationMidis) ??
    (bench.latestFrame?.isVoiced ? bench.latestFrame.nearestMidi : null);

  if (pickedHigh === null || pickedHigh - bench.capturedLowMidi < 5 || pickedHigh > 96) {
    showNotice(
      dom.benchErrorBanner,
      `Sing a comfortable high note at least 5 semitones above ${formatNoteName(bench.capturedLowMidi)}.`,
      'notice-error',
    );
    return;
  }

  const sanitized = sanitizeVocalRange(bench.capturedLowMidi, pickedHigh);
  appState.store.calibratedLowMidi = sanitized.lowMidi;
  appState.store.calibratedHighMidi = sanitized.highMidi;
  recomputeDomainModels();
  persistStore();

  teardownMicHardware();
  bench.flowGen.completeCalibration();
  bench.calibrationPhase = bench.flowGen.calibrationPhase;
  bench.calibrationMidis = [];
  showNotice(dom.benchErrorBanner, null);
  showNotice(
    dom.benchStatusBanner,
    `Calibrated range saved: ${formatNoteName(sanitized.lowMidi)}–${formatNoteName(
      sanitized.highMidi,
    )} (Passaggio ${formatNoteName(sanitized.passaggioMidi)}). Synced to Drive Mode.`,
    'notice-success',
  );
  renderAll();
}

async function startWeeklyBenchmark() {
  if (appState.drive.status === 'ACTIVE') {
    pauseDriveSession();
  }
  resetBenchmarkFlows(false);
  const range = getBaseRange();
  const { bench } = appState;
  const flowToken = bench.flowGen.beginWeeklyBenchmark();
  bench.subMode = 'weekly';
  bench.calibrationPhase = bench.flowGen.calibrationPhase;
  bench.weeklyStage = bench.flowGen.weeklyStage;
  bench.weeklyTargets = [
    range.lowMidi,
    range.lowMidi + 2,
    range.lowMidi + 4,
    range.lowMidi + 5,
    range.lowMidi + 7,
  ];
  bench.weeklyTargetIndex = 0;
  bench.targetMidi = bench.weeklyTargets[0];
  bench.scaleFrames = [];
  bench.holdFrames = [];
  bench.strainFrames = [];
  bench.clipTrace = [];
  bench.ribbonTrace = [];
  bench.latestFrame = null;
  showNotice(dom.benchStatusBanner, 'Stage 1: Sing each 5-tone scale target cleanly.', 'notice-info');
  renderBenchmarkUI();

  const ok = await startMicrophone();
  if (!bench.flowGen.isCurrent(flowToken)) {
    return;
  }
  const resolved = bench.flowGen.resolveMicStart(flowToken, ok);
  if (!resolved.accepted) {
    return;
  }
  if (!resolved.ok) {
    bench.calibrationPhase = resolved.calibrationPhase;
    bench.weeklyStage = resolved.weeklyStage;
    renderBenchmarkUI();
  }
}

function advanceWeeklyBenchmark() {
  const { bench } = appState;
  const range = getBaseRange();

  if (bench.weeklyStage === 'STAGE_1') {
    if (bench.weeklyTargetIndex + 1 < bench.weeklyTargets.length) {
      bench.weeklyTargetIndex += 1;
      bench.targetMidi = bench.weeklyTargets[bench.weeklyTargetIndex];
      bench.ribbonTrace = [];
      renderBenchmarkUI();
      return;
    }
    bench.weeklyStage = 'STAGE_2';
    bench.flowGen.setWeeklyStage('STAGE_2');
    bench.targetMidi = range.passaggioMidi;
    bench.ribbonTrace = [];
    showNotice(
      dom.benchStatusBanner,
      `Stage 2: Sustain ${formatNoteName(range.passaggioMidi)} steadily for ~5 seconds.`,
      'notice-info',
    );
    renderBenchmarkUI();
    return;
  }

  if (bench.weeklyStage === 'STAGE_2') {
    const startMidi = Math.max(range.lowMidi, range.passaggioMidi - 2);
    const endMidi = Math.min(96, range.highMidi + 2);
    const ascending = [];
    for (let m = startMidi; m <= endMidi; m += 1) ascending.push(m);
    bench.weeklyStage = 'STAGE_3';
    bench.flowGen.setWeeklyStage('STAGE_3');
    bench.weeklyTargets = ascending;
    bench.weeklyTargetIndex = 0;
    bench.targetMidi = ascending[0];
    bench.ribbonTrace = [];
    showNotice(
      dom.benchStatusBanner,
      'Stage 3 (Strain Guard): Sing comfortably ascending; avoid pushing volume.',
      'notice-info',
    );
    renderBenchmarkUI();
    return;
  }

  if (bench.weeklyStage === 'STAGE_3') {
    if (bench.weeklyTargetIndex + 1 < bench.weeklyTargets.length) {
      bench.weeklyTargetIndex += 1;
      bench.targetMidi = bench.weeklyTargets[bench.weeklyTargetIndex];
      renderBenchmarkUI();
      return;
    }
    bench.weeklyStage = 'STAGE_4';
    bench.flowGen.setWeeklyStage('STAGE_4');
    bench.targetMidi = null;
    bench.ribbonTrace = [];
    showNotice(
      dom.benchStatusBanner,
      'Stage 4: Sing a short 5-second phrase for your Voice Time Machine trace, then tap Finish & Save.',
      'notice-info',
    );
    renderBenchmarkUI();
    return;
  }

  if (bench.weeklyStage === 'STAGE_4') {
    finalizeWeeklyBenchmark();
  }
}

function finalizeWeeklyBenchmark() {
  const { bench } = appState;
  const range = getBaseRange();
  const tolerance = appState.store.pitchToleranceCents || 25.0;

  const scaleRes = analyzeScaleAccuracy(bench.scaleFrames);
  const holdRes = analyzeSustainedHold(range.passaggioMidi, bench.holdFrames, {
    toleranceCents: tolerance,
  });
  const strainRes = analyzeStrainGuard(bench.strainFrames, {
    toleranceCents: 35.0,
  });

  const nowMs = Date.now();
  const cleanTopMidi = strainRes.cleanTopMidi;
  const record = {
    id: `web_bench_${nowMs}_${appState.store.benchmarks.length + 1}`,
    timestampEpochMs: nowMs,
    avgPitchErrorCents: scaleRes.isValid ? scaleRes.avgAbsCentsError : 0.0,
    holdStabilityPercent: holdRes.isValid ? holdRes.stabilityPercent : 0.0,
    onsetScoopCents: holdRes.onsetScoopCents,
    hasOnsetScoop: holdRes.hasOnsetScoop,
    flatDriftCents: holdRes.flatDriftCents,
    hasFlatDrift: holdRes.hasFlatDrift,
    cleanLowMidi: range.lowMidi,
    cleanTopMidi,
    strainedAtMidi: strainRes.strainedAtMidi,
    clipRelativePath: null,
    clipPitchTrace: bench.clipTrace.slice(0, MAX_CLIP_TRACE),
  };

  appState.store.benchmarks.push(record);
  recomputeDomainModels();
  persistStore();

  teardownMicHardware();
  bench.flowGen.completeWeeklyBenchmark();
  bench.weeklyStage = bench.flowGen.weeklyStage;
  showNotice(
    dom.benchStatusBanner,
    `Weekly Benchmark saved (${record.avgPitchErrorCents.toFixed(1)}¢ avg error, ${record.holdStabilityPercent.toFixed(0)}% stability).`,
    'notice-success',
  );
  renderAll();
}

function resetBenchmarkFlows(showCancelledNotice = true) {
  const { bench } = appState;
  const wasActive =
    bench.calibrationPhase !== 'IDLE' ||
    (bench.weeklyStage !== 'IDLE' && bench.weeklyStage !== 'COMPLETED');
  stopMicrophone();
  bench.calibrationPhase = bench.flowGen.calibrationPhase;
  bench.weeklyStage = bench.flowGen.weeklyStage;
  bench.capturedLowMidi = null;
  bench.calibrationMidis = [];
  bench.latestFrame = null;
  bench.ribbonTrace = [];
  if (showCancelledNotice && wasActive) {
    showNotice(dom.benchStatusBanner, 'Benchmark cancelled and microphone released.', 'notice-info');
  }
  renderBenchmarkUI();
}

function renderLivePitchReadout() {
  const frame = appState.bench.latestFrame;
  if (!frame || !frame.isVoiced) {
    setTextIfChanged(dom.benchLiveNote, '--');
    setTextIfChanged(dom.benchLiveCents, '-- ¢');
    setTextIfChanged(dom.benchLiveHz, '0.0 Hz');
    const dbVal = frame && Number.isFinite(frame.rmsDb) ? frame.rmsDb.toFixed(1) : '-120.0';
    setTextIfChanged(dom.benchLiveDb, `${dbVal} dBFS · Conf 0%`);
    return;
  }

  const targetHz = appState.bench.targetMidi !== null ? midiToHz(appState.bench.targetMidi) : 0;
  const cents =
    targetHz > 0 ? centsBetween(frame.frequencyHz, targetHz) ?? frame.centsError : frame.centsError;
  const safeCents = Number.isFinite(cents) ? cents : 0;
  const sign = safeCents >= 0 ? '+' : '';

  setTextIfChanged(dom.benchLiveNote, frame.noteName);
  setTextIfChanged(dom.benchLiveCents, `${sign}${safeCents.toFixed(1)}¢`);
  setTextIfChanged(dom.benchLiveHz, `${frame.frequencyHz.toFixed(1)} Hz`);
  setTextIfChanged(
    dom.benchLiveDb,
    `${frame.rmsDb.toFixed(1)} dBFS · Conf ${Math.round(frame.confidence * 100)}%`,
  );
}

function drawPitchRibbon() {
  const canvas = dom.pitchRibbonCanvas;
  if (!canvas) return;
  const rect = canvas.getBoundingClientRect();
  const cssWidth = Math.max(100, Math.floor(rect.width || 320));
  const cssHeight = Math.max(80, Math.floor(rect.height || 148));
  const dpr = Math.min(2, window.devicePixelRatio || 1);

  if (canvas.width !== Math.floor(cssWidth * dpr) || canvas.height !== Math.floor(cssHeight * dpr)) {
    canvas.width = Math.floor(cssWidth * dpr);
    canvas.height = Math.floor(cssHeight * dpr);
  }

  const ctx = canvas.getContext('2d');
  if (!ctx) return;

  ctx.save();
  ctx.scale(dpr, dpr);
  ctx.clearRect(0, 0, cssWidth, cssHeight);

  const styles = getComputedStyle(document.documentElement);
  const bg = styles.getPropertyValue('--surface-variant').trim() || '#1c2632';
  const primary = styles.getPropertyValue('--primary').trim() || '#5ad2b4';
  const errorColor = styles.getPropertyValue('--error').trim() || '#ff7b72';
  const muted = styles.getPropertyValue('--text-muted').trim() || '#aeb9c6';

  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, cssWidth, cssHeight);

  const padY = Math.min(14, cssHeight * 0.18);
  const padX = Math.min(14, cssWidth * 0.08);
  const usableH = Math.max(1, cssHeight - padY * 2);
  const usableW = Math.max(1, cssWidth - padX * 2);
  const centerY = padY + usableH * 0.5;
  const maxDisplayCents = 100;
  const tolerance = Math.min(
    100,
    Math.max(5, Number.isFinite(appState.store.pitchToleranceCents) ? appState.store.pitchToleranceCents : 25),
  );
  const bandHalf = Math.min(usableH * 0.45, Math.max(2, (tolerance / maxDisplayCents) * (usableH * 0.5)));

  // Target tolerance band
  ctx.fillStyle = primary;
  ctx.globalAlpha = 0.16;
  ctx.fillRect(0, Math.max(0, centerY - bandHalf), cssWidth, Math.min(cssHeight, bandHalf * 2));
  ctx.globalAlpha = 1;

  // Centerline
  ctx.strokeStyle = muted;
  ctx.globalAlpha = 0.55;
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.moveTo(0, centerY);
  ctx.lineTo(cssWidth, centerY);
  ctx.stroke();
  ctx.globalAlpha = 1;

  // Label
  const targetLabel =
    appState.bench.targetMidi !== null ? formatNoteName(appState.bench.targetMidi) : 'Free';
  ctx.fillStyle = muted;
  ctx.font = '600 12px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText(`Target: ${targetLabel} (±${Math.round(tolerance)}¢)`, 10, 18);

  const trace = appState.bench.ribbonTrace;
  if (trace.length > 0) {
    const targetHz = appState.bench.targetMidi !== null ? midiToHz(appState.bench.targetMidi) : 0;
    const denom = Math.max(1, trace.length - 1);
    let started = false;
    let lastX = padX;
    let lastY = centerY;
    let lastInTune = false;
    let hasVoiced = false;

    ctx.strokeStyle = primary;
    ctx.lineWidth = 3.2;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    ctx.beginPath();

    for (let i = 0; i < trace.length; i += 1) {
      const f = trace[i];
      if (!f || !f.isVoiced || !Number.isFinite(f.frequencyHz) || f.frequencyHz <= 0) {
        started = false;
        continue;
      }
      const rawCents =
        targetHz > 0 ? centsBetween(f.frequencyHz, targetHz) ?? f.centsError : f.centsError;
      if (!Number.isFinite(rawCents)) {
        started = false;
        continue;
      }
      const norm = Math.max(-1, Math.min(1, rawCents / maxDisplayCents));
      const x = Math.max(0, Math.min(cssWidth, padX + (i / denom) * usableW));
      const y = Math.max(padY, Math.min(cssHeight - padY, centerY - norm * (usableH * 0.5)));

      if (!started) {
        ctx.moveTo(x, y);
        started = true;
      } else {
        ctx.lineTo(x, y);
      }
      lastX = x;
      lastY = y;
      lastInTune = Math.abs(rawCents) <= tolerance;
      hasVoiced = true;
    }

    if (hasVoiced) {
      ctx.stroke();
      const headColor = lastInTune ? primary : errorColor;
      if (!appState.reducedMotion) {
        ctx.fillStyle = headColor;
        ctx.globalAlpha = 0.25;
        ctx.beginPath();
        ctx.arc(lastX, lastY, 10, 0, Math.PI * 2);
        ctx.fill();
        ctx.globalAlpha = 1;
      }
      ctx.fillStyle = headColor;
      ctx.beginPath();
      ctx.arc(lastX, lastY, 5, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  ctx.restore();
}

function renderBenchmarkUI() {
  const { bench } = appState;
  const baseRange = getBaseRange();

  setTextIfChanged(dom.benchMicBadge, bench.micActive ? 'Mic Active (Parked)' : 'Mic Released');
  dom.benchMicBadge.classList.toggle('pill-primary', bench.micActive);
  dom.benchMicBadge.classList.toggle('pill-surface', !bench.micActive);

  for (const btn of dom.benchModeButtons) {
    const active = btn.dataset.benchMode === bench.subMode;
    btn.classList.toggle('active', active);
    btn.setAttribute('aria-selected', String(active));
  }
  setHidden(dom.benchSubCalibration, bench.subMode !== 'calibration');
  setHidden(dom.benchSubWeekly, bench.subMode !== 'weekly');

  // Calibration card
  const hasCal = appState.store.calibratedLowMidi !== null && appState.store.calibratedHighMidi !== null;
  setTextIfChanged(
    dom.calLowVal,
    bench.capturedLowMidi !== null
      ? formatNoteName(bench.capturedLowMidi)
      : hasCal
        ? formatNoteName(baseRange.lowMidi)
        : `${formatNoteName(DEFAULT_LOW_MIDI)} (default)`,
  );
  setTextIfChanged(dom.calPassVal, formatNoteName(baseRange.passaggioMidi));
  setTextIfChanged(
    dom.calHighVal,
    hasCal ? formatNoteName(baseRange.highMidi) : `${formatNoteName(DEFAULT_HIGH_MIDI)} (default)`,
  );

  setHidden(dom.calStartBtn, bench.calibrationPhase !== 'IDLE');
  setHidden(dom.calLockLowBtn, bench.calibrationPhase !== 'CAPTURING_LOW');
  setHidden(dom.calLockHighBtn, bench.calibrationPhase !== 'CAPTURING_HIGH');
  setHidden(dom.calCancelBtn, bench.calibrationPhase === 'IDLE');

  // Weekly card
  const weeklyActive =
    bench.weeklyStage === 'STAGE_1' ||
    bench.weeklyStage === 'STAGE_2' ||
    bench.weeklyStage === 'STAGE_3' ||
    bench.weeklyStage === 'STAGE_4';
  setHidden(dom.weeklyActiveBox, !weeklyActive);
  setHidden(dom.weeklyIdleActions, weeklyActive);

  if (weeklyActive) {
    const stageLabels = {
      STAGE_1: ['Stage 1 / 4 · Scale Accuracy', 'Sing the 5-tone scale note shown above.', bench.weeklyTargetIndex + 1 < bench.weeklyTargets.length ? 'Next Note' : 'Continue to Stage 2'],
      STAGE_2: ['Stage 2 / 4 · 5s Sustained Hold', `Sustain ${formatNoteName(baseRange.passaggioMidi)} steadily for ~5 seconds.`, 'Continue to Stage 3'],
      STAGE_3: ['Stage 3 / 4 · RMS Strain Guard', 'Sing ascending comfortably without pushing volume.', bench.weeklyTargetIndex + 1 < bench.weeklyTargets.length ? 'Next Ascending Note' : 'Continue to Stage 4'],
      STAGE_4: ['Stage 4 / 4 · Voice Time Machine', 'Sing a 5-second vocal phrase to save your pitch trace.', 'Finish & Save Benchmark'],
    };
    const [badge, inst, btnText] = stageLabels[bench.weeklyStage];
    setTextIfChanged(dom.weeklyStageBadge, badge);
    setTextIfChanged(
      dom.weeklyPromptCounter,
      bench.targetMidi !== null ? `Target: ${formatNoteName(bench.targetMidi)}` : 'Free Trace',
    );
    setTextIfChanged(dom.weeklyInstruction, inst);
    setTextIfChanged(dom.weeklyStepBtn, btnText);
  }

  const latestBench =
    appState.store.benchmarks.length > 0
      ? appState.store.benchmarks[appState.store.benchmarks.length - 1]
      : null;
  setHidden(dom.weeklySummaryBox, !latestBench);
  if (latestBench) {
    setTextIfChanged(dom.sumPitchErr, `${latestBench.avgPitchErrorCents.toFixed(1)}¢`);
    setTextIfChanged(dom.sumHoldStab, `${latestBench.holdStabilityPercent.toFixed(0)}%`);
    setTextIfChanged(
      dom.sumCleanTop,
      latestBench.cleanTopMidi !== null ? formatNoteName(latestBench.cleanTopMidi) : '--',
    );
    const flags = [];
    if (latestBench.hasOnsetScoop) flags.push('Scoop');
    if (latestBench.hasFlatDrift) flags.push('Drift');
    setTextIfChanged(dom.sumOnsetDrift, flags.length > 0 ? flags.join(' · ') : 'Clean');
  }

  renderLivePitchReadout();
  drawPitchRibbon();
}

/* ---------------- PROGRESS MODE, BACKUP & APK CARD ---------------- */

function renderProgressUI() {
  const { comparison, progression, spokenIntro } = appState;
  for (const btn of dom.progWindowButtons) {
    const active = btn.dataset.window === appState.progressWindow;
    btn.classList.toggle('active', active);
    btn.setAttribute('aria-selected', String(active));
  }

  setTextIfChanged(
    dom.progSessionsPill,
    `${comparison.totalCompletedSessions} Sessions · ${comparison.currentStreakDays}d Streak`,
  );

  // Delta cards
  setTextIfChanged(
    dom.progPitchVal,
    comparison.currentPitchErrorCents !== null
      ? `±${comparison.currentPitchErrorCents.toFixed(1)}¢`
      : '--',
  );
  setTextIfChanged(
    dom.progPitchDelta,
    comparison.pitchErrorDeltaCents !== null
      ? `${comparison.pitchErrorDeltaCents <= 0 ? '' : '+'}${comparison.pitchErrorDeltaCents.toFixed(1)}¢ vs baseline`
      : 'Run 2+ benchmarks for delta',
  );

  setTextIfChanged(
    dom.progStabVal,
    comparison.currentStabilityPercent !== null
      ? `${comparison.currentStabilityPercent.toFixed(0)}%`
      : '--',
  );
  setTextIfChanged(
    dom.progStabDelta,
    comparison.stabilityDeltaPercent !== null
      ? `${comparison.stabilityDeltaPercent >= 0 ? '+' : ''}${comparison.stabilityDeltaPercent.toFixed(1)}% vs baseline`
      : 'Run 2+ benchmarks for delta',
  );

  setTextIfChanged(dom.progRangeVal, comparison.currentRangeLabel);
  setTextIfChanged(
    dom.progRangeDelta,
    comparison.cleanTopDeltaSemitones !== null
      ? `Baseline: ${comparison.baselineRangeLabel} (${comparison.cleanTopDeltaSemitones >= 0 ? '+' : ''}${comparison.cleanTopDeltaSemitones} st)`
      : `Baseline: ${comparison.baselineRangeLabel}`,
  );

  setTextIfChanged(dom.progFreeVal, `${Math.round(comparison.freeVoiceSessionRatePercent)}%`);
  setTextIfChanged(
    dom.progStreakDelta,
    `${comparison.currentStreakDays}d UTC streak · ${comparison.sessionsInWindow} in window`,
  );

  // Progression card
  setTextIfChanged(
    dom.progTierBadge,
    `Lv. ${progression.recommendedLevel} · ±${Math.round(progression.pitchToleranceCents)}¢`,
  );
  setTextIfChanged(dom.progReasonText, progression.reasonSummary);
  setTextIfChanged(
    dom.progStreakFreeChip,
    `${progression.consecutiveFeltFreeSessions} / 3 Felt-Free Streak`,
  );
  setTextIfChanged(
    dom.progModeChip,
    progression.isSovtRecovery
      ? `SOVT Recovery (${formatNoteName(progression.todayEffectiveRange.highMidi)})`
      : progression.recommendedLevel >= 3
        ? 'Eyes-Free Ear Checks Active'
        : 'Normal Mode',
  );
  setTextIfChanged(dom.progIntroPreview, `"${spokenIntro}"`);
}

function exportJsonBackup() {
  persistStore();
  const jsonText = encodeBackup(appState.store);
  const blob = new Blob([jsonText], { type: 'application/json;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const dateStamp = new Date().toISOString().slice(0, 10);
  const a = document.createElement('a');
  a.href = url;
  a.download = `voicecoach-backup-${dateStamp}.json`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  showNotice(dom.backupStatusBanner, 'Exported VoiceCoachBackupV2 JSON snapshot.', 'notice-success');
}

async function importJsonBackup(file) {
  if (!file) return;
  const token = backupImportGen.next();
  let rawText;
  try {
    rawText = await file.text();
  } catch {
    if (backupImportGen.isCurrent(token)) {
      showNotice(dom.backupStatusBanner, 'Unable to read selected file.', 'notice-error');
    }
    return;
  }

  if (!backupImportGen.isCurrent(token)) return;
  const decoded = decodeBackup(rawText);
  if (!decoded.ok) {
    showNotice(
      dom.backupStatusBanner,
      `Import rejected (fail-closed): ${decoded.reason}. Existing data preserved.`,
      'notice-error',
    );
    return;
  }

  // Stop any running audio/mic before replacing store.
  driveSessionGen.next();
  driveStepGen.next();
  stopDriveAudio();
  appState.drive.status = 'IDLE';
  appState.drive.plan = null;
  resetBenchmarkFlows(false);

  appState.store = decoded.backup;
  recomputeDomainModels();
  persistStore();
  applyTheme(appState.store.themeModeKey);
  renderAll();

  const migratedNote =
    decoded.migratedFromVersion === 1 ? ' (migrated from V1 to V2)' : '';
  showNotice(
    dom.backupStatusBanner,
    `Imported ${decoded.backup.dailySessions.length} sessions & ${decoded.backup.benchmarks.length} benchmarks${migratedNote}.`,
    'notice-success',
  );
}

async function refreshApkStatus() {
  const token = apkStatusGen.next();
  setTextIfChanged(dom.apkStatusBadge, 'Checking…');
  try {
    const res = await fetch('./api/status', { cache: 'no-store' });
    if (!apkStatusGen.isCurrent(token)) return;
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    if (!apkStatusGen.isCurrent(token)) return;

    if (data && data.apkAvailable) {
      const sizeMb = (Math.max(0, Number(data.apkSizeBytes) || 0) / (1024 * 1024)).toFixed(2);
      setTextIfChanged(dom.apkStatusBadge, `Ready · ${sizeMb} MB`);
      dom.apkStatusBadge.classList.remove('pill-surface');
      dom.apkStatusBadge.classList.add('pill-primary');
      setTextIfChanged(
        dom.apkStatusDesc,
        'Sideloadable R8 release APK is built and ready for download.',
      );
      setHidden(dom.apkDownloadLink, false);
      setHidden(dom.apkBuildHint, true);
    } else {
      setTextIfChanged(dom.apkStatusBadge, 'Not Built Yet');
      dom.apkStatusBadge.classList.remove('pill-primary');
      dom.apkStatusBadge.classList.add('pill-surface');
      setTextIfChanged(
        dom.apkStatusDesc,
        'No release APK found on the server yet. Build it on the host with:',
      );
      setHidden(dom.apkDownloadLink, true);
      setHidden(dom.apkBuildHint, false);
    }
  } catch {
    if (!apkStatusGen.isCurrent(token)) return;
    setTextIfChanged(dom.apkStatusBadge, 'Offline');
    setTextIfChanged(
      dom.apkStatusDesc,
      'Could not reach server status endpoint. Core Web Companion continues working offline.',
    );
    setHidden(dom.apkDownloadLink, true);
    setHidden(dom.apkBuildHint, false);
  }
}

/* ---------------- SHELL NAVIGATION & LIFECYCLE ---------------- */

function selectTab(tabName) {
  if (!dom.panels[tabName] || appState.activeTab === tabName) return;
  if (appState.activeTab === 'benchmark' && tabName !== 'benchmark') {
    resetBenchmarkFlows(false);
  }
  appState.activeTab = tabName;
  for (const btn of dom.tabButtons) {
    const active = btn.dataset.tab === tabName;
    btn.classList.toggle('active', active);
    btn.setAttribute('aria-selected', String(active));
  }
  for (const [key, panel] of Object.entries(dom.panels)) {
    panel.classList.toggle('active', key === tabName);
  }
  if (tabName === 'benchmark') {
    drawPitchRibbon();
  }
  if (tabName === 'progress') {
    refreshApkStatus();
  }
}

function renderHeader() {
  const { progression, reducedMotion } = appState;
  const baseRange = getBaseRange();
  setTextIfChanged(
    dom.headerLevelPill,
    `Lv. ${progression.recommendedLevel} · ±${Math.round(progression.pitchToleranceCents)}¢`,
  );
  setTextIfChanged(
    dom.headerRangeSub,
    `Range ${formatNoteName(baseRange.lowMidi)}–${formatNoteName(baseRange.highMidi)} · Passaggio ${formatNoteName(
      baseRange.passaggioMidi,
    )}`,
  );
  setHidden(dom.headerMotionPill, !reducedMotion);
}

function renderAll() {
  renderHeader();
  renderDriveUI();
  renderBenchmarkUI();
  renderProgressUI();
}

function bindEvents() {
  dom.themeToggleBtn.addEventListener('click', () => {
    appState.store.themeModeKey = appState.store.themeModeKey === 'dark' ? 'light' : 'dark';
    applyTheme(appState.store.themeModeKey);
    persistStore();
    drawPitchRibbon();
  });

  for (const btn of dom.tabButtons) {
    btn.addEventListener('click', () => selectTab(btn.dataset.tab));
  }

  // Drive Mode listeners
  dom.driveStartBtn.addEventListener('click', startDriveSession);
  dom.drivePlayPauseBtn.addEventListener('click', () => {
    if (appState.drive.status === 'ACTIVE') {
      pauseDriveSession();
    } else if (appState.drive.status === 'PAUSED') {
      resumeDriveSession();
    }
  });
  dom.drivePrevBtn.addEventListener('click', () => skipDriveStep(-1));
  dom.driveNextBtn.addEventListener('click', () => skipDriveStep(1));
  dom.driveEndBtn.addEventListener('click', endDriveSessionForCheckIn);
  for (const btn of dom.driveFeelButtons) {
    btn.addEventListener('click', () => submitDriveCheckIn(btn.dataset.feel));
  }
  dom.keepScreenToggle.addEventListener('change', () => {
    appState.store.keepScreenOn = Boolean(dom.keepScreenToggle.checked);
    persistStore();
    syncWakeLock();
  });

  // Benchmark Mode listeners
  for (const btn of dom.benchModeButtons) {
    btn.addEventListener('click', () => {
      if (appState.bench.subMode === btn.dataset.benchMode) return;
      resetBenchmarkFlows(false);
      appState.bench.subMode = btn.dataset.benchMode;
      showNotice(dom.benchErrorBanner, null);
      renderBenchmarkUI();
    });
  }
  dom.calStartBtn.addEventListener('click', startCalibration);
  dom.calLockLowBtn.addEventListener('click', lockCalibrationLow);
  dom.calLockHighBtn.addEventListener('click', lockCalibrationHighAndSave);
  dom.calCancelBtn.addEventListener('click', () => resetBenchmarkFlows(true));
  dom.weeklyStartBtn.addEventListener('click', startWeeklyBenchmark);
  dom.weeklyStepBtn.addEventListener('click', advanceWeeklyBenchmark);
  dom.weeklyCancelBtn.addEventListener('click', () => resetBenchmarkFlows(true));

  // Progress Mode listeners
  for (const btn of dom.progWindowButtons) {
    btn.addEventListener('click', () => {
      appState.progressWindow = btn.dataset.window;
      recomputeDomainModels();
      renderProgressUI();
    });
  }
  dom.backupExportBtn.addEventListener('click', exportJsonBackup);
  dom.backupImportInput.addEventListener('change', (ev) => {
    const file = ev.target.files?.[0];
    ev.target.value = '';
    if (file) importJsonBackup(file);
  });
  dom.resetDataBtn.addEventListener('click', () => {
    setHidden(dom.resetConfirmGroup, false);
  });
  dom.resetCancelBtn.addEventListener('click', () => {
    setHidden(dom.resetConfirmGroup, true);
  });
  dom.resetConfirmBtn.addEventListener('click', () => {
    setHidden(dom.resetConfirmGroup, true);
    const theme = appState.store.themeModeKey;
    appState.store = createEmptyStore();
    appState.store.themeModeKey = theme;
    recomputeDomainModels();
    persistStore();
    renderAll();
    showNotice(dom.backupStatusBanner, 'Cleared local browser history.', 'notice-info');
  });
  dom.apkRefreshBtn.addEventListener('click', refreshApkStatus);

  // Reduced motion & lifecycle guards
  if (reducedMotionQuery && typeof reducedMotionQuery.addEventListener === 'function') {
    reducedMotionQuery.addEventListener('change', (ev) => {
      appState.reducedMotion = Boolean(ev.matches);
      renderHeader();
      drawPitchRibbon();
    });
  }

  window.addEventListener('resize', () => {
    if (appState.activeTab === 'benchmark') drawPitchRibbon();
  });

  window.addEventListener('pagehide', () => {
    resetBenchmarkFlows(false);
    syncWakeLock();
  });

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') {
      resetBenchmarkFlows(false);
    }
    syncWakeLock();
  });
}

function init() {
  applyTheme(appState.store.themeModeKey);
  recomputeDomainModels();
  bindEvents();
  renderAll();
  refreshApkStatus();
}

init();
