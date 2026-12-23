// 不需要资源文件、窗口或头显。修改顶点后，记得同步更新包围盒。
#include <tiny_gltf_v3.h>
#include <cstdio>
#include <cstring>

// 同一个模型分别写成带 data URI 的 glTF 和带 BIN 块的 GLB。
bool roundTrip(const tg3_model& source, bool binary) {
    tinygltf3::ErrorStack errors;
    tg3_write_options options;
    tg3_write_options_init(&options);
    options.write_binary = binary;
    options.embed_buffers = !binary;
    uint8_t* bytes = nullptr;
    uint64_t length = 0;
    auto result = tg3_write_to_memory(&source, errors.get(), &bytes, &length, &options);
    tinygltf3::Model model;
    if (result == TG3_OK)
        result = tinygltf3::parse(model, errors, bytes, length);
    // 默认读取方式会复制顶点数据。使用 borrow_input_buffers 时需保留输入。
    tg3_write_free(bytes, &options);
    if (result != TG3_OK) {
        std::fprintf(stderr, "TinyGLTF error %d\n", int(result));
        return false;
    }
    auto original = source.buffers[0].data;
    if (model->meshes_count != 1 || model->buffers_count != 1 ||
        model->buffers[0].data.count != original.count ||
        std::memcmp(model->buffers[0].data.data, original.data, original.count) != 0)
        return false;
    std::printf("%s: %llu bytes, %u mesh, %u node\n", binary ? "GLB" : "glTF",
                (unsigned long long)length, model->meshes_count, model->nodes_count);
    return true;
}

int main() {
    // 一块二进制数据，一个视图，一个 POSITION 属性。每三个顶点组成一个三角形。
    const float xyz[] = {-1,-1,0,  1,-1,0,  0,1,0};
    const double lower[] = {-1,-1,0}, upper[] = {1,1,0};
    tg3_buffer buffer{};
    buffer.data = {reinterpret_cast<const uint8_t*>(xyz), sizeof(xyz)};
    buffer.byte_length = sizeof(xyz);
    tg3_buffer_view view{};
    view.byte_length = sizeof(xyz);
    view.target = TG3_TARGET_ARRAY_BUFFER;
    tg3_accessor positions{};
    positions.type = TG3_TYPE_VEC3;
    positions.component_type = TG3_COMPONENT_TYPE_FLOAT;
    positions.count = 3;
    positions.min_values = lower;
    positions.max_values = upper;
    positions.min_values_count = positions.max_values_count = 3;

    tg3_str_int_pair attribute{{"POSITION", 8}, 0};
    tg3_primitive triangle{};
    triangle.attributes = &attribute;
    triangle.attributes_count = 1;
    triangle.indices = triangle.material = -1;
    triangle.mode = TG3_MODE_TRIANGLES;
    tg3_mesh mesh{};
    mesh.primitives = &triangle;
    mesh.primitives_count = 1;
    tg3_node node{};
    node.mesh = 0;
    node.camera = node.skin = node.light = node.emitter = -1;
    node.rotation[3] = 1;
    node.scale[0] = node.scale[1] = node.scale[2] = 1;
    int32_t root = 0;
    tg3_scene scene{};
    scene.nodes = &root;
    scene.nodes_count = 1;

    // 写入时只借用上面的局部变量。索引从 0 开始，默认场景为第一个场景。
    tg3_model model{};
    model.asset.version = {"2.0", 3};
    model.buffers = &buffer;       model.buffers_count = 1;
    model.buffer_views = &view;    model.buffer_views_count = 1;
    model.accessors = &positions;  model.accessors_count = 1;
    model.meshes = &mesh;          model.meshes_count = 1;
    model.nodes = &node;           model.nodes_count = 1;
    model.scenes = &scene;         model.scenes_count = 1;
    if (!roundTrip(model, false) || !roundTrip(model, true)) return 1;
    std::puts("TinyGLTF round-trip OK");
    return 0;
}
