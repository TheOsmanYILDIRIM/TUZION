#version 300 es
precision highp float;
in vec2 vCorner;
in float vFade;
uniform float uOpacity;
out vec4 fragColor;
void main() {
    float alpha = (1.0 - smoothstep(0.1, 1.0, length(vCorner))) * vFade * uOpacity;
    fragColor = vec4(vec3(1.0, 0.95, 0.85) * alpha, alpha);
}
