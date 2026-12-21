#version 450
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    float x, y, angle, radius;
} pc;
layout(location=0) out vec3 tint;

void main() {
    // 两个直角三角形拼成矩形，前 3 个顶点可以单独绘制。
    const vec2 corners[6]=vec2[6](vec2(0,0),vec2(1,0),vec2(1,1),
                                  vec2(0,0),vec2(1,1),vec2(0,1));
    vec2 corner=corners[gl_VertexIndex];
    vec2 extent=vec2(pc.width,pc.height);
    float span=pc.radius*min(extent.x,extent.y);
    float c=cos(pc.angle), s=sin(pc.angle);
    vec2 pixelOffset=mat2(c,s,-s,c)*(span*corner*vec2(1.0,0.34));
    vec2 uv=vec2(pc.x,pc.y)+pixelOffset/extent;
    gl_Position=vec4(uv*2.0-1.0,0,1);

    vec3 dye=vec3(0.54+0.46*c,0.57+0.40*s,0.88-0.12*c);
    tint=mix(vec3(.86,.98,1.0),dye,corner.x)*(1.0-0.2*corner.y);
    if (pc.srgbTarget!=0) tint=pow(tint,vec3(2.2));
}
