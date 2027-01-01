#version 300 es
precision highp float;
precision highp int;
uniform uint uSeed;
uniform float uPhase;
uniform vec2 uViewport;
uniform float uRadius;
out vec2 vCorner;
out float vFade;
const float TAU = 6.28318530718;
uint hashValue(uint channel) {
    uint x = uSeed ^ (uint(gl_VertexID / 6) * 0x9e3779b9u) ^ (channel * 0x85ebca6bu);
    x = (x ^ (x >> 16u)) * 0x7feb352du;
    x = (x ^ (x >> 15u)) * 0x846ca68bu;
    return x ^ (x >> 16u);
}
float unitValue(uint channel) {
    return float(hashValue(channel) >> 8u) / 16777216.0;
}
void main() {
    float p = fract(uPhase + unitValue(1u));
    float x = unitValue(0u) + 0.035 * sin(TAU * (p + unitValue(2u)));
    float y = 1.0 - p;
    vFade = smoothstep(0.0, 0.12, p) * (1.0 - smoothstep(0.88, 1.0, p));
    // Six explicit vertices per particle; no driver-dependent instanced vertex indexing.
    int corner = gl_VertexID % 6;
    vCorner = vec2((corner == 1 || corner == 3 || corner == 5) ? 1.0 : -1.0,
                   (corner == 2 || corner == 4 || corner == 5) ? 1.0 : -1.0);
    float radius = uRadius * (0.5 + unitValue(3u)) * min(uViewport.x, uViewport.y) / 1080.0;
    vec2 pos = vec2(2.0 * x - 1.0, 1.0 - 2.0 * y) + vCorner * (2.0 * radius / uViewport);
    gl_Position = vec4(pos, 0.0, 1.0);
}
