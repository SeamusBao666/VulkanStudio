#include "mesh.hpp"
#include <cmath>

// 每面各用一组顶点，边界处位置与法线连续，但 UV 可以各自从 0 到 1。
Mesh makeCube() {
    Mesh mesh;
    constexpr float radius = 0.11f;  // 圆角半径，可试 0.04 或 0.2
    constexpr float r = 1.0f - radius;
    constexpr float axis[] = {-1, -r-radius*0.6f, -r-radius*0.3f, -r,
                                r,  r+radius*0.3f,  r+radius*0.6f,  1};
    constexpr int n = sizeof(axis) / sizeof(float);
    // (正面、背面、右、左、上、下) 对应的法线、贴图向右和向下的方向。
    struct Face { int normal[3], right[3], down[3]; };
    const Face faces[] = {
        {{ 0, 0, 1}, { 1, 0, 0}, {0,-1, 0}},
        {{ 0, 0,-1}, {-1, 0, 0}, {0,-1, 0}},
        {{ 1, 0, 0}, { 0, 0,-1}, {0,-1, 0}},
        {{-1, 0, 0}, { 0, 0, 1}, {0,-1, 0}},
        {{ 0, 1, 0}, { 1, 0, 0}, {0, 0, 1}},
        {{ 0,-1, 0}, { 1, 0, 0}, {0, 0,-1}}
    };
    for (const auto& face : faces) {
        int base = int(mesh.vertices.size());
        for (float y : axis) for (float x : axis) {
            Vertex v{};
            // 将方盒上的点投向内层小方盒，再沿单位法线外扩一段半径。
            float length2 = 0;
            for (int k = 0; k < 3; ++k) {
                float p = face.normal[k] + x * face.right[k] + y * face.down[k];
                v.position[k] = fminf(r, fmaxf(-r, p));
                v.normal[k] = p - v.position[k];
                length2 += v.normal[k] * v.normal[k];
            }
            float inv = 1.0f / sqrtf(length2);
            for (int k = 0; k < 3; ++k) {
                v.normal[k] *= inv;
                v.position[k] += radius * v.normal[k];
            }
            v.uv[0] = (x + 1) * 0.5f;
            v.uv[1] = (y + 1) * 0.5f;
            mesh.vertices.push_back(v);
        }
        // 每个小格子用两个三角形，按外侧逆时针顺序排列。
        for (int y = 0; y < n-1; ++y) for (int x = 0; x < n-1; ++x) {
            int a = base + y*n + x;
            for (int i : {a, a+n, a+1, a+1, a+n, a+n+1})
                mesh.indices.push_back(uint16_t(i));
        }
    }
    return mesh;
}
