#version 450
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    float x, y, pressed;
} pc;
layout(location=0) out vec4 outColor;

// 改色试验：把 ice 换成 vec3(1.0, 0.45, 0.05)。
void main() {
    vec2 uv = gl_FragCoord.xy / vec2(pc.width, pc.height);
    float t = pc.time;
    vec2 p = uv - 0.5;
    p.x *= pc.width / pc.height;
    vec2 d = uv - vec2(pc.x, pc.y);
    d.x *= pc.width / pc.height;
    float r = length(d);
    p.y += pc.pressed * cos(27.0*r - 5.0*t) * 0.06 / (1.0 + r*4.0);
    float wave = p.y + 0.12*sin(4.0*p.x + t)
               + 0.056*sin(7.0*p.x - 1.7*t + p.y*5.0);
    vec3 ice = vec3(0.06, 0.94, 0.83);
    vec3 violet = vec3(0.48, 0.11, 1.0);
    vec3 sky = vec3(0.008, 0.013, 0.045);
    float glint = 0.6 + 0.4*cos(85.0*wave + t*2.0);
    vec3 ribbon = mix(ice, violet, smoothstep(-0.25, 0.25, wave + p.x*0.5));
    sky += ribbon * exp(-abs(wave)*9.0) * (0.72 + 0.28*glint);
    sky += 0.38 * ice * exp(-abs(wave + 0.09)*46.0);
    sky += vec3(0.45, 0.26, 0.3)*exp(-abs(wave)*160.0);
    if (pc.srgbTarget != 0) sky = pow(sky, vec3(2.2));
    outColor = vec4(sky, 1.0);
}
