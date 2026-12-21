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
    float t=pc.view.z, id=float(gl_InstanceIndex);
    // 两条次级命令缓冲分别推送 0 或 1。两组叶片反向旋转。
    bool outer=pc.touch.w>0.5;
    float angle=id*6.2831853/24.0+t*(outer ? 0.38 : -0.62);
    p.y*=outer ? 1.0 : -0.56;
    p.x+= (outer ? 0.74 : 0.33) + 0.032*sin(5.0*angle+t*2.0);
    p=rotate(angle)*p;
    vec3 hue=outer ? vec3(0.10,0.98,0.87) : vec3(1.0,0.70,0.15);
    tint.rgb=mix(outer ? vec3(0.26,0.16,0.89) : vec3(0.96,0.10,0.32),hue,texcoord.x);
    vec2 ratio = min(pc.view.x,pc.view.y) / pc.view.xy;
    gl_Position = vec4(p * ratio + pc.touch.xy * pc.view.w * 0.74, 0, 1);
    uv = texcoord.xyz;
}
