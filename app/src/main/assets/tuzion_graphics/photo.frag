#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uPhoto;
uniform vec4 uCrop;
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
uniform int uRegionalKind;
uniform vec4 uRegionalShape; // pivot xy, frequency, horizontal ratio
uniform int uLayerKind[8];
uniform vec4 uLayerShape[8];
uniform vec2 uSourceScale; // source pixel dimensions / source short side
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
// Inverse source-space kernels. At maximum amplitude: breathing scale +/-8%,
// sway angle +/-0.10 radians (~5.73 degrees), ripple <=.02 UV before taper.
// The common guard limits actual UV displacement to safeAmplitude <= .02.
vec2 kindDelta(vec4 wind, int kind, vec4 shape, vec2 uv, float safeAmplitude, float weight) {
    if (kind == 0) {
        // Preserve the original WIND arithmetic and phase exactly.
        vec2 dir = wind.xy / max(1.0, length(wind.xy));
        return dir * (weight * safeAmplitude * sin(TAU * (wind.w + uv.y)));
    }
    vec2 scale = max(uSourceScale, vec2(1.0));
    vec2 relative = (uv - shape.xy) * scale;
    float phase = sin(TAU * wind.w);
    vec2 raw = vec2(0.0);
    if (kind == 1) {
        vec2 stretch = vec2(shape.w, 1.0) * (4.0 * wind.z * phase);
        raw = (relative / (vec2(1.0) + stretch) - relative) / scale;
    } else if (kind == 2) {
        float angle = -5.0 * wind.z * phase;
        float c = cos(angle), s = sin(angle);
        raw = (vec2(c * relative.x - s * relative.y,
                    s * relative.x + c * relative.y) - relative) / scale;
    } else if (kind == 3) {
        float radius = length(relative);
        // Smooth finite center; no singular normalization or undefined atan.
        float wave = sin(TAU * (shape.z * radius - wind.w));
        // Limit the radial derivative at high frequency, rather than fold the source.
        // The center envelope has derivative <= 1.5 / 0.06 in short-side units.
        float rippleAmplitude = min(wind.z, 0.75 / (TAU * shape.z + 1.5 / 0.06));
        raw = (relative / max(radius, 0.000001)) / scale *
            (rippleAmplitude * wave * smoothstep(0.0, 0.06, radius));
    }
    float magnitude = length(raw);
    return raw * (weight * min(1.0, safeAmplitude / max(magnitude, 0.000001)));
}
vec2 layerWarp(sampler2D maskTexture, vec4 wind, int kind, vec4 shape, vec2 source, vec2 uv) {
    if (wind.z <= 0.0) return uv;
    vec2 original = texture(maskTexture, source).rg;
    if (original.r == 0.0) return uv;
    vec2 current = texture(maskTexture, uv).rg;
    float weight = min(original.r, current.r);
    if (weight == 0.0) return uv;
    float safeDistance = min(original.g, current.g) * 0.064;
    float safeAmplitude = min(safeDistance * 0.4, wind.z *
        smoothstep(0.0, 3.0 * wind.z, safeDistance));
    vec2 delta = kindDelta(wind, kind, shape, uv, safeAmplitude, weight);
    vec2 candidate = uv + delta;
    if (any(lessThan(candidate, vec2(0.0))) || any(greaterThan(candidate, vec2(1.0)))) return uv;
    float targetWeight = texture(maskTexture, candidate).r;
    vec2 tapered = uv + delta * targetWeight;
    return targetWeight > 0.0 && stackPathPainted(maskTexture, uv, tapered) ? tapered : uv;
}
void main() {
    vec2 uv = uCrop.xy + vUv * uCrop.zw;
    if (uRegionalWind.z > 0.0 && uRegionalKind != 0) {
        uv = layerWarp(uRegionalMask, uRegionalWind, uRegionalKind, uRegionalShape, uv, uv);
    } else if (uRegionalWind.z > 0.0) {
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
    if (uLayerCount > 0) uv = layerWarp(uLayerMask0, uLayerWind[0], uLayerKind[0], uLayerShape[0], source, uv);
    if (uLayerCount > 1) uv = layerWarp(uLayerMask1, uLayerWind[1], uLayerKind[1], uLayerShape[1], source, uv);
    if (uLayerCount > 2) uv = layerWarp(uLayerMask2, uLayerWind[2], uLayerKind[2], uLayerShape[2], source, uv);
    if (uLayerCount > 3) uv = layerWarp(uLayerMask3, uLayerWind[3], uLayerKind[3], uLayerShape[3], source, uv);
    if (uLayerCount > 4) uv = layerWarp(uLayerMask4, uLayerWind[4], uLayerKind[4], uLayerShape[4], source, uv);
    if (uLayerCount > 5) uv = layerWarp(uLayerMask5, uLayerWind[5], uLayerKind[5], uLayerShape[5], source, uv);
    if (uLayerCount > 6) uv = layerWarp(uLayerMask6, uLayerWind[6], uLayerKind[6], uLayerShape[6], source, uv);
    if (uLayerCount > 7) uv = layerWarp(uLayerMask7, uLayerWind[7], uLayerKind[7], uLayerShape[7], source, uv);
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
