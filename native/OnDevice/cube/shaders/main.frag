#version 450
layout(set=0,binding=0) uniform sampler2D artwork;
layout(location=0) in vec2 texCoord;
layout(location=1) in vec3 worldNormal;
layout(location=2) in vec3 toEye;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {
    float yaw, pitch;
    float scaleX, scaleY;
    int srgbTarget;
} camera;

void main() {
    vec4 texel = texture(artwork, texCoord);
    vec3 paint = mix(vec3(0.08,0.25,0.52), texel.rgb, texel.a);
    vec3 albedo = pow(paint, vec3(2.2)); // 将 PNG 的显示色近似转换到线性空间
    vec3 n = normalize(worldNormal);
    vec3 v = normalize(toEye);
    vec3 light = normalize(vec3(-0.45, 0.82, 0.55));
    float diffuse = max(dot(n, light), 0.0);
    float gloss = pow(max(dot(n, normalize(light + v)), 0.0), 56.0);
    float rim = pow(1.0 - max(dot(n,v), 0.0), 3.0);
    vec3 rgb = albedo * (vec3(0.39,0.44,0.55) + diffuse * 0.85);
    rgb += gloss * vec3(0.55,0.62,0.68) + rim * vec3(0.08,0.27,0.42);
    // sRGB 交换链由硬件编码，UNORM 交换链则手动做近似伽马校正。
    if (camera.srgbTarget == 0) rgb = pow(rgb, vec3(1.0 / 2.2));
    color = vec4(rgb, 1);
}
