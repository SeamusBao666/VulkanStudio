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
    // 实例 0 位于中心。其他星星共用一个网格，公转和自转独立。
    float angle=(id-1.0)*6.2831853/12.0 + t*0.32;
    float scale=id==0.0 ? 0.40 : 0.156+0.02*sin(2.0*t+id);
    p=rotate(t*(0.50+id*0.11) + id)*p*scale;
    if (id>0.0) p+=0.75*vec2(cos(angle),sin(angle));
    vec3 hue=id==0.0 ? vec3(1,0.53,0.10) : 0.55+0.45*cos(id*0.52+vec3(0,2,4));
    tint.rgb=mix(vec3(1),hue,texcoord.x);
    vec2 ratio = min(pc.view.x,pc.view.y) / pc.view.xy;
    gl_Position = vec4(p * ratio + pc.touch.xy * pc.view.w * 0.74, 0, 1);
    uv = texcoord.xyz;
}
