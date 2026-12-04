/** Small async helpers used across the service. */

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Runs `fn` with exponential backoff. Only retries when `shouldRetry`
 * returns true for the thrown error.
 */
export async function withRetry(fn, options = {}) {
  const {
    attempts = 3,
    baseDelayMs = 400,
    maxDelayMs = 8000,
    shouldRetry = () => true,
    onRetry,
  } = options;

  let lastError;
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    try {
      return await fn(attempt);
    } catch (error) {
      lastError = error;
      if (attempt === attempts || !shouldRetry(error)) throw error;
      const delay = Math.min(baseDelayMs * 2 ** (attempt - 1), maxDelayMs);
      if (onRetry) onRetry(error, attempt, delay);
      await sleep(delay);
    }
  }
  throw lastError;
}

/**
 * Bounded concurrency gate. Used to protect the 512 MB free Render instance
 * from many simultaneous Telegram range downloads.
 */
export class ConcurrencyGate {
  constructor(limit, { queueTimeoutMs = 30000, name = 'gate' } = {}) {
    this.limit = Math.max(1, limit);
    this.active = 0;
    this.queue = [];
    this.queueTimeoutMs = queueTimeoutMs;
    this.name = name;
  }

  get pending() {
    return this.queue.length;
  }

  /**
   * @param {() => Promise<T>} fn
   * @returns {Promise<T>}
   * @template T
   */
  async run(fn) {
    if (this.active >= this.limit) {
      await new Promise((resolve, reject) => {
        const waiter = { resolve, reject, timer: null };
        waiter.timer = setTimeout(() => {
          const index = this.queue.indexOf(waiter);
          if (index !== -1) this.queue.splice(index, 1);
          const error = new Error(`${this.name} queue timeout`);
          error.code = 'GATE_TIMEOUT';
          reject(error);
        }, this.queueTimeoutMs);
        if (typeof waiter.timer.unref === 'function') waiter.timer.unref();
        this.queue.push(waiter);
      });
    }
    this.active += 1;
    try {
      return await fn();
    } finally {
      this.active -= 1;
      const next = this.queue.shift();
      if (next) {
        clearTimeout(next.timer);
        next.resolve();
      }
    }
  }
}
