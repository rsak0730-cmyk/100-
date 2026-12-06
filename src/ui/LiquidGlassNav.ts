/**
 * Liquid Glass navigation bar and its control panel.
 *
 * ## The architectural constraint, stated plainly
 *
 * True refraction needs the pixels *behind* the bar. Those pixels are produced by a
 * WebGL canvas that Three.js owns. A DOM element cannot read them: `backdrop-filter`
 * only blurs the flattened composite, and drawing the canvas into a 2D context with
 * `drawImage` would copy it but could not then be re-rendered *into the 3D scene*
 * without a feedback loop.
 *
 * So the glass is not a DOM element at all. It is a pass inside the WebGL canvas:
 *
 *   1. `LiquidGlassPass` captures the scene into a render target, using a camera
 *      whose frustum is narrowed to exactly the bar's rectangle
 *   2. the fragment shader displaces that capture through the lens
 *   3. the result is blitted to the canvas
 *
 * The DOM `.lg-bar` element is therefore *only* an input surface — it provides the
 * layout, the labels, the hit targets and the accessibility tree. It has a fully
 * transparent background so the shader's output shows through. That split is the
 * whole design: HTML for semantics, GPU for optics.
 *
 * The alternative — a separate canvas floating above the page — cannot work,
 * because it would have nothing to sample.
 */

import * as THREE from "three";
import { LiquidGlassPass, DEFAULT_GLASS_PARAMS, type GlassParams } from "../engine/LiquidGlassPass";
import { LiquidPill } from "../ui/LiquidPill";

export interface LiquidGlassNavOptions {
  /** The WebGL canvas whose pixels are the background. */
  canvas: THREE.WebGLRenderer;
  /** Called to draw the scene into the currently bound target. */
  drawScene: (target: THREE.WebGLRenderTarget | null) => void;
  /** The camera whose frustum is narrowed for the capture pass. */
  configureCaptureCamera: () => void;
  /** Restores the camera after the capture pass. */
  restoreCamera: () => void;
}

const TABS = ["Showroom", "Explore", "Lighting", "Environment", "Settings"] as const;

export class LiquidGlassNav {
  private readonly pass: LiquidGlassPass;
  private readonly pill: LiquidPill;
  private readonly opts: LiquidGlassNavOptions;

  private readonly bar: HTMLElement;
  private readonly pillCanvas: HTMLCanvasElement;
  private readonly buttons: HTMLButtonElement[] = [];

  private activeIndex = 0;
  private rafId = 0;
  private resizeObserver: ResizeObserver | null = null;

  constructor(host: HTMLElement, opts: LiquidGlassNavOptions) {
    this.opts = opts;
    this.pass = new LiquidGlassPass(opts.canvas);

    const root = document.createElement("div");
    root.className = "lg-nav";
    root.innerHTML = `
      <div class="lg-bar" role="tablist" aria-label="Showroom sections">
        <canvas class="lg-pill" aria-hidden="true"></canvas>
        ${TABS.map(
          (label, i) => `
          <button class="lg-tab${i === 0 ? " is-active" : ""}" role="tab"
                  aria-selected="${i === 0}" data-index="${i}">
            <span>${label}</span>
          </button>`,
        ).join("")}
        <button class="lg-gear" aria-label="Glass parameters" aria-expanded="false">⚙</button>
      </div>
      <div class="lg-panel" hidden aria-label="Liquid glass parameters">
        <div class="lg-panel__head"><strong>Liquid glass</strong><button class="lg-panel__close" aria-label="Close">×</button></div>
        <label>Refraction Depth<input type="range" name="refractionDepth" min="2" max="70" step="1" value="${DEFAULT_GLASS_PARAMS.refractionDepth}"><output></output></label>
        <label>Refraction Strength<input type="range" name="refractionStrength" min="0" max="4" step="0.05" value="${DEFAULT_GLASS_PARAMS.refractionStrength}"><output></output></label>
        <label>Chromatic Split<input type="range" name="chromaticSplit" min="0" max="0.15" step="0.005" value="${DEFAULT_GLASS_PARAMS.chromaticSplit}"><output></output></label>
        <label>Rim Light<input type="range" name="rimLight" min="0" max="2" step="0.05" value="${DEFAULT_GLASS_PARAMS.rimLight}"><output></output></label>
        <label>Blur Intensity<input type="range" name="blurIntensity" min="0" max="1" step="0.02" value="${DEFAULT_GLASS_PARAMS.blurIntensity}"><output></output></label>
        <label>Colour Vibrancy<input type="range" name="vibrancy" min="0.4" max="1.8" step="0.02" value="${DEFAULT_GLASS_PARAMS.vibrancy}"><output></output></label>
        <label>Surface Tint<input type="range" name="shadow" min="0" max="1.5" step="0.02" value="${DEFAULT_GLASS_PARAMS.shadow}"><output></output></label>
        <label>Depth &amp; Shadow<input type="range" name="specular" min="0" max="2" step="0.05" value="${DEFAULT_GLASS_PARAMS.specular}"><output></output></label>
      </div>`;
    host.append(root);

    this.bar = root.querySelector(".lg-bar") as HTMLElement;
    this.pillCanvas = root.querySelector(".lg-pill") as HTMLCanvasElement;
    this.pill = new LiquidPill(this.pillCanvas, { colour: "rgba(120, 200, 255, 0.32)" });

    root.querySelectorAll<HTMLButtonElement>(".lg-tab").forEach((btn) => {
      this.buttons.push(btn);
      btn.addEventListener("click", () => this.select(Number(btn.dataset.index)));
    });

    this.wirePanel(root);
    this.observeResize();
    this.select(0, true);
  }

