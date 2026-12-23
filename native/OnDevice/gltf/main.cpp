// 运行后点「运行文件」保存输出，再导入文件或整目录，重跑验证三角形。
#include <studio_files.hpp>
#include <tiny_gltf_v3.h>
#include <cstdio>
#include <cstring>
#include <cstdlib>

namespace fs = std::filesystem;
namespace files = studio::files;

// SDK 传来相对引用。只在当前模型目录下查找，不把 URI 当成本地绝对路径。
int32_t external(uint8_t** out, uint64_t* size, const char* uri, uint32_t n, void* user) {
    try {
        auto& base = *static_cast<fs::path*>(user);
        auto data = files::read_bytes(files::under(base.c_str(), std::string(uri, n)));
        auto copy = static_cast<uint8_t*>(std::malloc(data.size()));
        if (!copy) return 0;
        if (!data.empty()) std::memcpy(copy, data.data(), data.size());
        *out = copy;
        *size = data.size();
        return 1;
    } catch (...) { return 0; }
}

bool verify(const fs::path& file, const tg3_buffer& original) {
    auto bytes = files::read_bytes(file);
    auto base = file.parent_path();
    tg3_parse_options opts;
    tg3_parse_options_init(&opts);
    opts.fs.user_data = &base;
    opts.fs.read_file = external;
    opts.fs.free_file = [](uint8_t* p, uint64_t, void*) { std::free(p); };
    tinygltf3::ErrorStack errors;
    tinygltf3::Model model;
    auto result = tinygltf3::parse(model, errors, bytes.data(), bytes.size(), "", &opts);
    bool ok = result == TG3_OK && model->meshes_count == 1 && model->nodes_count == 1 &&
        model->buffers_count == 1 && model->buffers[0].data.count == original.data.count &&
        !std::memcmp(model->buffers[0].data.data, original.data.data, original.data.count);
    std::printf("%s · %zu bytes · %s\n", file.c_str(), bytes.size(), ok ? "triangle OK" : "invalid triangle");
    return ok;
}

bool generate(const tg3_model& source, const fs::path& file) {
    tinygltf3::ErrorStack errors;
    tg3_write_options options;
    tg3_write_options_init(&options);
    options.write_binary = file.extension() == ".glb";
    options.embed_buffers = !options.write_binary && !source.buffers[0].uri.len;
    uint8_t* bytes = nullptr;
    uint64_t length = 0;
    if (tg3_write_to_memory(&source, errors.get(), &bytes, &length, &options) != TG3_OK)
        return false;
    try { files::write_bytes(file, bytes, length); }
    catch (...) { tg3_write_free(bytes, &options); throw; }
    tg3_write_free(bytes, &options);
    return verify(file, source.buffers[0]);
}

int main() try {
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
    // 两个独立文件，以及一个需要保留子目录的版本。
    if (!generate(model, files::output("triangle.glb")) ||
        !generate(model, files::output("triangle.gltf"))) return 1;
    constexpr char uri[] = "data/positions.bin";
    buffer.uri = {uri, sizeof(uri)-1};
    files::write_bytes(files::output("scene/data/positions.bin"), xyz, sizeof(xyz));
    if (!generate(model, files::output("scene/triangle.gltf"))) return 2;

    int checked = 0;
    for (auto& entry : fs::recursive_directory_iterator(files::input())) {
        auto path = entry.path();
        if (entry.is_regular_file() && (path.extension() == ".glb" || path.extension() == ".gltf")) {
            if (!verify(path, buffer)) return 3;
            ++checked;
        }
    }
    std::printf("TinyGLTF round-trip OK · imported=%d\n", checked);
    return 0;
} catch (const std::exception& e) {
    std::fprintf(stderr, "File error: %s\n", e.what());
    return 4;
}
