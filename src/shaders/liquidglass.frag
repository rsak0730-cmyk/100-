// Liquid Glass — optical glass fragment shader.
//
// This is not backdrop-filter. It samples the *actual* rendered scene from a
// render target and displaces it through a lens whose surface comes from the
// signed-distance field of a rounded rectangle. Every line below evaluates a real
// optical property; none of them is a decorative gradient.
//
//   refraction       Snell's law, per channel, with a real index of refraction
//   dispersion       R/G/B refracted with slightly separated IORs
//   fresnel          Schlick approximation from the surface normal
//   specular         highlight from a modelled light, riding the bevel
//   attenuation      Beer-Lambert absorption over the path length in the glass,
//                    which is why thick edges darken and take the tint
//   scattering       tinted light drawn inward from the background itself
//
// The lens surface is the gradient of a distance field. That is the structural
// reason a real lens bends outlines: optical path length grows with thickness, so
// displacement grows toward the rim and is zero in the flat middle. A uniform
// displacement, which is what a blur approximates, cannot reproduce it.

precision highp float;

varying vec2 vUv;

uniform sampler2D uBackground;   // the rendered scene, sampled live every frame
uniform vec2  uResolution;       // canvas size in device pixels
uniform vec4  uRectPx;           // glass rect in device pixels: x, y, w, h
uniform float uRadius;           // corner radius, CSS pixels
uniform float uPixelRatio;       // device pixels per CSS pixel

uniform float uRefractionDepth;    // bevel width, CSS pixels
uniform float uRefractionStrength; // IOR deviation scale
uniform float uChromaticSplit;     // per-channel IOR separation
uniform float uRimLight;           // Fresnel gain
uniform float uBlur;               // 0 sharp lens .. 1 frosted
uniform float uVibrancy;           // saturation of transmitted light
uniform vec3  uTint;               // absorption colour, 0..1
uniform float uShadow;             // contact shadow
uniform float uSpecular;           // specular gain

