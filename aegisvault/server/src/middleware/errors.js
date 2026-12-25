/**
 * Central error handling: JSON-only responses, no stack traces in production.
 */
import multer from 'multer';
import { logger, errorContext } from '../lib/logger.js';
import { publicDetails, toHttpError } from '../lib/errors.js';

const log = logger.child({ mod: 'http' });

export function notFoundHandler(req, res) {
  res.status(404).json({
    error: { message: `No route for ${req.method} ${req.path}`, code: 'NOT_FOUND' },
  });
}

export function errorHandler(error, req, res, next) {
  if (res.headersSent) {
    // The stream already started; the only safe thing left is to drop the socket.
    log.error('error after response started, destroying socket', {
      path: req.path,
      ...errorContext(error),
    });
    res.destroy(error);
    return;
  }

  if (error instanceof multer.MulterError) {
    const status = error.code === 'LIMIT_FILE_SIZE' ? 413 : 400;
    log.warn('multer rejected an upload', { code: error.code, path: req.path });
    res.status(status).json({ error: { message: error.message, code: error.code } });
    return;
  }

  const httpError = toHttpError(error);
  const level = httpError.status >= 500 ? 'error' : 'warn';
  log[level]('request failed', {
    method: req.method,
    path: req.path,
    status: httpError.status,
    ...errorContext(error),
  });

  res.status(httpError.status).json({
    error: {
      message: httpError.message,
      ...publicDetails(httpError.details),
    },
  });
  if (next) next;
}
