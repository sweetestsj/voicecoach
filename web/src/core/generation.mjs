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
