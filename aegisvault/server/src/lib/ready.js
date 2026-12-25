/**
 * Lazily-resolved dependencies.
 *
 * On Render's free tier the container is asleep until something wakes it, and
 * the platform kills an instance that does not open its port quickly. Binding
 * the port first is therefore mandatory, which means the app can be serving
 * /ping while the Supabase pool and the MTProto handshake are still opening.
 *
 * These helpers let the routes be written as if the dependency were always
 * present, while the failure mode stays honest: until it resolves, requests get
 * a 503 that names what is missing instead of hanging until Render's proxy
 * times out.
 */
import { HttpError } from './errors.js';

/**
 * Wraps a promise in a proxy that resolves it on first property access.
 *
 * The returned object is safe to pass to code that expects the real thing:
 * every `store.list(...)` becomes `(await promise).list(...)`.
 *
 * @template T
 * @param {Promise<T>} promise
 * @param {string} label human-readable name, used in the 503
 * @returns {T}
 */
export function lazyDependency(promise, label) {
  const settled = { value: null, error: null, done: false };
  promise.then(
    (value) => {
      settled.value = value;
      settled.done = true;
    },
    (error) => {
      settled.error = error;
      settled.done = true;
    },
  );

  /** Resolves the dependency or throws a 503 explaining why it is unavailable. */
  const resolve = async () => {
    if (settled.value) return settled.value;
    if (settled.error) {
      throw new HttpError(
        503,
        `${label} is not available: ${settled.error.message}`,
        { code: 'DEPENDENCY_UNAVAILABLE', dependency: label },
      );
    }
    try {
      return await promise;
    } catch (error) {
      throw new HttpError(
        503,
        `${label} is not available: ${error.message}`,
        { code: 'DEPENDENCY_UNAVAILABLE', dependency: label },
      );
    }
  };

  return new Proxy(
    {},
    {
      get(_target, property) {
        // Awaiting the proxy itself must work too (`await deps.store`).
        if (property === 'then') {
          return (onFulfilled, onRejected) => resolve().then(onFulfilled, onRejected);
        }
        if (property === 'ready') {
          return () => resolve();
        }
        if (typeof property === 'symbol') return undefined;
        // A cheap synchronous probe for `typeof x.method === 'function'` checks
        // that a couple of call sites do; assume any string property exists.
        return async (...args) => {
          const real = await resolve();
          const member = real[property];
          if (typeof member !== 'function') {
            if (args.length === 0) return member;
            throw new HttpError(
              500,
              `${label}.${String(property)} is not a function`,
              { code: 'DEPENDENCY_SHAPE' },
            );
          }
          return member.apply(real, args);
        };
      },
      has() {
        return true;
      },
    },
  );
}

/**
 * Awaits a dependency whether it was injected as a value or a promise.
 *
 * This is what keeps `createApp` usable from both `index.js` (promises) and the
 * tests (plain objects) without a second code path.
 *
 * @template T
 * @param {T | Promise<T> | null | undefined} value
 * @param {string} label
 * @returns {T | object} the value, or a lazy proxy when given a promise
 */
export function resolveDependency(value, label) {
  if (value && typeof value.then === 'function') return lazyDependency(value, label);
  return value;
}
