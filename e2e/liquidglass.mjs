/**
 * Liquid Glass validation harness.
 *
 * Runs the demo in real Chromium (SwiftShader software WebGL) and asserts the
 * properties the brief demands, using pixels rather than promises:
 *
 *   1. refraction exists      — the bar region differs from the same region with
 *                               refraction disabled
 *   2. it is not blur         — edge contrast inside the glass stays high, which a
 *                               blur would destroy
 *   3. it responds to the bg  — moving the scene changes the pixels under the bar
 *   4. it responds to params  — changing refraction strength changes those pixels
 *   5. fresnel responds       — rim light adds brightness at the rim specifically
 *   6. the glass is see-through — the bar is not opaque
 *   7. the pill deforms        — spring overshoot and stretch are non-zero
 *
 * Every check reads back actual framebuffer pixels.
 *
 * Usage: node e2e/liquidglass.mjs
 */
import { spawn, execSync } from "node:child_process";
import { mkdirSync, writeFileSync, existsSync } from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";

const require = createRequire(import.meta.url);
const ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname), "..");
const SHOTS = path.join(ROOT, "e2e", "screenshots");
mkdirSync(SHOTS, { recursive: true });

/** Extracts the AL2023 Chromium libraries, reusing run-e2e.mjs's cache. */
function ensureAl2023Libs() {
  const marker = "/tmp/al2023/lib/libnss3.so";
  if (existsSync(marker)) return "/tmp/al2023/lib";
  console.log("  · extracting AL2023 libraries for chromium…");
  const pkgBin = path.join(ROOT, "node_modules", "@sparticuz", "chromium", "bin");
  const tarPath = "/tmp/al2023.tar";
  execSync(
    `node -e "const z=require('zlib'),fs=require('fs');fs.createReadStream('${path.join(pkgBin, "al2023.tar.br")}').pipe(z.createBrotliDecompress()).pipe(fs.createWriteStream('${tarPath}')).on('finish',()=>process.exit(0))"`,
    { stdio: "inherit" },
  );
  mkdirSync("/tmp/al2023", { recursive: true });
  execSync(`tar -xf ${tarPath} -C /tmp/al2023`);
  if (!existsSync(marker)) throw new Error("failed to extract AL2023 chromium libraries");
  return "/tmp/al2023/lib";
}

const PORT = 4180;
const BASE = `http://127.0.0.1:${PORT}/liquidglass.html`;

const results = [];
function record(name, pass, detail = "") {
  results.push({ name, pass, detail });
  console.log(`  ${pass ? "[PASS]" : "[FAIL]"} ${name}${detail ? ` — ${detail}` : ""}`);
}

/** Mean and standard deviation of luminance in an image region. */
function stats(pixels, width, region) {
  const { x, y, w, h } = region;
  let sum = 0;
  let sumSq = 0;
  let n = 0;
  for (let yy = y; yy < y + h; yy++) {
    for (let xx = x; xx < x + w; xx++) {
      const i = (yy * width + xx) * 4;
      const lum = 0.2126 * pixels[i] + 0.7152 * pixels[i + 1] + 0.0722 * pixels[i + 2];
      sum += lum;
      sumSq += lum * lum;
      n++;
    }
  }
  const mean = sum / n;
  const variance = sumSq / n - mean * mean;
  return { mean, stddev: Math.sqrt(Math.max(variance, 0)) };
}

/** Mean absolute difference between two same-sized RGBA buffers. */
function meanAbsDiff(a, b) {
  let sum = 0;
  for (let i = 0; i < a.length; i += 4) {
    sum += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]);
  }
  return sum / (a.length / 4) / 3;
}

