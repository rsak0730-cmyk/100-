/**
 * Process entry point.
 *
 * This exists so that `node index.js` — the start command in render.yaml, and
 * the first thing anyone types when running the service by hand — works from the
 * repository root without knowing about the `src/` layout.
 *
 * The real boot sequence lives in `src/index.js`; deliberately no logic here.
 */
import './src/index.js';
