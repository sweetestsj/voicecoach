/**
 * Monotonic generation guard (`gen++`) for async operations and cache-hit fast paths.
 *
 * Pure ES module — zero DOM, network, or storage dependencies.
 * Every async flow acquires a positive token via `next()` and commits results only
 * when `isCurrent(token)` holds. Wraps cleanly from `Number.MAX_SAFE_INTEGER` back
 * to `1` (never `0` or negative).
 */
export class MonotonicGeneration {
  #current;

  /**
   * @param {number} [initial=0]
   */
  constructor(initial = 0) {
    this.#current =
      typeof initial === 'number' && Number.isSafeInteger(initial) && initial >= 0
        ? initial
        : 0;
  }

  /**
   * @returns {number}
   */
  current() {
    return this.#current;
  }

  /**
   * Advances and returns the next positive generation token.
   * @returns {number}
   */
  next() {
    if (this.#current >= Number.MAX_SAFE_INTEGER) {
      this.#current = 1;
    } else {
      this.#current += 1;
    }
    return this.#current;
  }

  /**
   * Returns true iff `token` matches the latest issued positive token.
   * @param {unknown} token
   * @returns {boolean}
   */
  isCurrent(token) {
    return (
      typeof token === 'number' &&
      Number.isSafeInteger(token) &&
      token > 0 &&
      token === this.#current
    );
  }
}

/**
 * Pure monotonic flow-state guard for async Benchmark / Calibration mic startup races.
 * Prevents stale `getUserMedia` / mic initialization promises from resetting or
 * clobbering a newer active session across `Start -> Cancel -> Start` sequences.
 */
export class BenchmarkFlowGuard {
  #gen;
  #calibrationPhase = 'IDLE';
  #weeklyStage = 'IDLE';

  constructor() {
    this.#gen = new MonotonicGeneration(0);
  }

  get calibrationPhase() {
    return this.#calibrationPhase;
  }

  get weeklyStage() {
    return this.#weeklyStage;
  }

  current() {
    return this.#gen.current();
  }

  next() {
    return this.#gen.next();
  }

  isCurrent(token) {
    return this.#gen.isCurrent(token);
  }

  beginCalibration() {
    const token = this.#gen.next();
    this.#calibrationPhase = 'CAPTURING_LOW';
    if (this.#weeklyStage !== 'COMPLETED') {
      this.#weeklyStage = 'IDLE';
    }
    return token;
  }

  beginWeeklyBenchmark() {
    const token = this.#gen.next();
    this.#calibrationPhase = 'IDLE';
    this.#weeklyStage = 'STAGE_1';
    return token;
  }

  advanceCalibrationHigh() {
    if (this.#calibrationPhase !== 'CAPTURING_LOW') return false;
    this.#calibrationPhase = 'CAPTURING_HIGH';
    return true;
  }

  completeCalibration() {
    const token = this.#gen.next();
    this.#calibrationPhase = 'IDLE';
    return token;
  }

  setWeeklyStage(stage) {
    this.#weeklyStage = stage;
  }

  completeWeeklyBenchmark() {
    const token = this.#gen.next();
    this.#calibrationPhase = 'IDLE';
    this.#weeklyStage = 'COMPLETED';
    return token;
  }

  /**
   * Resolves an async microphone startup attempt for `token`.
   * Rejects stale tokens (`accepted: false`) so superseded `Start #1` can never
   * reset `Start #2` back to `'IDLE'`.
   * @param {number} token
   * @param {boolean} ok
   */
  resolveMicStart(token, ok) {
    if (!this.#gen.isCurrent(token)) {
      return {
        accepted: false,
        ok: false,
        calibrationPhase: this.#calibrationPhase,
        weeklyStage: this.#weeklyStage,
      };
    }
    if (!ok) {
      this.#calibrationPhase = 'IDLE';
      if (this.#weeklyStage !== 'COMPLETED') {
        this.#weeklyStage = 'IDLE';
      }
      return {
        accepted: true,
        ok: false,
        calibrationPhase: this.#calibrationPhase,
        weeklyStage: this.#weeklyStage,
      };
    }
    return {
      accepted: true,
      ok: true,
      calibrationPhase: this.#calibrationPhase,
      weeklyStage: this.#weeklyStage,
    };
  }

  invalidate(preserveCompleted = true) {
    const token = this.#gen.next();
    this.#calibrationPhase = 'IDLE';
    if (!preserveCompleted || this.#weeklyStage !== 'COMPLETED') {
      this.#weeklyStage = 'IDLE';
    }
    return token;
  }
}
