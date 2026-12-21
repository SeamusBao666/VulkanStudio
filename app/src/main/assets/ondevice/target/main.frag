#version 450
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    float x, y, radius, flash;
    int score;
} pc;
layout(location=0) out vec4 color;

float segment(vec2 p, vec2 a, vec2 b) {
    vec2 delta = b-a;
    float t = clamp(dot(p-a,delta)/dot(delta,delta),0.0,1.0);
    return 1.0 - smoothstep(0.041,0.067,length(p-a-delta*t));
}

// 从顶部开始顺时针排列六个边段，最后一段在中间。
float digit(vec2 p, int num) {
    const int masks[10] = int[10](63,6,91,79,102,109,125,7,127,111);
    const vec2 points[7] = vec2[7](vec2(-.23,-.46), vec2(.23,-.46), vec2(.23,0),
        vec2(.23,.46), vec2(-.23,.46), vec2(-.23,0), vec2(.23,0));
    float result=0.0;
    for (int i=0; i<7; ++i) {
        vec2 a = i==6 ? points[5] : points[i];
        vec2 b = i==6 ? points[6] : points[(i+1)%6];
        if ((masks[num] & (1<<i)) != 0)
            result=max(result,segment(p,a,b));
    }
    return result;
}

void main() {
    vec2 size=vec2(pc.width,pc.height);
    float side=min(size.x,size.y);
    vec2 uv=gl_FragCoord.xy/size;
    vec2 q=(uv-vec2(pc.x,pc.y))*size/side;
    vec3 cyan=vec3(0.10,0.96,0.87);
    vec3 ink=mix(cyan,vec3(1.0,0.76,0.27),pc.flash);
    float radius=pc.radius;
    float d=length(q);
    float px=1.0/side;
    vec3 rgb=vec3(0.02,0.045,0.105) + vec3(0.02,0.05,0.08)*(1.0-length(uv-.5));
    rgb += ink * 0.32*exp(-max(0.0,d-radius)*84.0);
    float disc=1.0-smoothstep(radius-px,radius+px,d);
    float gap=1.0-smoothstep(0.008-px,0.008+px,abs(d-0.65*radius));
    rgb=mix(rgb,ink*(1.0-0.85*gap),disc);
    float pulse=abs(d-radius*(1.0+1.2*(1.0-pc.flash)));
    rgb+=ink*pc.flash*(1.0-smoothstep(px,3.0*px,pulse));

    vec2 p=(uv-vec2(.5,.12))*size/(.087*side);
    if (abs(p.y)<.6 && abs(p.x)<1.05) {
        int column=int(floor(p.x/.71+1.5));
        int divisor=column==0?100:column==1?10:1;
        p.x-=(float(column)-1.0)*.71;
        rgb=mix(rgb,vec3(.91,1,.98),digit(p,(pc.score/divisor)%10));
    }
    if (pc.srgbTarget!=0) rgb=pow(rgb,vec3(2.2));
    color=vec4(rgb,1.0);
}
