/**
 * Liquid pill — the active-tab indicator, as a spring-driven metaball.
 *
 * ## Why not a `border-radius` transition
 *
 * A CSS transition can move a rounded rectangle. It cannot *deform* it. The point
 * of "liquid" is that the shape carries momentum: it stretches along its direction
 * of travel, overshoots, and settles with a wobble whose amplitude depends on the
 * spring's damping ratio. That needs the shape to be a function of two independent
 * spring states — position and scale — sampled every frame.
 *
 * So the pill is a `<canvas>` painted with a metaball field: the union of three
 * circles whose radii are modulated in opposition, which is what makes a liquid
 * body bulge at the leading edge and pinch at the trailing one. Every frame the
 * spring integrates, the field is re-evaluated, and the shape is whatever physics
 * says it should be.
 *
 * The springs are semi-implicit Euler rather than a closed-form curve because the
 * target can change mid-flight: tapping a different tab while the pill is still
 * moving retargets it, and the velocity carries through. A CSS keyframe would
 * restart from zero and read as a snap.
 */

interface Spring {
  value: number;
  velocity: number;
  target: number;
}

function makeSpring(initial = 0): Spring {
  return { value: initial, velocity: 0, target: initial };
}

/**
 * Semi-implicit Euler. Chosen over the analytic solution because it stays stable
 * when the target changes mid-flight and keeps the accumulated velocity, which is
 * the whole reason the pill feels continuous.
 */
function stepSpring(spring: Spring, stiffness: number, damping: number, dt: number): void {
  const force = (spring.target - spring.value) * stiffness;
  spring.velocity += force * dt;
  spring.velocity *= Math.exp(-damping * dt);
  spring.value += spring.velocity * dt;
}

export interface LiquidPillOptions {
  /** Spring stiffness. Higher snaps faster. */
  stiffness?: number;
  /** Damping coefficient. Lower oscillates more. */
  damping?: number;
  /** Extra stretch along the direction of travel, in CSS pixels per px/ms. */
  stretch?: number;
  /** Tint of the pill, as a CSS colour. */
  colour?: string;
}

export class LiquidPill {
  private readonly canvas: HTMLCanvasElement;
  private readonly ctx: CanvasRenderingContext2D;
  private readonly options: Required<LiquidPillOptions>;

  private readonly x = makeSpring();
  private readonly width = makeSpring(0);
  private readonly stretchAmount = makeSpring(0);

  private height = 0;
  private dpr = 1;
  private lastTime = 0;
  private buffer: HTMLCanvasElement | null = null;
  private running = false;
  private hasSettled = false;

  constructor(canvas: HTMLCanvasElement, options: LiquidPillOptions = {}) {
    this.canvas = canvas;
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("LiquidPill requires a 2D canvas context");
    this.ctx = ctx;
    this.options = {
      stiffness: options.stiffness ?? 220,
      damping: options.damping ?? 13,
      stretch: options.stretch ?? 0.55,
      colour: options.colour ?? "rgba(56, 189, 248, 0.35)",
    };
  }

  /** Sizes the backing store to the CSS box at the device pixel ratio. */
  resize(width: number, height: number, dpr: number): void {
    this.dpr = Math.max(1, Math.min(dpr, 3));
    this.height = height;
    this.canvas.width = Math.max(1, Math.round(width * this.dpr));
    this.canvas.height = Math.max(1, Math.round(height * this.dpr));
    this.canvas.style.width = `${width}px`;
    this.canvas.style.height = `${height}px`;
  }

  /**
   * Moves the pill to a tab. `immediate` places it with no animation, which is
   * what first paint and a resize need — an animated entrance on load reads as a
   * glitch, not as liquid.
   */
  moveTo(x: number, width: number, immediate = false): void {
    if (immediate) {
      this.x.value = x;
      this.x.velocity = 0;
      this.x.target = x;
      this.width.value = width;
      this.width.velocity = 0;
      this.width.target = width;
      this.stretchAmount.value = 0;
      this.stretchAmount.velocity = 0;
      this.draw();
      return;
    }

    this.x.target = x;
    this.width.target = width;
    this.start();
  }

  private start(): void {
    if (this.running) return;
    this.running = true;
    this.hasSettled = false;
    this.lastTime = performance.now();
    requestAnimationFrame(this.tick);
  }

  private tick = (now: number): void => {
    // Clamp dt: a backgrounded tab can hand us a multi-second delta, which would
    // make the integrator explode.
    const dt = Math.min((now - this.lastTime) / 1000, 1 / 30);
    this.lastTime = now;

    const prevX = this.x.value;
    stepSpring(this.x, this.options.stiffness, this.options.damping, dt);
    stepSpring(this.width, this.options.stiffness, this.options.damping, dt);

    // Stretch is driven by how fast the pill is actually travelling, so it bulges
    // during the move and recovers as it arrives.
    const speedPxPerSec = Math.abs(this.x.value - prevX) / Math.max(dt, 1e-4);
    this.stretchAmount.target = Math.min(speedPxPerSec * this.options.stretch * 0.0006, 0.28);
    stepSpring(this.stretchAmount, 90, 11, dt);

    this.draw();

    const settled =
      Math.abs(this.x.value - this.x.target) < 0.12 &&
      Math.abs(this.x.velocity) < 1.2 &&
      Math.abs(this.width.value - this.width.target) < 0.12 &&
      Math.abs(this.stretchAmount.value) < 0.002;

    if (settled) {
      this.x.value = this.x.target;
      this.width.value = this.width.target;
      this.stretchAmount.value = 0;
      this.draw();
      this.running = false;
      this.hasSettled = true;
      return;
    }
    requestAnimationFrame(this.tick);
  };

