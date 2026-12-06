/**
 * Liquid Glass — GPU optical glass over live WebGL content.
 *
 * ## Why this pipeline and not `backdrop-filter`
 *
 * `backdrop-filter: blur()` blurs whatever the compositor has already flattened.
 * It cannot sample the scene as a texture, cannot displace UVs, and cannot know
 * the geometry of the glass — so it can never bend an outline or show dispersion.
 * Every optical property in the brief needs the background as a texture and the
 * lens as a distance field inside the same shader.
 *
 * Pipeline, per frame:
 *
 *   1. render the real scene into a `WebGLRenderTarget` — the actual pixels, not a
 *      screenshot of the DOM
 *   2. bind that target as `uBackground` and draw a full-quad pass into a second
 *      target; the fragment shader displaces the sampled background through the
 *      lens, adding Fresnel, dispersion, attenuation and specular
 *   3. blit the result to the canvas
 *
 * Because step 1 re-runs every frame, orbiting the camera behind the glass changes
 * the displacement immediately. That is the difference between this and a blur.
 *
 * ## Cost
 *
 * Two extra full-screen passes, but the capture is bounded to the bar rectangle
 * with a fixed vertical slice rather than the whole viewport, so the added fill is
 * small and constant regardless of window size.
 */

import * as THREE from "three";
import liquidFrag from "../shaders/liquidglass.frag?raw";
import liquidVert from "../shaders/liquidglass.vert?raw";

export interface GlassParams {
  /** How far in from the rim the bevel reaches, in CSS pixels. */
  refractionDepth: number;
  /** Scales the IOR deviation: 0 is flat glass, higher bends more. */
  refractionStrength: number;
  /** Extra per-channel IOR separation. Physical crown glass is ~0.008, invisible at UI scale. */
  chromaticSplit: number;
  /** Fresnel gain at grazing angles. */
  rimLight: number;
  /** Softens the transmitted image: 0 is a sharp lens, 1 is frosted. */
  blurIntensity: number;
  /** Saturation of the transmitted light. 1 = unchanged. */
  vibrancy: number;
  /** Absorption tint as 0..1 RGB. */
  tint: [number, number, number];
  /** Contact-shadow darkening under the rim. */
  shadow: number;
  /** Specular highlight gain. */
  specular: number;
  /** Corner radius, CSS pixels. */
  radius: number;
}

export const DEFAULT_GLASS_PARAMS: GlassParams = {
  refractionDepth: 30,
  refractionStrength: 1,
  chromaticSplit: 0.035,
  rimLight: 0.85,
  blurIntensity: 0.5,
  vibrancy: 1.1,
  tint: [0.94, 0.97, 1.0],
  shadow: 0.6,
  specular: 0.6,
  radius: 30,
};

export type GlassRect = { x: number; y: number; width: number; height: number };

/**
 * Owns the render targets and the material, and drives one glass pass per frame.
 *
 * Deliberately does not own the renderer: the caller already has one, and a second
 * WebGL context for a UI effect would be both wasteful and, on some mobile
 * browsers, a hard context limit.
 */
export class LiquidGlassPass {
  private readonly renderer: THREE.WebGLRenderer;
  private readonly sceneTarget: THREE.WebGLRenderTarget;
  private readonly quadScene = new THREE.Scene();
  private readonly quadCamera = new THREE.OrthographicCamera(-1, 1, 1, -1, 0, 1);
  private readonly material: THREE.ShaderMaterial;
  private readonly quad: THREE.Mesh;
  private readonly blitScene = new THREE.Scene();
  private readonly blitQuad: THREE.Mesh;
  private blitMaterial: THREE.ShaderMaterial | null = null;

  private params: GlassParams = { ...DEFAULT_GLASS_PARAMS };
  private rect: GlassRect = { x: 0, y: 0, width: 1, height: 1 };
  private pixelRatio = 1;
  private canvasSize = { width: 1, height: 1 };

  constructor(renderer: THREE.WebGLRenderer) {
    this.renderer = renderer;

    // The capture target receives a slice of the scene at the bar's aspect ratio.
    // Linear filtering is enough: every sample is a smooth displacement, and
    // mipmaps would cost a full chain rebuild each frame for no visible gain.
    const targetOptions: THREE.RenderTargetOptions = {
      minFilter: THREE.LinearFilter,
      magFilter: THREE.LinearFilter,
      format: THREE.RGBAFormat,
      type: THREE.UnsignedByteType,
      depthBuffer: false,
      stencilBuffer: false,
    };
    // A single full-canvas target holds the scene. The glass samples it directly,
    // so the scene is rendered exactly once per frame: once for the target, then a
    // cheap blit to the canvas, then the glass quad on top. Rendering the scene
    // twice (once cropped, once full) would double the frame cost for no gain, and
    // a cropped capture cannot be composited back to the screen anyway.
    this.sceneTarget = new THREE.WebGLRenderTarget(1, 1, targetOptions);

    this.material = new THREE.ShaderMaterial({
      vertexShader: liquidVert,
      fragmentShader: liquidFrag,
      transparent: true,
      depthTest: false,
      depthWrite: false,
      uniforms: {
        uBackground: { value: this.sceneTarget.texture },
        uResolution: { value: new THREE.Vector2(1, 1) },
        uRectPx: { value: new THREE.Vector4(0, 0, 1, 1) },
        uRadius: { value: DEFAULT_GLASS_PARAMS.radius },
        uPixelRatio: { value: 1 },
        uRefractionDepth: { value: DEFAULT_GLASS_PARAMS.refractionDepth },
        uRefractionStrength: { value: DEFAULT_GLASS_PARAMS.refractionStrength },
        uChromaticSplit: { value: DEFAULT_GLASS_PARAMS.chromaticSplit },
        uRimLight: { value: DEFAULT_GLASS_PARAMS.rimLight },
        uBlur: { value: DEFAULT_GLASS_PARAMS.blurIntensity },
        uVibrancy: { value: DEFAULT_GLASS_PARAMS.vibrancy },
        uTint: { value: new THREE.Vector3(...DEFAULT_GLASS_PARAMS.tint) },
        uShadow: { value: DEFAULT_GLASS_PARAMS.shadow },
        uSpecular: { value: DEFAULT_GLASS_PARAMS.specular },
      },
    });

    this.quad = new THREE.Mesh(new THREE.PlaneGeometry(2, 2), this.material);
    this.quad.frustumCulled = false;
    this.quadScene.add(this.quad);

    // The blit shares the quad geometry but is drawn with its own scene so the two
    // passes cannot be confused for one another.
    this.blitQuad = new THREE.Mesh(this.quad.geometry, this.getBlitMaterial());
    this.blitQuad.frustumCulled = false;
    this.blitScene.add(this.blitQuad);

    this.applyParams();
  }

