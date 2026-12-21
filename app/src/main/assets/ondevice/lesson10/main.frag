#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
void main() {
    // 第 10 课把四边形变成柔和的小光点。
    float glow = uv.z > 1.5 ? exp(-5.0 * dot(uv.xy,uv.xy)) : 1.0;
    outColor = vec4(tint.rgb * glow, 1.0);
}
