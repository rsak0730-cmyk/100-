import { defineConfig } from 'vite';

export default defineConfig({
  root: 'app',
  publicDir: '../public',
  base: './',
  build: {
    outDir: '../dist',
    emptyOutDir: true,
    target: 'es2022',
    sourcemap: false,
    chunkSizeWarningLimit: 1500,
    // Two HTML entries: the showroom, and the Liquid Glass demo page. Paths are
    // relative to `root: 'app'`, which Rollup resolves itself — no `node:path`
    // import, so the config still typechecks without @types/node.
    rollupOptions: {
      input: {
        main: 'app/index.html',
        liquidglass: 'app/liquidglass.html',
      },
    },
  },
  server: {
    host: '0.0.0.0',
    port: 5173,
    // The preview proxy forwards the browser's Host header, which is not localhost,
    // and Vite 7 rejects unknown hosts by default (HTTP 403 "Blocked request").
    // `preview` already sets this; the dev server needs it too or the live preview
    // shows nothing but that 403.
    allowedHosts: true,
  },
  preview: {
    host: '0.0.0.0',
    port: 4173,
    allowedHosts: true,
  },
});
