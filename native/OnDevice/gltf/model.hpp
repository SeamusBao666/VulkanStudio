#pragma once
#include "balloon.hpp"
#include <algorithm>
#include <stdexcept>
#include <studio_files.hpp>
#include <tiny_gltf_v3.h>
#include <cstdio>
#include <cstring>
#include <cstdlib>

namespace balloon {
namespace fs = std::filesystem;
namespace files = studio::files;

// SDK 传来相对引用。只在当前模型目录下查找，不把 URI 当成本地绝对路径。
inline int32_t external(uint8_t** out, uint64_t* size, const char* uri, uint32_t n, void* user) {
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

inline bool verify(const fs::path& file, const tg3_buffer& original, std::vector<Vertex>* preview=nullptr) {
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
    // 预览只用从磁盘 GLB 解析回来的那份顶点数据。校验本例约定的交错布局。
    if(ok && preview){
        if(model->meshes[0].primitives_count!=1 || model->accessors_count!=3 ||
           model->buffer_views_count!=1 || model->buffer_views[0].byte_stride!=sizeof(Vertex) ||
           model->buffer_views[0].byte_offset!=0 || model->buffer_views[0].byte_length!=original.data.count)
            return false;
        for(unsigned i=0;i<3;i++){
            auto& a=model->accessors[i];
            if(a.byte_offset!=i*sizeof(Vec)||a.buffer_view!=0||a.type!=TG3_TYPE_VEC3||
               a.component_type!=TG3_COMPONENT_TYPE_FLOAT||a.count!=original.data.count/sizeof(Vertex))return false;
        }
        preview->resize(original.data.count/sizeof(Vertex));
        std::memcpy(preview->data(),model->buffers[0].data.data,original.data.count);
    }
    if(preview)std::printf("GLB readback: %zu vertices, %zu bytes\n",preview->size(),bytes.size());
    return ok;
}

inline bool generate(const tg3_model& source, const fs::path& file, std::vector<Vertex>* preview=nullptr) {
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
    return verify(file, source.buffers[0],preview);
}

// 不依赖 Vulkan。在普通控制台工程里也能用 balloon::build()。
inline std::vector<Vertex> build() {
    auto data=sculpt();
    double lower[]={10,10,10}, upper[]={-10,-10,-10};
    for(auto& v:data){
        const double p[]={v.position.x,v.position.y,v.position.z};
        for(int i=0;i<3;i++){
            lower[i]=std::min(lower[i],p[i]);
            upper[i]=std::max(upper[i],p[i]);
        }
    }
    tg3_buffer buffer{};
    buffer.data={reinterpret_cast<const uint8_t*>(data.data()),data.size()*sizeof(Vertex)};
    buffer.byte_length=buffer.data.count;
    tg3_buffer_view view{};
    view.byte_length=buffer.byte_length;
    view.byte_stride=sizeof(Vertex);
    view.target=TG3_TARGET_ARRAY_BUFFER;
    tg3_accessor attr[3]{};
    for(int i=0;i<3;i++){
        attr[i].type=TG3_TYPE_VEC3;
        attr[i].component_type=TG3_COMPONENT_TYPE_FLOAT;
        attr[i].count=data.size();
        attr[i].byte_offset=i*sizeof(Vec);
    }
    attr[0].min_values=lower;
    attr[0].max_values=upper;
    attr[0].min_values_count=attr[0].max_values_count=3;
    tg3_str_int_pair fields[]={{{"POSITION",8},0},{{"NORMAL",6},1},{{"COLOR_0",7},2}};
    tg3_primitive prim{};
    prim.attributes=fields; prim.attributes_count=3;
    prim.indices=prim.material=-1;
    prim.mode=TG3_MODE_TRIANGLES;
    tg3_mesh mesh{};
    mesh.primitives = &prim;
    mesh.name = {"Balloon",7};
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
    model.accessors = attr;        model.accessors_count = 3;
    model.meshes = &mesh;          model.meshes_count = 1;
    model.nodes = &node;           model.nodes_count = 1;
    model.scenes = &scene;         model.scenes_count = 1;
    std::vector<Vertex> preview;
    if(!generate(model,files::output("Balloon.glb"),&preview) ||
       !generate(model,files::output("Balloon.gltf")))throw std::runtime_error("GLB / glTF readback failed");
    constexpr char uri[]="data/mesh.bin";
    buffer.uri={uri,sizeof(uri)-1};
    files::write_bytes(files::output("scene/data/mesh.bin"),buffer.data.data,buffer.data.count);
    if(!generate(model,files::output("scene/Balloon.gltf")))throw std::runtime_error("external BIN failed");
    int checked=0;
    for(auto& entry:fs::recursive_directory_iterator(files::input())){
        auto p=entry.path();
        if(entry.is_regular_file()&&(p.extension()==".glb"||p.extension()==".gltf")&&verify(p,buffer))++checked;
    }
    std::printf("TinyGLTF round-trip OK · imported=%d\n",checked);
    std::fflush(stdout);
    return preview;
}
} // namespace balloon
