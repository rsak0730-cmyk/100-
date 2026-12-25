#!/usr/bin/env node
/**
 * Fast CI gate: imports every source module so syntax errors, missing files
 * and broken imports all fail before deployment. Telegram/Supabase clients are
 * created lazily, so importing the modules performs no network I/O.
 */
import { readdir } from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const ROOT = path.resolve(new URL('..', import.meta.url).pathname);
const SKIP = new Set(['src/index.js']); // boots a server + reads env

async function* walk(dir) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const target = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (['node_modules', '.git', 'tests'].includes(entry.name)) continue;
      yield* walk(target);
    } else if (entry.name.endsWith('.js')) {
      yield target;
    }
  }
}

const loaded = [];
for await (const file of walk(path.join(ROOT, 'src'))) {
  const relative = path.relative(ROOT, file);
  if (SKIP.has(relative)) continue;
  await import(pathToFileURL(file).href);
  loaded.push(relative);
}

const scripts = (await readdir(path.join(ROOT, 'scripts'))).filter((name) => name.endsWith('.js') || name.endsWith('.mjs'));
console.log(`OK: imported ${loaded.length} modules (${loaded.length} files), ${scripts.length} helper scripts present.`);
