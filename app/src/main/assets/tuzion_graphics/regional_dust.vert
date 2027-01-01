#version 300 es
precision highp float;
precision highp int;
layout(location = 0) in vec4 aOriginPhase; // source center xy, phase, spread
layout(location = 1) in vec4 aShape; // speed/size variation xy, quad corner zw
uniform float uPhase;
uniform vec4 uCrop;
uniform vec2 uViewport;
uniform vec4 uPlacement;
uniform vec4 uMotion; // direction xy, speed, lifetime seconds
uniform float uRadius;
uniform int uParticleKind; // 0 dust, 1 pollen, 2 firefly, 3 rain, 4 snow
uniform vec4 uParticleTuning; // spread, turbulence, gravity, stretch
out vec2 vCorner;
out float vFade;
out float vPulse;
out float vVariation;
const float TAU = 6.28318530718;
void main() {
    // Unbound uniforms are zero on the independent legacy host. Only stretch
    // zero is the compatibility sentinel; valid explicit zero tuning is kept.
    bool unbound = uParticleTuning.w < 1.0;
    int kind = unbound ? 0 : clamp(uParticleKind, 0, 4);
    vec4 tuning = unbound ? vec4(0.7, 0.08, 0.0, 1.0) :
        clamp(uParticleTuning, vec4(0.0, 0.0, -0.2, 1.0), vec4(2.0, 1.0, 0.2, 12.0));
    float p = fract(uPhase + aOriginPhase.z);
    vec2 dir = uMotion.xy / max(1.0, length(uMotion.xy));
    vec2 side = vec2(-dir.y, dir.x);
    float age = p * uMotion.w;
    vec2 velocity = (dir + side * (aOriginPhase.w - 0.5) * tuning.x) *
        uMotion.z * (0.65 + 0.7 * aShape.x);
    // DUST uses the original analytic drift exactly at default tuning.
    float cycles = kind == 4 ? 3.0 : (kind == 1 ? 2.0 : (kind == 2 ? 2.0 : 1.0));
    float angle = TAU * p * cycles;
    vec2 drift = side * (tuning.y * uMotion.z * uMotion.w * sin(angle)) * p;
    vec2 source = aOriginPhase.xy + age * velocity + drift;
    source.y += 0.5 * tuning.z * age * age;
    vec2 view = (source - uCrop.xy) / uCrop.zw;
    vFade = smoothstep(0.0, 0.12, p) * (1.0 - smoothstep(0.55, 1.0, p));
    vCorner = aShape.zw;
    vVariation = aShape.y;
    vPulse = 0.5 + 0.5 * sin(TAU * (2.0 * p + aOriginPhase.w));
    float radius = uRadius * (0.5 + 0.7 * aShape.y) *
        mix(0.65, 1.25, p) * min(uViewport.x, uViewport.y) / 1080.0;
    vec2 corner = vCorner;
    if (kind == 1) {
        corner *= vec2(0.8, 0.68);
    } else if (kind == 2) {
        corner *= 2.2; // bounded analytic halo; no extra pass
    } else if (kind == 4) {
        float spin = TAU * (p + aOriginPhase.w);
        corner = mat2(cos(spin), sin(spin), -sin(spin), cos(spin)) * corner;
    }
    if (kind == 3 || tuning.w != 1.0) {
        // Derivative of the same source-space path, converted to base-fit pixels.
        // Crop and placement scale the path and its streak together.
        vec2 tangent = velocity + side * (tuning.y * uMotion.z *
            (sin(angle) + p * TAU * cycles * cos(angle))) + vec2(0.0, tuning.z * age);
        vec2 screen = tangent / uCrop.zw * uViewport * vec2(1.0, -1.0);
        float magnitude = length(screen);
        vec2 along = magnitude > 0.00001 ? screen / magnitude : vec2(0.0, -1.0);
        vec2 across = vec2(-along.y, along.x);
        float width = kind == 3 ? 0.30 : 1.0;
        corner = across * corner.x * width + along * corner.y * tuning.w;
    }
    vec2 pos = vec2(2.0 * view.x - 1.0, 1.0 - 2.0 * view.y) +
        corner * (2.0 * radius / uViewport);
    vec2 center = vec2(2.0 * uPlacement.x + uPlacement.z - 1.0,
        1.0 - 2.0 * uPlacement.y - uPlacement.w);
    gl_Position = vec4(pos * uPlacement.zw + center, 0.0, 1.0);
}
