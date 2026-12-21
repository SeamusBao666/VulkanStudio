#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
layout(set=0,binding=1) uniform sampler2D picture;
void main() {
    vec3 rgb = texture(picture, uv.xy).rgb * tint.rgb;
    if (uv.z > 0.5) {
        // 第 8 课以颜色标示采样器选取的层级，远处的纹理使用更小的图像。
        float lod = textureQueryLod(picture, uv.xy).x;
        rgb *= mix(vec3(0.14, 0.95, 1), vec3(1, 0.29, 0.65), clamp(lod/5.0,0.0,1.0));
    }
    outColor = vec4(rgb,1);
}
