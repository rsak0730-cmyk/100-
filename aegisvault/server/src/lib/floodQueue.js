/**
 * Sequential write queue with minimum pacing and FLOOD_WAIT recovery.
 *
 * Telegram rate-limits per account, not per connection, and its flood limits are
 * cumulative: a burst of 30 uploads can trip a wait that a paced sequence never
 * would. Bulk uploads therefore have to be serialised client-side rather than
 * fired concurrently and retried, because the retries are what deepen the wait.
 *
 * Two protections, at different levels:
 *
 *  1. `minGapMs` spacing. Every write starts at least this long after the
 *     previous one *finished*, so the queue can never outrun the limit.
 *  2. `FLOOD_WAIT` handling. `teleproto` itself sleeps through waits shorter
 *     than `floodSleepThreshold`; anything longer is thrown, and this retries
 *     once after `(seconds + 1) * 1000 ms`.
 *
 * The one-second margin over Telegram's own figure matters: waking exactly on
 * the boundary frequently re-trips the same wait, and each re-trip doubles it.
 */
import { logger } from './logger.js';

const log = logger.child({ mod: 'flood-queue' });

/** Spacing between Telegram writes. */
export const DEFAULT_MIN_GAP_MS = 1200;

/**
 * Reads the wait length out of anything flood-wait shaped.
 *
 * Three shapes occur in practice: a `teleproto` `FloodWaitError` (`seconds`), a
 * raw RPC error (`errorMessage: 'FLOOD_WAIT_42'`), and a plain `Error` whose
 * message carries the same string.
 *
 * @param {unknown} error
 * @returns {number | null} seconds, or null when this is not a flood wait
 */
export function floodWaitSeconds(error) {
  if (!error || typeof error !== 'object') return null;
  if (typeof error.seconds === 'number' && error.seconds > 0) return error.seconds;
  const raw = error.errorMessage ?? error.message ?? '';
  const match = /FLOOD_WAIT_(\d+)/.exec(String(raw));
  return match ? Number(match[1]) : null;
}

/** True when the error is a flood wait worth sleeping through. */
export function isFloodWait(error) {
  return floodWaitSeconds(error) !== null;
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Serialises async Telegram writes.
 *
 * Tasks run strictly in submission order: one at a time, with `minGapMs` of
 * quiet between the end of one and the start of the next. A task that hits a
 * flood wait is delayed and retried once.
 */
export class FloodQueue {
  /**
   * @param {object} [options]
   * @param {number} [options.minGapMs] spacing between consecutive writes
   * @param {number} [options.maxRetries] retries per task after a flood wait
   * @param {(ms: number) => Promise<void>} [options.sleep] injectable for tests
   */
  constructor({ minGapMs = DEFAULT_MIN_GAP_MS, maxRetries = 1, sleep: sleepImpl = sleep } = {}) {
    this.minGapMs = minGapMs;
    this.maxRetries = maxRetries;
    this._sleep = sleepImpl;
    this._tail = Promise.resolve();
    this._lastFinishedAt = 0;
    this._depth = 0;
    this._totalFloodWaits = 0;
  }

  /** Number of tasks submitted and not yet settled. */
  get depth() {
    return this._depth;
  }

  /** Cumulative flood waits survived; surfaced by /health. */
  get floodWaits() {
    return this._totalFloodWaits;
  }

  /** Runs `fn` immediately, bypassing the queue (reads, probes). */
  static direct(fn) {
    return fn();
  }

  /**
   * Adds a task to the queue.
   *
   * @template T
   * @param {() => Promise<T>} fn
   * @param {string} [label] for logging
   * @returns {Promise<T>}
   */
  run(fn, label = 'telegram-write') {
    this._depth += 1;
    const result = this._tail.then(() => this._execute(fn, label));
    // The chain must continue even when a task fails, otherwise one bad upload
    // would stall every later write behind a rejected promise.
    this._tail = result.then(
      () => {},
      () => {},
    );
    return result.finally(() => {
      this._depth -= 1;
    });
  }

  async _execute(fn, label) {
    for (let attempt = 0; ; attempt += 1) {
      // Pace from the *previous completion*, not the previous start, so slow
      // uploads do not let a burst through back-to-back.
      const wait = this._lastFinishedAt + this.minGapMs - Date.now();
      if (wait > 0) await this._sleep(wait);

      try {
        return await fn();
      } catch (error) {
        const seconds = floodWaitSeconds(error);
        if (seconds === null || attempt >= this.maxRetries) throw error;

        this._totalFloodWaits += 1;
        const delayMs = (seconds + 1) * 1000;
        log.warn('telegram flood wait; delaying and retrying once', {
          label,
          seconds,
          delayMs,
          attempt: attempt + 1,
        });
        await this._sleep(delayMs);
      } finally {
        this._lastFinishedAt = Date.now();
      }
    }
  }
}
