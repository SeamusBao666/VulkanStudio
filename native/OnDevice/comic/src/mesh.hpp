#pragma once
#include <stdint.h>
#include <vector>

// 位置、法线与纹理坐标交错存储，顺序和 main.vert 的 location 一致。
struct Vertex {
    float position[3], normal[3], uv[2];
};
enum Part : uint32_t { Sky, Block, Puff, Lance, Orbit, Spark, PartCount };

struct Mesh {
    std::vector<Vertex> vertices;
    std::vector<uint16_t> indices;
    uint32_t start[PartCount + 1]{};
};

struct V3 {
    float x, y, z;
};

// 每个实例由位置、三个局部坐标轴和四个材质参数组成。
struct Instance {
    V3 center;
    float kind;
    V3 axisX;
    float heat;
    V3 axisY;
    float phase;
    V3 axisZ;
    float variant;
};
static_assert(sizeof(Instance) == 64, "Instance layout");

struct Scene {
    static constexpr uint32_t capacity = 512;
    std::vector<Instance> batch[PartCount];
    float age = 0.23f;
    float time = 0.0f;
    float yaw = -0.22f;
    float pitch = 0.13f;
    uint32_t seed = 17;
    void build();
};

Mesh makeSceneMesh();
