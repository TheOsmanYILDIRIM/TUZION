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
const float TAU = 6.28318530718;
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 toEncoded(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
}
void main() {
    vec2 uv = uCrop.xy + vUv * uCrop.zw;
    if (uWind > 0.0) {
        float weight = texture(uMask, uv).r;
        float phase = TAU * uPhase;
        vec2 wave = vec2(sin(phase + TAU * uv.y), 0.25 * sin(phase - TAU * uv.x));
        uv = clamp(uv + weight * uWind * wave, 0.5 * uTexel, vec2(1.0) - 0.5 * uTexel);
    }
    vec3 rgb = texture(uPhoto, uv).rgb;
    // Identity path deliberately bypasses transfer functions and grading.
    if (uExposure != 0.0 || uSaturation != 1.0 || uVignette != 0.0) {
        vec3 lin = toLinear(rgb) * exp2(uExposure);
        float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        lin = mix(vec3(luma), lin, uSaturation);
        float edge = smoothstep(0.3, 1.0, length((vUv - 0.5) * 1.41421356));
        rgb = toEncoded(lin * (1.0 - uVignette * edge));
    }
    fragColor = vec4(rgb, 1.0);
}
