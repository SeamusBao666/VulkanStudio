#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
void main() {
    outColor = vec4(tint.rgb, 1.0);
}
