#version 450
// 仅用三个顶点覆盖整个视口，光栅器会裁掉边界外的部分。
void main() {
    const vec2 corners[3] = vec2[3](vec2(-1,-1), vec2(3,-1), vec2(-1,3));
    gl_Position = vec4(corners[gl_VertexIndex], 0, 1);
}
