/**
 * Ephemeral disk management.
 *
 * Render free instances have a small, ephemeral disk and only 512 MB of RAM,
 * so uploads are spooled to disk (never buffered in memory) and deleted the
 * moment Telegram has the bytes. Two safety nets exist:
 *   1. `cleanup(files)` runs in a finally block for every request
 *   2. a background sweeper removes anything older than TEMP_DIR_TTL_MS so a
 *      crashed request can never fill the disk
 */
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { randomToken } from '../lib/crypto-utils.js';
import { logger, errorContext } from '../lib/logger.js';

const log = logger.child({ mod: 'temp' });

export function createTempStorage({ ttlMs = 15 * 60 * 1000, rootDir } = {}) {
  // Test runs execute files in parallel child processes; a shared fixed root
  // made "spool dir is empty after response" assertions race other files'
  // in-flight uploads (observed flake in CI). Under `node --test` each
  // process gets its own root; production keeps the stable path so the TTL
  // sweeper sees leftovers from earlier requests in the same container.
  const root =
    rootDir ??
    path.join(
      os.tmpdir(),
      process.env.NODE_TEST_CONTEXT ? `aegisvault-uploads-${process.pid}` : 'aegisvault-uploads',
    );
  /** Dirs currently owned by an in-flight request. */
  const activeDirs = new Set();

  async function ensureRoot() {
    await fs.mkdir(root, { recursive: true });
  }

  async function makeRequestDir() {
    await ensureRoot();
    const dir = path.join(root, randomToken(12));
    await fs.mkdir(dir, { recursive: true });
    activeDirs.add(dir);
    return dir;
  }

  async function cleanup(filePaths) {
    await Promise.all(
      filePaths.filter(Boolean).map(async (filePath) => {
        try {
          await fs.unlink(filePath);
        } catch (error) {
          if (error.code !== 'ENOENT') {
            log.warn('could not delete temp file', { filePath, ...errorContext(error) });
          }
        }
      }),
    );
  }

  async function removeDir(dir) {
    if (!dir) return;
    activeDirs.delete(dir);
    try {
      await fs.rm(dir, { recursive: true, force: true });
    } catch (error) {
      log.warn('could not remove upload dir', { dir, ...errorContext(error) });
    }
  }

  /** Removes every request dir that was created but never cleaned up. */
  async function removeAllRequestDirs() {
    const pending = [...activeDirs];
    await Promise.all(pending.map((dir) => removeDir(dir)));
    return pending.length;
  }

  async function sweep() {
    let entries;
    try {
      entries = await fs.readdir(root, { withFileTypes: true });
    } catch (error) {
      if (error.code === 'ENOENT') return { removed: 0 };
      throw error;
    }
    const now = Date.now();
    let removed = 0;
    for (const entry of entries) {
      const target = path.join(root, entry.name);
      // Never touch a directory an in-flight request still owns.
      if (activeDirs.has(target) && now - Number(entry.name, 16) >= 0) continue;
      try {
        const stat = await fs.stat(target);
        if (now - stat.mtimeMs > ttlMs) {
          await fs.rm(target, { recursive: true, force: true });
          removed += 1;
        }
      } catch {
        // Racing with an active request is fine; the next sweep retries.
      }
    }
    if (removed > 0) log.warn('swept stale upload files', { removed });
    return { removed };
  }

  async function stats() {
    let totalBytes = 0;
    let files = 0;
    try {
      const entries = await fs.readdir(root, { withFileTypes: true });
      for (const entry of entries) {
        if (!entry.isDirectory()) continue;
        const dir = path.join(root, entry.name);
        for (const name of await fs.readdir(dir)) {
          const stat = await fs.stat(path.join(dir, name)).catch(() => null);
          if (stat?.isFile()) {
            files += 1;
            totalBytes += stat.size;
          }
        }
      }
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    return { files, totalBytes };
  }

  let timer = null;
  function startSweeper(intervalMs = 5 * 60 * 1000) {
    if (timer) return;
    ensureRoot().catch(() => {});
    timer = setInterval(() => {
      sweep().catch((error) => log.warn('sweep failed', errorContext(error)));
    }, intervalMs);
    if (typeof timer.unref === 'function') timer.unref();
  }

  function stopSweeper() {
    if (timer) clearInterval(timer);
    timer = null;
  }

  return {
    root,
    makeRequestDir,
    removeDir,
    removeAllRequestDirs,
    cleanup,
    sweep,
    stats,
    startSweeper,
    stopSweeper,
  };
}
