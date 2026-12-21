#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
layout(set=0,binding=1) uniform sampler2D picture;
void main() {
    vec3 rgb = texture(picture, uv.xy).rgb * tint.rgb;
    outColor = vec4(rgb,1);
}
