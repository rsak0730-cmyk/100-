/**
 * Liquid Glass demo — a vivid, continuously moving scene behind the bar.
 *
 * The scene is deliberately high-frequency: hard-edged stripes, a bright ring and a
 * row of coloured blocks. Those are the shapes that make refraction *legible*. A
 * blur would smooth them; a lens visibly bends them, and the bend tracks the camera
 * as it orbits. That is the property the acceptance criteria ask to see, so the
 * background is built to show it rather than to look attractive.
 *
 * Exposes `window.__glass` for the validation harness.
 */

import * as THREE from "three";
import { LiquidGlassNav } from "./ui/LiquidGlassNav";
import type { GlassParams } from "./engine/LiquidGlassPass";

const host = document.getElementById("canvas") as HTMLElement;

const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: false });
renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
renderer.setSize(host.clientWidth, host.clientHeight);
renderer.setClearColor(0x05080c, 1);
host.append(renderer.domElement);

const scene = new THREE.Scene();
const camera = new THREE.PerspectiveCamera(
  45,
  host.clientWidth / Math.max(host.clientHeight, 1),
  0.1,
  100,
);
camera.position.set(0, 0, 6);

// ---- the test pattern -------------------------------------------------------
// High-contrast vertical stripes: the reference for "can I see displacement".
const stripeTexture = (() => {
  const size = 256;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d")!;
  for (let i = 0; i < 16; i++) {
    ctx.fillStyle = i % 2 === 0 ? "#f7fbff" : "#0a1a2b";
    ctx.fillRect((i * size) / 16, 0, size / 16, size);
  }
  const tex = new THREE.CanvasTexture(canvas);
  tex.wrapS = THREE.RepeatWrapping;
  tex.wrapT = THREE.RepeatWrapping;
  tex.repeat.set(6, 6);
  return tex;
})();

const backdrop = new THREE.Mesh(
  new THREE.PlaneGeometry(26, 16),
  new THREE.MeshBasicMaterial({ map: stripeTexture }),
);
backdrop.position.z = -6;
scene.add(backdrop);

// A bright torus whose rim is the clearest test of edge displacement.
const ring = new THREE.Mesh(
  new THREE.TorusGeometry(2.2, 0.56, 32, 96),
  new THREE.MeshBasicMaterial({ color: 0x38bdf8 }),
);
ring.position.set(0, 0.35, -2);
scene.add(ring);

// Coloured blocks: chromatic dispersion shows up on sharp colour boundaries.
const colours = [0xff3b6b, 0xffc23b, 0x3bffb0, 0x7b5cff];
colours.forEach((c, i) => {
  const block = new THREE.Mesh(
    new THREE.BoxGeometry(0.9, 1.7, 0.4),
    new THREE.MeshBasicMaterial({ color: c }),
  );
  block.position.set(-4.2 + i * 2.8, -1.9, -3.2);
  block.userData.spin = 0.35 + i * 0.12;
  scene.add(block);
});

const blocks: THREE.Mesh[] = [];
scene.traverse((o) => {
  if ((o as THREE.Mesh).userData?.spin) blocks.push(o as THREE.Mesh);
});

// ---- the glass bar ----------------------------------------------------------
const nav = new LiquidGlassNav(document.body, {
  canvas: renderer,
  drawScene: () => renderer.render(scene, camera),
  // The capture renders the same scene from the same camera. The render target's
  // dimensions crop it to the bar's slice, which is exactly the region the glass
  // covers — no camera changes needed, and none wanted: changing the aspect here
  // squeezed the world into the bar and produced a compressed copy of the scene
  // instead of the pixels behind the glass.
  configureCaptureCamera: () => {},
  restoreCamera: () => {},
});

// ---- loop -------------------------------------------------------------------
const clock = new THREE.Clock();
let nudge = 0;
let frames = 0;
let slowFrames = 0;

function frame(): void {
  const t = clock.getElapsedTime();

  // Continuous motion: orbiting the whole rig means the pixels behind the bar
  // change every frame, which is what proves the refraction is live. `nudge` is a
  // harness-controlled offset on top of it.
  scene.rotation.y = Math.sin(t * 0.28 + nudge) * 0.35;
  ring.rotation.x = t * 0.4;
  ring.rotation.y = t * 0.25;
  for (const b of blocks) b.rotation.y = t * (b.userData.spin as number);

  const start = performance.now();
  nav.render(null);
  const ms = performance.now() - start;
  frames++;
  if (ms > 40) slowFrames++;

  requestAnimationFrame(frame);
}

function onResize(): void {
  renderer.setSize(host.clientWidth, host.clientHeight);
  camera.aspect = host.clientWidth / Math.max(host.clientHeight, 1);
  camera.updateProjectionMatrix();
  nav.resize();
}
window.addEventListener("resize", onResize);

nav.resize();
requestAnimationFrame(frame);

// ---- harness surface --------------------------------------------------------
// The validation harness drives the real object, not a mock: it sets uniforms
// through the same path the panel uses and reads the actual pill springs.
Object.assign(window as unknown as Record<string, unknown>, {
  __glass: {
    setParams: (p: Partial<GlassParams>) => nav.setGlassParams(p),
    params: () => nav.glassParams,
    pill: () => nav.pillShape,
    select: (i: number) => nav.select(i),
    frames: () => frames,
    slowFrames: () => slowFrames,
    // Advances the world by a fixed amount instead of by wall-clock time, so the
    // "does the refraction follow the background" check is deterministic rather
    // than racing the animation.
    nudge: () => {
      nudge += 0.35;
    },
  },
});
