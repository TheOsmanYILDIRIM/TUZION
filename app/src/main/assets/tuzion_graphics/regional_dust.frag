#version 300 es
precision highp float;
precision highp int;
in vec2 vCorner;
in float vFade;
in float vPulse;
in float vVariation;
uniform vec4 uColor; // encoded RGB, alpha times opacity
uniform int uParticleKind;
uniform vec4 uParticleTuning;
out vec4 fragColor;
void main() {
    int kind = uParticleTuning.w < 1.0 ? 0 : clamp(uParticleKind, 0, 4);
    float r = length(vCorner);
    float shape;
    vec3 rgb = uColor.rgb;
    if (kind == 1) {
        // Soft, compact grain with a lighter center, not a recolored dust disc.
        shape = 1.0 - smoothstep(0.48, 1.0, r);
        rgb = mix(rgb, vec3(1.0), (1.0 - smoothstep(0.0, 0.55, r)) * 0.22);
        shape *= mix(0.70, 1.0, vVariation);
    } else if (kind == 2) {
        float core = 1.0 - smoothstep(0.10, 0.34, r);
        float halo = (1.0 - smoothstep(0.15, 1.0, r));
        shape = max(core, 0.30 * halo * halo) * mix(0.22, 1.0, vPulse * vPulse);
        rgb = mix(rgb, vec3(1.0), core * 0.65);
    } else if (kind == 3) {
        // Local +y faces forward; fade the narrow tail and round the head.
        float cross = 1.0 - smoothstep(0.18, 1.0, abs(vCorner.x));
        float end = smoothstep(-1.0, -0.20, vCorner.y) *
            (1.0 - smoothstep(0.65, 1.0, vCorner.y));
        shape = cross * end * mix(0.45, 1.0, smoothstep(-1.0, 0.7, vCorner.y));
    } else if (kind == 4) {
        // Soft six-arm flake: three analytic line distances, no texture or atan.
        float arm = min(abs(vCorner.x), min(abs(dot(vCorner, vec2(0.5, 0.8660254))),
            abs(dot(vCorner, vec2(0.5, -0.8660254)))));
        float branches = 1.0 - smoothstep(0.08, 0.28, arm);
        float edge = 1.0 - smoothstep(0.55, 0.98, r);
        float center = 1.0 - smoothstep(0.1, 0.50, r);
        shape = max(center, branches * edge * mix(0.65, 1.0, vVariation));
    } else {
        // Exact former DUST falloff.
        shape = 1.0 - smoothstep(0.1, 1.0, r);
    }
    float alpha = shape * vFade * uColor.a;
    fragColor = vec4(rgb * alpha, alpha);
}
