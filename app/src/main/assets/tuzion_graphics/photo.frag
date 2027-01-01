#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uPhoto;
uniform sampler2D uMask;
uniform vec4 uCrop;
uniform vec2 uTexel;
uniform float uWind;
uniform float uPhase;
uniform float uExposure;
uniform float uSaturation;
uniform float uVignette;
uniform vec4 uGrade; // contrast, temperature, shadows, highlights
uniform sampler2D uRegionalMask;
uniform vec4 uRegionalWind; // source direction xy, amplitude, phase
uniform sampler2D uLayerMask0;
uniform sampler2D uLayerMask1;
uniform sampler2D uLayerMask2;
uniform sampler2D uLayerMask3;
uniform sampler2D uLayerMask4;
uniform sampler2D uLayerMask5;
uniform sampler2D uLayerMask6;
uniform sampler2D uLayerMask7;
uniform vec4 uLayerWind[8];
uniform int uLayerCount;
const float TAU = 6.28318530718;
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 toEncoded(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
}
vec3 grade(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float shadow = (1.0 - smoothstep(0.0, 0.5, l)) * uGrade.z;
    float highlight = smoothstep(0.5, 1.0, l) * uGrade.w;
    float lift = shadow + highlight;
    c += lift >= 0.0 ? (1.0 - c) * lift : c * lift;
    // Bounded warm/cool channel tilt, with headroom rather than hard clipping.
    float t = uGrade.y * 0.35;
    c.r += t >= 0.0 ? (1.0 - c.r) * t : c.r * t;
    c.b += t >= 0.0 ? -c.b * t : -(1.0 - c.b) * t;
    // Contrast 0 is neutral gray; 1 is identity; 2 is a smooth S-curve.
    c = uGrade.x < 1.0 ? mix(vec3(0.5), c, uGrade.x) :
        mix(c, c * c * (3.0 - 2.0 * c), uGrade.x - 1.0);
    return c;
}
// At most 21 mask texels of travel (1024 * .02); sample at half-texel intervals
// only inside the painted region. Do not jump across a zero pin or hole.
bool pathPainted(vec2 origin, vec2 target) {
    vec2 travel = (target - origin) * vec2(textureSize(uRegionalMask, 0));
    int steps = max(1, int(ceil(length(travel) * 2.0)));
    for (int i = 1; i <= 42; ++i) {
        if (i > steps) break;
        if (texture(uRegionalMask, mix(origin, target, float(i) / float(steps))).r == 0.0) return false;
    }
    return true;
}
// The sampler is selected by a constant-index branch (ES 3.0 does not
// guarantee dynamically indexed sampler arrays).
bool stackPathPainted(sampler2D maskTexture, vec2 origin, vec2 target) {
    vec2 travel = (target - origin) * vec2(textureSize(maskTexture, 0));
    int steps = max(1, int(ceil(length(travel) * 2.0)));
    for (int i = 1; i <= 42; ++i) {
        if (i > steps) break;
        if (texture(maskTexture, mix(origin, target, float(i) / float(steps))).r == 0.0) return false;
    }
    return true;
}
vec2 layerWarp(sampler2D maskTexture, vec4 wind, vec2 source, vec2 uv) {
    vec2 original = texture(maskTexture, source).rg;
    if (original.r == 0.0) return uv;
    vec2 current = texture(maskTexture, uv).rg;
    float weight = min(original.r, current.r);
    if (weight == 0.0) return uv;
    float safeDistance = min(original.g, current.g) * 0.064;
    float safeAmplitude = min(safeDistance * 0.4, wind.z *
        smoothstep(0.0, 3.0 * wind.z, safeDistance));
    vec2 dir = wind.xy / max(1.0, length(wind.xy));
    vec2 delta = dir * (weight * safeAmplitude * sin(TAU * (wind.w + uv.y)));
    vec2 candidate = uv + delta;
    if (any(lessThan(candidate, vec2(0.0))) || any(greaterThan(candidate, vec2(1.0)))) return uv;
    float targetWeight = texture(maskTexture, candidate).r;
    vec2 tapered = uv + delta * targetWeight;
    return targetWeight > 0.0 && stackPathPainted(maskTexture, uv, tapered) ? tapered : uv;
}
void main() {
    vec2 uv = uCrop.xy + vUv * uCrop.zw;
    if (uRegionalWind.z > 0.0) {
        vec2 mask = texture(uRegionalMask, uv).rg;
        float weight = mask.r;
        if (weight > 0.0) {
            vec2 dir = uRegionalWind.xy / max(1.0, length(uRegionalWind.xy));
            float safeDistance = mask.g * 0.064;
            float safeAmplitude = min(safeDistance * 0.4, uRegionalWind.z *
                smoothstep(0.0, 3.0 * uRegionalWind.z, safeDistance));
            vec2 delta = dir * (weight * safeAmplitude * sin(TAU * (uRegionalWind.w + uv.y)));
            vec2 candidate = uv + delta;
            // Do not sample across the source edge or an unpainted/pinned boundary.
            if (all(greaterThanEqual(candidate, vec2(0.0))) && all(lessThanEqual(candidate, vec2(1.0)))) {
                float targetWeight = texture(uRegionalMask, candidate).r;
                // Feather the displacement as the target approaches a zero boundary.
                vec2 tapered = uv + delta * targetWeight;
                if (targetWeight > 0.0 && pathPainted(uv, tapered)) uv = tapered;
            }
        }
    }
    // Apply motion layers in project order; original UV guard protects the union exterior.
    vec2 source = uCrop.xy + vUv * uCrop.zw;
    if (uLayerCount > 0) uv = layerWarp(uLayerMask0, uLayerWind[0], source, uv);
    if (uLayerCount > 1) uv = layerWarp(uLayerMask1, uLayerWind[1], source, uv);
    if (uLayerCount > 2) uv = layerWarp(uLayerMask2, uLayerWind[2], source, uv);
    if (uLayerCount > 3) uv = layerWarp(uLayerMask3, uLayerWind[3], source, uv);
    if (uLayerCount > 4) uv = layerWarp(uLayerMask4, uLayerWind[4], source, uv);
    if (uLayerCount > 5) uv = layerWarp(uLayerMask5, uLayerWind[5], source, uv);
    if (uLayerCount > 6) uv = layerWarp(uLayerMask6, uLayerWind[6], source, uv);
    if (uLayerCount > 7) uv = layerWarp(uLayerMask7, uLayerWind[7], source, uv);
    if (uWind > 0.0) {
        float weight = texture(uMask, uv).r;
        float phase = TAU * uPhase;
        vec2 wave = vec2(sin(phase + TAU * uv.y), 0.25 * sin(phase - TAU * uv.x));
        uv = clamp(uv + weight * uWind * wave, 0.5 * uTexel, vec2(1.0) - 0.5 * uTexel);
    }
    vec3 rgb = texture(uPhoto, uv).rgb;
    // Identity path deliberately bypasses transfer functions and grading.
    bool extended = any(notEqual(uGrade, vec4(1.0, 0.0, 0.0, 0.0)));
    if (uExposure != 0.0 || uSaturation != 1.0 || uVignette != 0.0 || extended) {
        vec3 lin = toLinear(rgb) * exp2(uExposure);
        float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        lin = mix(vec3(luma), lin, uSaturation);
        if (extended) lin = grade(lin);
        float edge = smoothstep(0.3, 1.0, length((vUv - 0.5) * 1.41421356));
        rgb = toEncoded(lin * (1.0 - uVignette * edge));
    }
    fragColor = vec4(rgb, 1.0);
}
