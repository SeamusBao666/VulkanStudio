#version 450
struct Ball {
    vec2 center, goal;
    float radius, pressed;
};
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    Ball balls[2];
} pc;
layout(location=0) out vec4 color;

void main() {
    vec2 size = vec2(pc.width, pc.height);
    float side = min(size.x, size.y);
    vec2 p = gl_FragCoord.xy;
    vec2 cell = mod(p-size*.5+side*.035, side*.07) - side*.035;
    vec3 rgb = vec3(.018,.044,.10) + vec3(.04,.10,.15)*(1.-smoothstep(.5,1.6,length(cell)));

    // 两个触点使用不同色相。圆环在目标位置，球心由 C++ 平滑跟随。
    for (int i=0; i<2; ++i) {
        Ball b = pc.balls[i];
        vec3 shadow = i==0 ? vec3(.03,.24,.77) : vec3(.66,.04,.24);
        vec3 tint = i==0 ? vec3(.10,1.,.92) : vec3(1.,.69,.12);
        float radius = b.radius * side;
        vec2 q = (p-b.center*size)/radius;
        float d = length(q), aa = 1./radius;
        float ring = abs(length(p-b.goal*size) - radius*(1.35+.06*sin(pc.time*6.)));
        rgb += b.pressed*tint*.86*(1.-smoothstep(.8,2.,ring));
        rgb += tint*.44*exp(-max(d-1.,0.)*2.5);

        // 由屏幕圆反推球面法线，计算漫反射、边缘光与高光。
        vec3 n = normalize(vec3(q,sqrt(max(0.,1.-dot(q,q)))));
        vec3 light = normalize(vec3(-.5,-.65,.7));
        float diffuse = max(0.,dot(light,n));
        float specular = pow(max(0.,dot(n,normalize(light+vec3(0,0,1)))),48.);
        vec3 sphere = mix(shadow,tint,.21+.79*diffuse);
        sphere += vec3(.96,1.,1.)*specular + tint*.62*pow(max(0.,1.-n.z),3.);
        rgb = mix(sphere,rgb,smoothstep(1.-aa,1.+aa,d));
    }
    if (pc.srgbTarget != 0) rgb = pow(rgb,vec3(2.2));
    color = vec4(rgb,1);
}
