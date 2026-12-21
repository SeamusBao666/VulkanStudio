#version 450
layout(location=0) in vec4 position;
layout(location=1) in vec4 color;
layout(location=2) in vec4 texcoord;
layout(location=0) out vec4 tint;
layout(location=1) out vec3 uv;
layout(set=0,binding=0) uniform Camera { mat4 mvp; } camera;

void main() {
    gl_Position = camera.mvp * position;
    tint = color;
    uv = texcoord.xyz;
}
