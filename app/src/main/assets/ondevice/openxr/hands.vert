#version 450
layout(location=0) in vec4 jointA;      // xyz 米，w 半径
layout(location=1) in vec4 jointB;      // w 为 1 表示关节
layout(location=2) in vec4 tint;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion;} c;
layout(location=0) out vec2 ray;
layout(location=1) flat out vec3 basis; // 起点的视平面坐标与投影半径
layout(location=2) flat out vec3 tip;
layout(location=3) flat out vec4 ink;

vec3 local(vec3 p){
    vec3 v=p-c.eye.xyz,q=-c.rotation.xyz;
    return v+2.*cross(q,cross(q,v)+c.rotation.w*v);
}
void main(){
    vec3 a=local(jointA.xyz), b=local(jointB.xyz);
    // 追踪点靠近相机或位于背面时，避免在视野中产生超大线段。
    if(max(a.z,b.z)>-.045){gl_Position=vec4(2,2,0,1);return;}
    basis=vec3(a.xy,jointA.w)/-a.z;
    tip=vec3(b.xy,jointA.w)/-b.z;
    vec2 along=tip.xy-basis.xy;
    vec2 u=dot(along,along)>1e-10?normalize(along):vec2(1,0);
    vec2 v=vec2(-u.y,u.x);
    const vec2 corners[6]=vec2[6](vec2(-1,-1),vec2(1,-1),vec2(-1,1),vec2(-1,1),vec2(1,-1),vec2(1,1));
    vec2 corner=corners[gl_VertexIndex];
    ray=(corner.x<0.?basis.xy:tip.xy)+(u*corner.x+v*corner.y)*max(basis.z,tip.z)*1.65;
    vec2 uv=(ray-c.limits.xz)/(c.limits.yw-c.limits.xz);
    gl_Position=vec4(uv*2.-1.,0.,1.);
    ink=vec4(c.settings.y>.5?pow(tint.rgb,vec3(2.2)):tint.rgb,jointB.w);
}