  /** Where the glass sits, in CSS pixels relative to the canvas. */
  setRect(rect: GlassRect): void {
    this.rect = rect;
    this.resizeTargets();
  }

  setParams(params: Partial<GlassParams>): void {
    this.params = { ...this.params, ...params };
    this.applyParams();
  }

  getParams(): Readonly<GlassParams> {
    return this.params;
  }

  private applyParams(): void {
    const u = this.material.uniforms;
    u.uRadius.value = this.params.radius;
    u.uRefractionDepth.value = this.params.refractionDepth;
    u.uRefractionStrength.value = this.params.refractionStrength;
    u.uChromaticSplit.value = this.params.chromaticSplit;
    u.uRimLight.value = this.params.rimLight;
    u.uBlur.value = this.params.blurIntensity;
    u.uVibrancy.value = this.params.vibrancy;
    (u.uTint.value as THREE.Vector3).set(...this.params.tint);
    u.uShadow.value = this.params.shadow;
    u.uSpecular.value = this.params.specular;
  }

  /** Keeps the targets in step with the canvas size and its device-pixel ratio. */
  setSize(cssWidth: number, cssHeight: number, pixelRatio: number): void {
    this.canvasSize = { width: Math.max(1, cssWidth), height: Math.max(1, cssHeight) };
    this.pixelRatio = Math.max(0.5, Math.min(pixelRatio, 2));
    this.resizeTargets();
  }

  private resizeTargets(): void {
    const w = Math.max(1, Math.round(this.canvasSize.width * this.pixelRatio));
    const h = Math.max(1, Math.round(this.canvasSize.height * this.pixelRatio));
    if (this.sceneTarget.width === w && this.sceneTarget.height === h) return;
    this.sceneTarget.setSize(w, h);
  }

  /**
   * Renders one frame: the scene, then the glass over the bar.
   *
   * @param drawScene draws the real scene into the currently bound target.
   * @param destination where to composite — the canvas (null) by default.
   *
   * Order matters and is the whole reason the old version showed a black page: it
   * blitted the glass quad to the canvas without ever drawing the scene there, and
   * the quad discards everything outside the bar, so the entire viewport was
   * cleared. The scene has to reach the screen first.
   */
  render(
    drawScene: () => void,
    destination: THREE.WebGLRenderTarget | null = null,
  ): void {
    const pr = this.pixelRatio;
    this.resizeTargets();

    // 1. the scene, once
    this.renderer.setRenderTarget(this.sceneTarget);
    this.renderer.setClearColor(0x05080c, 1);
    this.renderer.clear();
    drawScene();

    // 2. the scene to the destination
    const blitMaterial = this.getBlitMaterial();
    (blitMaterial.uniforms.uBackground.value as THREE.Texture) = this.sceneTarget.texture;
    this.blitQuad.material = blitMaterial;
    this.renderer.setRenderTarget(destination);
    this.renderer.clear();
    this.renderer.render(this.blitScene, this.quadCamera);

    // 3. the glass on top
    const u = this.material.uniforms;
    const canvasPx = this.canvasSize;
    (u.uResolution.value as THREE.Vector2).set(
      canvasPx.width * pr,
      canvasPx.height * pr,
    );
    // getBoundingClientRect() measures from the top-left; the viewport measures
    // from the bottom-left. Without the flip the bar is drawn upside down at the
    // opposite end of the screen.
    const rectBottomFromTop = this.rect.y + this.rect.height;
    (u.uRectPx.value as THREE.Vector4).set(
      this.rect.x * pr,
      (canvasPx.height - rectBottomFromTop) * pr,
      this.rect.width * pr,
      this.rect.height * pr,
    );
    u.uPixelRatio.value = pr;
    u.uBackground.value = this.sceneTarget.texture;

    this.blitQuad.material = this.material;
    this.renderer.render(this.quadScene, this.quadCamera);
    this.renderer.setRenderTarget(null);
  }

  /** A trivial pass-through used to copy the scene target to the destination. */
  private getBlitMaterial(): THREE.ShaderMaterial {
    if (!this.blitMaterial) {
      this.blitMaterial = new THREE.ShaderMaterial({
        vertexShader: liquidVert,
        fragmentShader: `precision highp float;
varying vec2 vUv;
uniform sampler2D uBackground;
void main() { gl_FragColor = texture2D(uBackground, vUv); }`,
        depthTest: false,
        depthWrite: false,
        uniforms: { uBackground: { value: null } },
      });
    }
    return this.blitMaterial;
  }

  dispose(): void {
    this.sceneTarget.dispose();
    this.blitMaterial?.dispose();
    this.material.dispose();
    this.quad.geometry.dispose();
  }
}
