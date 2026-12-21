#version 450
layout(location=0) in vec4 position;
layout(location=1) in vec4 color;
layout(location=2) in vec4 texcoord;
layout(location=0) out vec4 tint;
layout(location=1) out vec3 uv;
layout(push_constant) uniform Input { vec4 view; vec4 touch; } pc;

mat2 rotate(float angle) {
    float c=cos(angle), s=sin(angle);
    return mat2(c,s,-s,c);
}

void main() {
    vec2 p = position.xy;
    tint = color;
    p=rotate(sin(pc.view.z)*0.21)*p;
    vec2 ratio = min(pc.view.x,pc.view.y) / pc.view.xy;
    gl_Position = vec4(p * ratio + pc.touch.xy * pc.view.w * 0.74, 0, 1);
    uv = texcoord.xyz;
}