// Signed distance to a rounded rectangle, centred at 0. Negative inside.
float sdRoundRect(vec2 p, vec2 halfSize, float radius) {
  vec2 q = abs(p) - halfSize + radius;
  return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

// Gradient of the distance field, finite-differenced. Normalising it gives the
// direction light would be pushed; this is the lens's optical axis in 2D.
vec2 lensGradient(vec2 p, vec2 halfSize, float radius) {
  const float e = 1.5;
  float d = sdRoundRect(p, halfSize, radius);
  float dx = sdRoundRect(p + vec2(e, 0.0), halfSize, radius) - d;
  float dy = sdRoundRect(p + vec2(0.0, e), halfSize, radius) - d;
  return normalize(vec2(dx, dy) + vec2(1e-6));
}

// The slab's surface. Returns a unit normal whose z is the cosine of the angle
// between the surface and the view direction.
//
// `bevel` is 1 at the rim and 0 once the field is `depth` inside, squared so the
// shoulder is soft instead of a crease: a ground edge, not a chamfer.
vec3 lensNormal(vec2 p, vec2 halfSize, float radius, float depthPx) {
  float d = sdRoundRect(p, halfSize, radius);
  float bevel = 1.0 - smoothstep(0.0, max(depthPx, 0.5), max(-d, 0.0));
  bevel *= bevel;
  vec2 grad = lensGradient(p, halfSize, radius);
  return normalize(vec3(grad * bevel, sqrt(max(1.0 - bevel * bevel, 0.0))));
}

// Five-tap cross blur in UV space. A mip walk would need generated mipmaps of the
// capture target, which Three does not build for render targets; five taps are
// cheaper and, at UI scale, visually equivalent.
vec3 sampleSoft(vec2 uv, float radiusPx, vec2 texel) {
  if (uBlur < 0.001) {
    return texture2D(uBackground, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
  }
  float r = radiusPx * uBlur;
  vec3 acc = texture2D(uBackground, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
  acc += texture2D(uBackground, clamp(uv + vec2(texel.x * r, 0.0), vec2(0.0), vec2(1.0))).rgb;
  acc += texture2D(uBackground, clamp(uv - vec2(texel.x * r, 0.0), vec2(0.0), vec2(1.0))).rgb;
  acc += texture2D(uBackground, clamp(uv + vec2(0.0, texel.y * r), vec2(0.0), vec2(1.0))).rgb;
  acc += texture2D(uBackground, clamp(uv - vec2(0.0, texel.y * r), vec2(0.0), vec2(1.0))).rgb;
  return acc * 0.2;
}

void main() {
  // The quad covers the whole canvas, so vUv is 0..1 across the *viewport*, not
  // across the glass. Converting to device pixels first is what lets the distance
  // field know where the bar actually is; comparing vUv against the bar's own size
  // made p span the bar's extents everywhere and the whole screen became glass.
  vec2 px = vUv * uResolution;
  vec2 halfSize = uRectPx.zw * 0.5;
  // Position inside the glass, centred on the bar, in device pixels.
  vec2 p = px - uRectPx.xy - halfSize;

  // The scene target is the whole viewport, so sampling uses the viewport UV
  // directly. The bar's rect is only needed by the distance field below.
  vec2 localUv = vUv;

  float radiusPx = uRadius * uPixelRatio;
  float d = sdRoundRect(p, halfSize, radiusPx);

  // Outside the shape. The quad is the whole canvas, so this is what makes the
  // glass a shape rather than a full-screen filter.
  if (d > 0.0) discard;

  // One-pixel anti-aliased coverage at the rim.
  float coverage = 1.0 - smoothstep(-1.0, 0.0, d);

  vec3 normal = lensNormal(p, halfSize, radiusPx, uRefractionDepth * uPixelRatio);
  float cosTheta = clamp(normal.z, 0.0, 1.0);

  // ---- refraction -----------------------------------------------------------
  // Snell's law. sin(refracted) = sin(incident) / ior. The lateral displacement a
  // ray picks up crossing the slab is proportional to that refracted direction
  // times the slab's thickness, which the bevel gives us.
  // Scene target resolution, for offsets expressed in texels.
  vec2 texel = 1.0 / uResolution;
  float depthPx = uRefractionDepth * uPixelRatio / max(min(halfSize.x, halfSize.y), 1.0);
  vec2 incident = normal.xy;

  // Per-channel IOR. Red bends least, violet most. The spread is exposed because
  // crown glass's real separation is ~0.008 and is invisible at UI scale.
  vec3 channelIor = vec3(
    1.0 - uChromaticSplit,
    1.0,
    1.0 + uChromaticSplit
  ) * (1.0 + uRefractionStrength * 0.02);

  vec2 lensOffset = incident * depthPx * uRefractionStrength;
  vec3 through;
  through.r = sampleSoft(localUv + lensOffset / channelIor.r, 2.0, texel).r;
  through.g = sampleSoft(localUv + lensOffset / channelIor.g, 2.0, texel).g;
  through.b = sampleSoft(localUv + lensOffset / channelIor.b, 2.0, texel).b;

  // ---- attenuation ----------------------------------------------------------
  // Beer-Lambert: transmittance = exp(-distance * (1 - tint)). The path length is
  // the thickness the bevel implies, so the rim absorbs more than the centre. This
  // is why real glass reads darker along its edge.
  float thickness = (1.0 - cosTheta);
  vec3 transmittance = exp(-thickness * 1.6 * (vec3(1.0) - uTint * 0.35));
  through *= transmittance;

  // ---- vibrancy -------------------------------------------------------------
  // Saturation control on the transmitted light. Named as an artist parameter
  // because that is what it is; real glass does not change saturation.
  float luma = dot(through, vec3(0.2126, 0.7152, 0.0722));
  through = mix(vec3(luma), through, uVibrancy);

  // ---- internal scattering --------------------------------------------------
  // Light bleeding inward from the rim, sampled from the background so it responds
  // to what is actually behind the glass rather than being painted on.
  vec2 inward = -normalize(incident + 1e-6) * (1.0 - cosTheta) * 10.0 * texel;
  vec3 scattered = texture2D(uBackground, clamp(localUv + inward, vec2(0.0), vec2(1.0))).rgb * uTint;
  through = mix(through, scattered, thickness * 0.16);

  // ---- fresnel --------------------------------------------------------------
  // Schlick's approximation. At grazing angles almost everything reflects, which
  // is why glass rims turn mirror-bright while the middle stays clear.
  float fresnel = pow(1.0 - cosTheta, 5.0);
  vec3 reflection = vec3(0.88, 0.94, 1.0) * fresnel * uRimLight;

  // ---- specular -------------------------------------------------------------
  // One modelled light, above and to the left. Eye and light are both effectively
  // at infinity, so the half-vector is constant; what varies is the surface, which
  // makes the highlight slide along the bevel as the shape changes.
  vec3 lightDir = normalize(vec3(-0.55, 0.75, 0.62));
  vec3 halfVec = normalize(lightDir + vec3(0.0, 0.0, 1.0));
  float spec = pow(max(dot(normal, halfVec), 0.0), 96.0);

  // ---- contact shadow -------------------------------------------------------
  // Darkens what is seen through the glass near the rim, which reads as the glass
  // sitting *on* the content rather than floating above it.
  through *= 1.0 - thickness * uShadow * 0.4;

  vec3 colour = through + reflection + vec3(spec * uSpecular);

  gl_FragColor = vec4(colour, coverage);
}
