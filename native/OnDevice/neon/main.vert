#version 450
// 同一个三角形覆盖整个视口，像素位置在片元着色器中用 gl_FragCoord 读取。
void main() {
    vec2 p = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    gl_Position = vec4(2.0*p - 1.0, 0, 1);
}