  get settled(): boolean {
    return this.hasSettled;
  }

  /** Current shape, exposed so tests can assert on the deformation. */
  get shape(): { x: number; width: number; stretch: number } {
    return {
      x: this.x.value,
      width: this.width.value,
      stretch: this.stretchAmount.value,
    };
  }

  /**
   * Paints the metaball field onto an offscreen buffer, then thresholds it.
   *
   * Drawing three filled circles and counting on alpha accumulation does not merge
   * them — at full opacity they simply overlap and you see three discs, which is
   * what the first version did. A metaball needs a *scalar field* summed over
   * distance and then cut at an isocontour: where two lobes are close their fields
   * add, the contour bulges, and the union becomes one body with a concave waist.
   *
   * The field is 1/r^2 per lobe, accumulated per pixel, thresholded. That is cheap
   * enough at this size (a 760x62 strip) and produces the surface-tension look that
   * a rounded rectangle cannot.
   */
  private draw(): void {
    const { ctx } = this;
    const w = this.canvas.width;
    const h = this.canvas.height;
    if (w < 2 || h < 2) return;
    ctx.clearRect(0, 0, w, h);

    const scale = this.dpr;
    const height = this.height * scale;
    const stretch = this.stretchAmount.value;
    const baseWidth = Math.max(this.width.value * scale, height);
    const x = this.x.value * scale;
    const centreY = height / 2;
    const radius = height / 2;

    // Leading lobe grows, trailing lobe shrinks by the same factor, so the body
    // stretches instead of inflating.
    const leading = 1 + stretch;
    const trailing = 1 - stretch * 0.85;

    const lobes: Array<[number, number]> = [
      [x + baseWidth * 0.2, radius * trailing],
      [x + baseWidth * 0.5, radius],
      [x + baseWidth * 0.8, radius * leading],
    ];

    // Work on a bounded strip, not the whole canvas, to keep the per-pixel loop
    // small: only the region the lobes can possibly reach.
    const minX = Math.max(0, Math.floor(x - 2));
    const maxX = Math.min(w, Math.ceil(x + baseWidth + 2));
    const bw = maxX - minX;
    if (bw <= 0) return;

    const buffer = this.ensureBuffer(bw, h);
    const image = buffer.getContext("2d")!;
    const pixels = image.createImageData(bw, h);
    const data = pixels.data;

    const THRESHOLD = 1.0;

    for (const [cx, r] of lobes) {
      const rr = Math.max(r, 0.5);
      const reach = rr * 2.1;
      const fromX = Math.max(0, Math.floor(cx - reach));
      const toX = Math.min(bw, Math.ceil(cx + reach));
      const fromY = Math.max(0, Math.floor(centreY - reach));
      const toY = Math.min(h, Math.ceil(centreY + reach));

      for (let py = fromY; py < toY; py++) {
        for (let px = fromX; px < toX; px++) {
          const dx = px + minX - cx;
          const dy = py - centreY;
          const distSq = dx * dx + dy * dy;
          // A capsule-shaped core keeps the visual radius close to `rr` while the
          // 1/r^2 tail does the merging, so the field does not balloon.
          const core = Math.max(distSq - rr * rr * 0.35, 1);
          const field = (rr * rr) / core;
          const i = (py * bw + px) * 4;
          data[i + 3] = Math.min(255, data[i + 3] + field * 90);
        }
      }
    }

    // Threshold into a hard surface with a 1px soft edge so it does not alias.
    for (let i = 0; i < data.length; i += 4) {
      const a = data[i + 3] / 255;
      const shaped = Math.min(1, Math.max(0, (a - THRESHOLD * 0.55) * 3.2));
      data[i] = 120;
      data[i + 1] = 200;
      data[i + 2] = 255;
      data[i + 3] = Math.round(shaped * 255 * 0.42);
    }
    image.putImageData(pixels, 0, 0);
    ctx.drawImage(buffer, 0, 0, bw, h, minX, 0, bw, h);
  }

  /** Lazily-created scratch canvas for the field, resized on demand. */
  private ensureBuffer(w: number, h: number): HTMLCanvasElement {
    if (!this.buffer) this.buffer = document.createElement("canvas");
    if (this.buffer.width !== w || this.buffer.height !== h) {
      this.buffer.width = w;
      this.buffer.height = h;
    }
    return this.buffer;
  }

  dispose(): void {
    this.running = false;
  }
}
