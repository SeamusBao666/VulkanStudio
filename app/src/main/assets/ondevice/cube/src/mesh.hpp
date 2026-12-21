#pragma once
#include <stdint.h>
#include <vector>

// 位置、法线与纹理坐标交错存储，顺序和 main.vert 的 location 一致。
struct Vertex {
    float position[3], normal[3], uv[2];
};
struct Mesh {
    std::vector<Vertex> vertices;
    std::vector<uint16_t> indices;
};

Mesh makeCube();