  private wirePanel(root: HTMLElement): void {
    const gear = root.querySelector(".lg-gear") as HTMLButtonElement;
    const panel = root.querySelector(".lg-panel") as HTMLElement;
    const close = root.querySelector(".lg-panel__close") as HTMLButtonElement;

    gear.addEventListener("click", () => {
      const open = panel.hidden;
      panel.hidden = !open;
      gear.setAttribute("aria-expanded", String(open));
    });
    close.addEventListener("click", () => {
      panel.hidden = true;
      gear.setAttribute("aria-expanded", "false");
    });

    // Every control writes straight into the pass. There is no debounce: the point
    // is that the GPU output changes on the same frame as the drag.
    panel.querySelectorAll<HTMLInputElement>("input[type=range]").forEach((input) => {
      const output = input.parentElement?.querySelector("output");
      const key = input.name as keyof GlassParams;
      const sync = () => {
        const value = Number(input.value);
        if (output) output.textContent = input.step.includes(".") ? value.toFixed(2) : String(value);
        if (key === "radius" || key === "tint") return;
        this.pass.setParams({ [key]: value } as Partial<GlassParams>);
      };
      input.addEventListener("input", sync);
      sync();
    });
  }

  private observeResize(): void {
    const relayout = () => this.layoutPill();
    this.resizeObserver = new ResizeObserver(relayout);
    this.resizeObserver.observe(this.bar);
    window.addEventListener("resize", relayout);
  }

  /** Places the pill over the active tab using real layout, not hard-coded widths. */
  private layoutPill(immediate = false): void {
    const active = this.buttons[this.activeIndex];
    if (!active) return;
    const barRect = this.bar.getBoundingClientRect();
    const btnRect = active.getBoundingClientRect();
    const inset = 5;
    this.pill.resize(barRect.width, barRect.height, devicePixelRatio);
    this.pill.moveTo(
      btnRect.left - barRect.left - inset,
      btnRect.width + inset * 2,
      immediate,
    );
  }

  select(index: number, immediate = false): void {
    this.activeIndex = index;
    this.buttons.forEach((btn, i) => {
      const active = i === index;
      btn.classList.toggle("is-active", active);
      btn.setAttribute("aria-selected", String(active));
    });
    this.layoutPill(immediate);
  }

  /** Current pill geometry, for the validation harness. */
  get pillShape(): { x: number; width: number; stretch: number } {
    return this.pill.shape;
  }

  get glassParams(): Readonly<GlassParams> {
    return this.pass.getParams();
  }

  /** Programmatic parameter write, used by the validation harness. */
  setGlassParams(params: Partial<GlassParams>): void {
    this.pass.setParams(params);
  }

  /** Drives the optical pass for one frame. Call instead of a plain render. */
  render(destination: THREE.WebGLRenderTarget | null = null): void {
    const rect = this.bar.getBoundingClientRect();
    const canvasRect = this.opts.canvas.domElement.getBoundingClientRect();

    this.pass.setRect({
      x: rect.left - canvasRect.left,
      y: rect.top - canvasRect.top,
      width: rect.width,
      height: rect.height,
    });
    this.pass.setSize(canvasRect.width, canvasRect.height, devicePixelRatio);

    this.pass.render(() => {
      this.opts.configureCaptureCamera();
      this.opts.drawScene(null);
      this.opts.restoreCamera();
    }, destination);
  }

  resize(): void {
    this.layoutPill(true);
  }

  dispose(): void {
    cancelAnimationFrame(this.rafId);
    this.resizeObserver?.disconnect();
    this.pass.dispose();
    this.pill.dispose();
  }
}
