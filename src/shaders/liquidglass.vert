// Liquid Glass — full-quad vertex shader.
//
// The quad is laid out in normalised device coordinates by the geometry and the
// only thing this stage does is hand the fragment shader a 0..1 UV. The glass rect
// itself arrives as uniforms in pixel space so the fragment shader can compute a
// distance field in real pixels, which keeps the bevel width and corner radius
// independent of the quad's size.

varying vec2 vUv;

void main() {
  vUv = uv;
  gl_Position = vec4(position.xy, 0.0, 1.0);
}
