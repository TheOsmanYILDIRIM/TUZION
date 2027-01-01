#version 300 es
precision highp float;
out vec2 vUv;
uniform vec4 uPlacement; // top-left and size in normalized surface coordinates
void main() {
    vec2 uv = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vUv = uv;
    vec2 screen = uPlacement.xy + uv * uPlacement.zw;
    gl_Position = vec4(2.0 * screen.x - 1.0, 1.0 - 2.0 * screen.y, 0.0, 1.0);
}
