#version 450
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=0) out vec2 texCoord;
layout(location=1) out vec3 worldNormal;
layout(location=2) out vec3 toEye;

layout(push_constant) uniform Camera {
    float yaw, pitch;
    float scaleX, scaleY;
    int srgbTarget;
} camera;

void main() {
    // 绕 Y 轴，再绕 X 轴。GLSL 的矩阵按列书写。
    vec2 c = cos(vec2(camera.yaw, camera.pitch));
    vec2 s = sin(vec2(camera.yaw, camera.pitch));
    mat3 yaw   = mat3(c.x,0,-s.x,  0,1,0,  s.x,0,c.x);
    mat3 pitch = mat3(1,0,0,  0,c.y,s.y,  0,-s.y,c.y);
    mat3 model = pitch * yaw;
    vec3 p = model * position;
    texCoord = uv;
    worldNormal = model * normal;
    toEye = vec3(0,0,6) - p;
    // 透视投影。Vulkan 深度为 [0,1]，正高度视口的屏幕 Y 轴向下。
    float w = toEye.z;
    const float nearZ = 1.0, farZ = 12.0;
    float z = (w - nearZ) * farZ / (farZ - nearZ);
    float center = 0.18 * sin(2.0 * camera.pitch);
    gl_Position = vec4(p.x * camera.scaleX, -(p.y + center) * camera.scaleY, z, w);
}