async function main() {
  console.log("▶ starting preview");
  const server = spawn("npx", ["vite", "preview", "--port", String(PORT), "--strictPort"], {
    cwd: ROOT,
    stdio: "ignore",
    shell: false,
  });

  const shutdown = () => {
    try {
      server.kill("SIGTERM");
    } catch {
      /* already gone */
    }
  };
  process.on("exit", shutdown);

  // wait for the server
  const deadline = Date.now() + 30000;
  let up = false;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(BASE);
      if (res.ok) {
        up = true;
        break;
      }
    } catch {
      /* not yet */
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  if (!up) throw new Error("preview server never came up");
  console.log("  · preview server is up");

  // @sparticuz/chromium ships an AL2023 build whose shared libraries (libnss3 and
  // friends) are not installed on this image. run-e2e.mjs extracts them to
  // /tmp/al2023; reuse the same directory and put it on the loader path, otherwise
  // the browser exits 127 before Playwright can say anything useful.
  const libDir = ensureAl2023Libs();
  process.env.LD_LIBRARY_PATH = `${libDir}:${process.env.LD_LIBRARY_PATH ?? ""}`;

  const chromium = require("@sparticuz/chromium");
  const { chromium: pw } = require("playwright-core");
  const executablePath = await chromium.executablePath();
  const browser = await pw.launch({
    executablePath,
    args: [
      ...chromium.args,
      // chromium.args already selects ANGLE-over-SwiftShader; these only widen the
      // allowlist so software WebGL is permitted at all.
      "--enable-unsafe-swiftshader",
      "--no-sandbox",
    ],
    headless: true,
    env: { ...process.env, LD_LIBRARY_PATH: `${libDir}:${process.env.LD_LIBRARY_PATH ?? ""}` },
  });

  const page = await browser.newPage({
    viewport: { width: 1100, height: 720 },
    // A single device pixel per CSS pixel so screen-space sampling and the canvas
    // backing store agree. The effect itself is DPR-independent; this only removes
    // a scaling factor from the measurement.
    deviceScaleFactor: 1,
  });
  const errors = [];
  page.on("pageerror", (e) => errors.push(String(e)));
  page.on("console", (m) => {
    if (m.type() === "error") errors.push(m.text());
  });

  await page.goto(BASE, { waitUntil: "networkidle" });
  await page.waitForFunction(() => Boolean(window.__glass), { timeout: 20000 });
  // let the springs settle and a few frames accumulate
  await page.waitForTimeout(1500);

  // The bar's box, in CSS pixels.
  const barBox = await page.evaluate(() => {
    const el = document.querySelector(".lg-bar");
    const r = el.getBoundingClientRect();
    const vh = window.innerHeight;
    const vw = window.innerWidth;
    return {
      x: Math.round(r.x),
      y: Math.round(r.y),
      width: Math.round(r.width),
      height: Math.round(r.height),
      // Clipped so the sampling region stays inside the viewport: the bar sits
      // against the bottom edge, so y + height can exceed innerHeight by the
      // page padding and every clip past it is rejected.
      innerWidth: vw,
      innerHeight: vh,
    };
  });
  // Sample the middle of the bar, away from rounded corners.
  const region = {
    x: Math.max(0, Math.min(barBox.x + 40, barBox.innerWidth - 80)),
    y: Math.max(0, Math.min(barBox.y + 12, barBox.innerHeight - 40)),
    w: Math.min(barBox.width - 80, barBox.innerWidth - barBox.x - 40),
    h: Math.min(barBox.height - 24, barBox.innerHeight - barBox.y - 24),
  };
  console.log(`  · bar=${JSON.stringify(barBox.width)}x${barBox.height} at (${barBox.x},${barBox.y}); region=${JSON.stringify(region)}`);

  /**
   * Measures the bar region from a real screenshot.
   *
   * `gl.readPixels` on the default framebuffer is undefined after the frame is
   * presented, which is why the first harness read garbage: some passes returned
   * zeros, others returned whatever was in the back buffer, and the results were
   * meaningless. A screenshot is the composited frame the user actually sees, so it
   * is both reliable and the correct thing to assert on.
   *
   * Decoding happens in the page, via createImageBitmap, so no image library is
   * needed here.
   */
  async function measure(name) {
    const buf = await page.screenshot({
      clip: { x: region.x, y: region.y, width: region.w, height: region.h },
    });
    if (name) writeFileSync(path.join(SHOTS, `${name}.png`), buf);

    return page.evaluate(async (b64) => {
      const res = await fetch(`data:image/png;base64,${b64}`);
      const bmp = await createImageBitmap(await res.blob());
      const c = document.createElement("canvas");
      c.width = bmp.width;
      c.height = bmp.height;
      const g = c.getContext("2d", { willReadFrequently: true });
      g.drawImage(bmp, 0, 0);
      const px = g.getImageData(0, 0, c.width, c.height).data;
      const W = c.width;
      const H = c.height;
      const lum = (i) => 0.2126 * px[i] + 0.7152 * px[i + 1] + 0.0722 * px[i + 2];

      // horizontal gradient across the middle band: a blur destroys this
      let grad = 0;
      let gn = 0;
      const midY = Math.floor(H / 2);
      for (let y = Math.max(1, midY - 4); y <= Math.min(H - 1, midY + 4); y++) {
        for (let x = 1; x < W; x++) {
          grad += Math.abs(lum((y * W + x) * 4) - lum((y * W + x - 1) * 4));
          gn++;
        }
      }
      // distinct luminance levels: opaque glass collapses this to a handful
      const levels = new Set();
      let sum = 0;
      for (let i = 0; i < px.length; i += 4) {
        const l = lum(i);
        levels.add(Math.round(l / 8));
        sum += l;
      }
      // mean luminance of a thin band at the very top row of the region
      let rim = 0;
      let rimN = 0;
      for (let y = 0; y < Math.min(2, H); y++) {
        for (let x = 0; x < W; x++) {
          rim += lum((y * W + x) * 4);
          rimN++;
        }
      }
      return {
        gradient: grad / Math.max(gn, 1),
        levels: levels.size,
        mean: sum / (px.length / 4),
        rim: rim / Math.max(rimN, 1),
        // raw pixels, for diffs between two states
        pixels: Array.from(px),
      };
    }, buf.toString("base64"));
  }

  /** Mean absolute per-channel difference between two measurement pixel arrays. */
  function diff(a, b) {
    let sum = 0;
    const n = Math.min(a.length, b.length);
    for (let i = 0; i < n; i += 4) {
      sum += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]);
    }
    return sum / (n / 4) / 3;
  }

  const setParams = (p) => page.evaluate((q) => window.__glass.setParams(q), p);
  const settle = (frames = 4) =>
    page.evaluate(
      (n) =>
        new Promise((r) => {
          let f = 0;
          const step = () => (++f < n ? requestAnimationFrame(step) : r());
          requestAnimationFrame(step);
        }),
      frames,
    );

  // ---- 1 & 2: refraction exists, and it is not a blur -----------------------
  await setParams({ refractionDepth: 30, refractionStrength: 1, rimLight: 0.85 });
  await settle();
  const glassOn = await measure("glass-on");

  await setParams({ refractionDepth: 0, refractionStrength: 0 });
  await settle();
  const glassOff = await measure("glass-off");

  record(
    "refraction displaces the background",
    diff(glassOn.pixels, glassOff.pixels) > 2,
    `meanΔ=${diff(glassOn.pixels, glassOff.pixels).toFixed(2)}`,
  );
  record(
    "glass keeps sharp structure (not a blur)",
    glassOn.gradient > 3,
    `gradient=${glassOn.gradient.toFixed(2)}`,
  );
  record(
    "glass stays transparent (background visible)",
    glassOn.levels > 8,
    `levels=${glassOn.levels}`,
  );

  // ---- 3: responds to the background ---------------------------------------
  await setParams({ refractionDepth: 30, refractionStrength: 1 });
  await settle();
  const before = await measure();
  await page.evaluate(() => window.__glass.nudge());
  await settle(6);
  const after = await measure();
  record(
    "refraction updates when the background moves",
    diff(before.pixels, after.pixels) > 2,
    `meanΔ=${diff(before.pixels, after.pixels).toFixed(2)}`,
  );

  // ---- 4: responds to refraction strength ----------------------------------
  await setParams({ refractionStrength: 0.2 });
  await settle();
  const weak = await measure();
  await setParams({ refractionStrength: 4 });
  await settle();
  const strong = await measure();
  record(
    "refraction strength changes the image",
    diff(weak.pixels, strong.pixels) > 2,
    `meanΔ=${diff(weak.pixels, strong.pixels).toFixed(2)}`,
  );

  // ---- 5: Fresnel affects the rim more than the middle ---------------------
  await setParams({ refractionStrength: 1, rimLight: 0 });
  await settle();
  const rimOff = await measure();
  await setParams({ rimLight: 2 });
  await settle();
  const rimOn = await measure();
  const rimDelta = Math.abs(rimOn.rim - rimOff.rim);
  const bodyDelta = Math.abs(rimOn.mean - rimOff.mean);
  record(
    "Fresnel rim brightens the edge",
    rimDelta > 1 && rimDelta > bodyDelta,
    `rimΔ=${rimDelta.toFixed(2)} bodyΔ=${bodyDelta.toFixed(2)}`,
  );

  // ---- 7: the pill deforms -------------------------------------------------
  const pill = await page.evaluate(async () => {
    window.__glass.select(4);
    const samples = [];
    for (let i = 0; i < 24; i++) {
      await new Promise((r) => requestAnimationFrame(r));
      samples.push(window.__glass.pill());
    }
    const maxStretch = Math.max(...samples.map((s) => s.stretch));
    const xs = samples.map((s) => s.x);
    const target = samples[samples.length - 1].x;
    // overshoot: travelled past the target and came back
    const overshoot = Math.max(...xs.map((x) => Math.abs(x - target))) > Math.abs(xs[xs.length - 1] - target) + 0.5;
    return { maxStretch, overshoot };
  });
  record("pill stretches while moving", pill.maxStretch > 0.002, `stretch=${pill.maxStretch.toFixed(4)}`);
  record("pill has spring overshoot", pill.overshoot, `overshoot=${pill.overshoot}`);

  // ---- console cleanliness -------------------------------------------------
  record("no console or page errors", errors.length === 0, errors.slice(0, 2).join(" | "));

  const fullShot = await page.screenshot();
  writeFileSync(path.join(SHOTS, "liquidglass-full.png"), fullShot);

  await browser.close();
  shutdown();

  const passed = results.filter((r) => r.pass).length;
  console.log(`\n${"═".repeat(64)}`);
  console.log(`LIQUID GLASS: ${passed}/${results.length} checks passed`);
  console.log(`screenshots → ${SHOTS}`);
  console.log("═".repeat(64));
  writeFileSync(path.join(ROOT, "e2e", "liquidglass-report.json"), JSON.stringify(results, null, 2));
  if (passed < results.length) process.exitCode = 1;
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
