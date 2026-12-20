#version 450
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    float x, y, radius;
    float goalX, goalY, pressed;
} pc;
layout(location=0) out vec4 color;

void main() {
    vec2 size = vec2(pc.width, pc.height);
    float side = min(size.x, size.y);
    vec2 p = gl_FragCoord.xy;
    vec2 center = vec2(pc.x, pc.y) * size;
    vec2 goal = vec2(pc.goalX, pc.goalY) * size;
    float radius = pc.radius * side;
    vec2 q = (p-center) / radius;
    float d = length(q);
    float aa = 1.0 / radius;

    // 等距点阵与按下时的细圆环标明参考坐标。
    vec2 cell = mod(p-size*0.5+side*0.035, side*0.07) - side*0.035;
    vec3 background = vec3(0.018,0.044,0.10) + vec3(0.04,0.10,0.15) *
                      (1.0 - smoothstep(0.5,1.6,length(cell)));
    float ring = abs(length(p-goal) - 1.35*radius);
    background += pc.pressed * vec3(0.26,0.81,0.90) * (1.0-smoothstep(0.8,2.0,ring));
    background += vec3(0.0,0.45,0.63)*exp(-max(d-1.0,0.0)*2.5);

    // 由屏幕圆反推出球面法线，计算蓝色漫反射、边缘光与高光。
    vec3 n = normalize(vec3(q, sqrt(max(0.0,1.0-dot(q,q)))));
    vec3 light = normalize(vec3(-0.5,-0.65,0.7));
    float diffuse = max(0.0,dot(light,n));
    float specular = pow(max(0.0,dot(n, normalize(light+vec3(0,0,1)))),48.0);
    vec3 ball = mix(vec3(0.03,0.31,0.76), vec3(0.10,1.0,0.92), 0.24+0.76*diffuse);
    ball += vec3(0.88,1.0,1.0)*specular + vec3(0.32,0.56,0.7)*pow(1.0-n.z,3.0);
    vec3 rgb = mix(ball, background, smoothstep(1.0-aa,1.0+aa,d));
    if (pc.srgbTarget != 0) rgb = pow(rgb, vec3(2.2));
    color = vec4(rgb, 1);
}
