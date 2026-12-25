/**
 * Write pacing and FLOOD_WAIT recovery.
 *
 * These properties are invisible in normal operation and only matter when a
 * user bulk-uploads: if the queue is wrong, Telegram silently escalates the
 * wait until uploads stop working for hours. The tests therefore assert on
 * ordering, spacing, and the retry budget rather than on throughput.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { FloodQueue, floodWaitSeconds, isFloodWait, DEFAULT_MIN_GAP_MS } from '../src/lib/floodQueue.js';

/** A sleep that records the delay instead of waiting. */
function recordingSleep() {
  const delays = [];
  return {
    delays,
    sleep: async (ms) => {
      delays.push(ms);
    },
  };
}

/** Builds a flood-wait error shaped like teleproto's. */
function floodWait(seconds) {
  const error = new Error(`FLOOD_WAIT_${seconds}`);
  error.seconds = seconds;
  error.errorMessage = `FLOOD_WAIT_${seconds}`;
  return error;
}

describe('floodWaitSeconds', () => {
  test('reads teleproto FloodWaitError.seconds', () => {
    assert.equal(floodWaitSeconds(floodWait(42)), 42);
  });

  test('reads a raw RPC errorMessage', () => {
    assert.equal(floodWaitSeconds({ errorMessage: 'FLOOD_WAIT_7', errorCode: 420 }), 7);
  });

  test('reads a plain Error message', () => {
    // The gateway rethrows non-Error shapes as Error in several paths, so the
    // regex fallback is what keeps those recoverable.
    assert.equal(floodWaitSeconds(new Error('FLOOD_WAIT_120')), 120);
  });

  test('returns null for unrelated failures', () => {
    assert.equal(floodWaitSeconds(new Error('CHANNEL_INVALID')), null);
    assert.equal(floodWaitSeconds(null), null);
    assert.equal(floodWaitSeconds({}), null);
    assert.equal(floodWaitSeconds('FLOOD_WAIT_5'), null, 'strings are not errors');
  });

  test('isFloodWait agrees with the parser', () => {
    assert.equal(isFloodWait(floodWait(3)), true);
    assert.equal(isFloodWait(new Error('nope')), false);
  });
});

describe('FloodQueue', () => {
  test('runs tasks strictly in submission order', async () => {
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    const order = [];
    await Promise.all([
      queue.run(async () => {
        order.push('a');
      }),
      queue.run(async () => {
        order.push('b');
      }),
      queue.run(async () => {
        order.push('c');
      }),
    ]);
    assert.deepEqual(order, ['a', 'b', 'c']);
  });

  test('never runs two writes at once', async () => {
    // The whole point: overlapping writes are what trips flood limits.
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    let active = 0;
    let maxActive = 0;

    const task = async () => {
      active += 1;
      maxActive = Math.max(maxActive, active);
      await new Promise((resolve) => setTimeout(resolve, 5));
      active -= 1;
    };

    await Promise.all([queue.run(task), queue.run(task), queue.run(task)]);
    assert.equal(maxActive, 1, 'writes must be serialised');
  });

  test('sleeps for the gap between consecutive writes', async () => {
    const { delays, sleep } = recordingSleep();
    const queue = new FloodQueue({ minGapMs: 1200, sleep });

    await queue.run(async () => {});
    await queue.run(async () => {});

    // First task has no predecessor, so only the second one waits.
    assert.equal(delays.length, 1, `expected one pacing sleep, got ${JSON.stringify(delays)}`);
    assert.ok(delays[0] > 0, 'gap sleep must be positive');
    assert.ok(delays[0] <= DEFAULT_MIN_GAP_MS, 'gap must not exceed the minimum');
  });

  test('sleeps (seconds + 1) * 1000 on a flood wait, then retries once', async () => {
    const { delays, sleep } = recordingSleep();
    const queue = new FloodQueue({ minGapMs: 0, sleep });

    let attempts = 0;
    const result = await queue.run(async () => {
      attempts += 1;
      if (attempts === 1) throw floodWait(30);
      return 'ok';
    });

    assert.equal(result, 'ok');
    assert.equal(attempts, 2, 'must retry exactly once');
    assert.ok(delays.includes(31_000), `expected a 31 s sleep, got ${JSON.stringify(delays)}`);
    assert.equal(queue.floodWaits, 1);
  });

  test('gives up after one retry rather than retrying forever', async () => {
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    let attempts = 0;

    await assert.rejects(
      () =>
        queue.run(async () => {
          attempts += 1;
          throw floodWait(5);
        }),
      /FLOOD_WAIT_5/,
    );
    assert.equal(attempts, 2, 'one initial attempt plus exactly one retry');
  });

  test('a non-flood error is not retried', async () => {
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    let attempts = 0;

    await assert.rejects(
      () =>
        queue.run(async () => {
          attempts += 1;
          throw new Error('CHANNEL_INVALID');
        }),
      /CHANNEL_INVALID/,
    );
    assert.equal(attempts, 1);
  });

  test('one failed task does not stall the queue', async () => {
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    const first = queue.run(async () => {
      throw new Error('boom');
    });
    const second = queue.run(async () => 'second');

    await assert.rejects(() => first, /boom/);
    assert.equal(await second, 'second', 'the chain must continue past a failure');
  });

  test('depth tracks in-flight work', async () => {
    const queue = new FloodQueue({ minGapMs: 0, sleep: async () => {} });
    assert.equal(queue.depth, 0);
    const running = queue.run(async () => {
      assert.equal(queue.depth, 1);
    });
    await running;
    assert.equal(queue.depth, 0);
  });

  test('median spacing holds across a bulk run', async () => {
    // Real timers here: assert the *shape* of the pacing rather than exact ms.
    const queue = new FloodQueue({ minGapMs: 40, sleep: (ms) => new Promise((r) => setTimeout(r, ms)) });
    const startedAt = Date.now();
    for (let i = 0; i < 3; i += 1) {
      await queue.run(async () => {});
    }
    const elapsed = Date.now() - startedAt;
    // Two gaps of ~40 ms between three writes.
    assert.ok(elapsed >= 70, `expected pacing to dominate, took ${elapsed}ms`);
  });
});
