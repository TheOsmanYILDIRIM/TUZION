#version 300 es
precision highp float;
layout(location = 0) in vec4 aOriginPhase; // source center xy, phase, spread
layout(location = 1) in vec4 aShape; // speed/size variation xy, quad corner zw
uniform float uPhase;
uniform vec4 uCrop;
uniform vec2 uViewport;
uniform vec4 uPlacement;
uniform vec4 uMotion; // direction xy, speed, lifetime seconds
uniform float uRadius;
out vec2 vCorner;
out float vFade;
const float TAU = 6.28318530718;
void main() {
    float p = fract(uPhase + aOriginPhase.z);
    vec2 dir = uMotion.xy / max(1.0, length(uMotion.xy));
    vec2 side = vec2(-dir.y, dir.x);
    float age = p * uMotion.w;
    vec2 velocity = (dir + side * (aOriginPhase.w - 0.5) * 0.7) *
        uMotion.z * (0.65 + 0.7 * aShape.x);
    vec2 drift = side * (0.08 * uMotion.z * uMotion.w *
        sin(TAU * p)) * p;
    vec2 source = aOriginPhase.xy + age * velocity + drift;
    vec2 view = (source - uCrop.xy) / uCrop.zw;
    vFade = smoothstep(0.0, 0.12, p) * (1.0 - smoothstep(0.55, 1.0, p));
    vCorner = aShape.zw;
    float radius = uRadius * (0.5 + 0.7 * aShape.y) *
        mix(0.65, 1.25, p) * min(uViewport.x, uViewport.y) / 1080.0;
    vec2 pos = vec2(2.0 * view.x - 1.0, 1.0 - 2.0 * view.y) +
        vCorner * (2.0 * radius / uViewport);
    vec2 center = vec2(2.0 * uPlacement.x + uPlacement.z - 1.0,
        1.0 - 2.0 * uPlacement.y - uPlacement.w);
    gl_Position = vec4(pos * uPlacement.zw + center, 0.0, 1.0);
}
