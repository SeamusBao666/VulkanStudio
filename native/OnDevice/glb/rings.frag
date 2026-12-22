#version 450
layout(location=0) in vec3 n;
layout(location=1) in vec3 dye;
layout(location=2) in vec3 viewDir;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion, orbit;} c;
void main(){
    float facing=dot(normalize(n),normalize(viewDir));
    if(facing<=0.)discard;
    // 近侧更亮，远侧淡出。船体的深度会遮住背后的圆弧。
    vec3 center=vec3(0.,-.035+.023*sin(c.eye.w*c.settings.z*1.6),-c.settings.x);
    vec3 toEye=c.eye.xyz+vec3(c.motion.x,0.,c.motion.y)-center;
    float front=smoothstep(-.3,.3,dot(normalize(toEye),toEye-viewDir));
    vec3 rgb=dye*(.66+.34*facing)+.11*pow(facing,8.);
    color=vec4(c.settings.y>.5?rgb:pow(rgb,vec3(1./2.2)),mix(.38,.86,front));
}
