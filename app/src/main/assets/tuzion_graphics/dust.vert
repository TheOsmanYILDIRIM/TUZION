#version 300 es
precision highp float;
precision highp int;
// Immutable per-particle random values and corner offsets, generated on the CPU
// only when the seed changes. Avoid driver-dependent uint hash evaluation.
layout(location = 0) in vec4 aRandom;
layout(location = 1) in vec2 aCorner;
uniform float uPhase;
uniform vec2 uViewport;
uniform float uRadius;
out vec2 vCorner;
out float vFade;
const float TAU = 6.28318530718;
void main() {
    float p = fract(uPhase + aRandom.y);
    float x = aRandom.x + 0.035 * sin(TAU * (p + aRandom.z));
    float y = 1.0 - p;
    vFade = smoothstep(0.0, 0.12, p) * (1.0 - smoothstep(0.88, 1.0, p));
    vCorner = aCorner;
    float radius = uRadius * (0.5 + aRandom.w) * min(uViewport.x, uViewport.y) / 1080.0;
    vec2 pos = vec2(2.0 * x - 1.0, 1.0 - 2.0 * y) + vCorner * (2.0 * radius / uViewport);
    gl_Position = vec4(pos, 0.0, 1.0);
}
