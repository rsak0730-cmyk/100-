/**
 * Tiny dependency-free structured logger.
 *
 * Render's log viewer is line based, so every record is emitted as a single
 * line of JSON (or a human friendly line when LOG_LEVEL=debug locally).
 */
const LEVELS = { debug: 10, info: 20, warn: 30, error: 40, silent: 100 };

const configured = String(process.env.LOG_LEVEL || 'info').toLowerCase();
const threshold = LEVELS[configured] ?? LEVELS.info;

function emit(level, message, context) {
  if (LEVELS[level] < threshold) return;
  const record = {
    ts: new Date().toISOString(),
    level,
    msg: message,
    ...(context ?? {}),
  };
  const line = JSON.stringify(record);
  if (level === 'error') console.error(line);
  else if (level === 'warn') console.warn(line);
  else console.log(line);
}

export const logger = {
  debug: (msg, ctx) => emit('debug', msg, ctx),
  info: (msg, ctx) => emit('info', msg, ctx),
  warn: (msg, ctx) => emit('warn', msg, ctx),
  error: (msg, ctx) => emit('error', msg, ctx),
  /** Returns a child logger that always attaches `bindings`. */
  child(bindings) {
    return {
      debug: (msg, ctx) => emit('debug', msg, { ...bindings, ...ctx }),
      info: (msg, ctx) => emit('info', msg, { ...bindings, ...ctx }),
      warn: (msg, ctx) => emit('warn', msg, { ...bindings, ...ctx }),
      error: (msg, ctx) => emit('error', msg, { ...bindings, ...ctx }),
      child: (more) => logger.child({ ...bindings, ...more }),
    };
  },
};

/** Serialises an Error (or anything else) into log-safe fields. */
export function errorContext(error) {
  if (!error) return {};
  if (error instanceof Error) {
    return {
      error: error.name,
      message: error.message,
      ...(error.status ? { status: error.status } : {}),
      ...(error.code ? { code: String(error.code) } : {}),
      ...(error.stack ? { stack: error.stack.split('\n').slice(0, 6).join(' | ') } : {}),
    };
  }
  return { message: String(error) };
}
