#version 450
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec3 albedo;
layout(location=0) out vec3 n;
layout(location=1) out vec3 dye;
layout(location=2) out vec3 viewDir;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion, orbit;} c;
mat2 turn(float a){return mat2(cos(a),sin(a),-sin(a),cos(a));}
vec3 orient(vec3 p){
    p.xz=turn(c.orbit.x)*p.xz;
    p.yz=turn(c.orbit.y)*p.yz;
    return p;
}
void main(){
    float t=c.eye.w*c.settings.z;
    vec3 world=orient(position)+vec3(0.,-.035+.023*sin(t*1.6),-c.settings.x);
    vec3 delta=world-c.eye.xyz-vec3(c.motion.x,0.,c.motion.y);
    vec3 q=-c.rotation.xyz;
    vec3 p=delta+2.*cross(q,cross(q,delta)+c.rotation.w*delta);
    // 双眼使用各自的姿态和非对称 FOV。Vulkan 深度范围为 [0,1]。
    float w=-p.z;
    vec2 clip=(2.*p.xy-w*(c.limits.yw+c.limits.xz))/(c.limits.yw-c.limits.xz);
    gl_Position=vec4(clip,(w-.035)*(40./(40.-.035)),w);
    viewDir=-delta;n=orient(normal);dye=albedo;
}
