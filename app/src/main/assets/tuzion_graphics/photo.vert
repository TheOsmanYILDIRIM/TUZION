#version 300 es
precision highp float;
out vec2 vUv;
uniform vec4 uPlacement; // original fitted/zoomed rectangle
uniform vec4 uVisibleQuad; // clipped screen rectangle, always within the actual surface
void main() {
    vec2 corner = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 screen = uVisibleQuad.xy + corner * uVisibleQuad.zw;
    vUv = clamp((screen - uPlacement.xy) / uPlacement.zw, 0.0, 1.0);
    gl_Position = vec4(2.0 * screen.x - 1.0, 1.0 - 2.0 * screen.y, 0.0, 1.0);
}
