#version 300 es
precision highp float;
in vec2 vCorner;
in float vFade;
uniform vec4 uColor; // encoded RGB, alpha times opacity
out vec4 fragColor;
void main() {
    float alpha = (1.0 - smoothstep(0.1, 1.0, length(vCorner))) * vFade * uColor.a;
    fragColor = vec4(uColor.rgb * alpha, alpha);
}
