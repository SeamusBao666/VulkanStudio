#version 450
struct Vertex {
    vec4 position;
    vec4 color;
};
layout(push_constant) uniform Triangle {
    Vertex vertices[3];
} pc;
layout(location = 0) out vec4 tint;

void main() {
    int i = gl_VertexIndex % 3;
    gl_Position = pc.vertices[i].position;
    tint = pc.vertices[i].color;
}
