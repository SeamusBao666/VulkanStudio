#pragma once
#include <cstdint>
#include <cstring>
#include <cmath>
#include <tiny_gltf_v3.h>
#include <cstdio>
#include <vector>
#include <string_view>

// 本例读取 GLB 2.0 的第一个网格、第一组有索引三角形。顶点坐标已烘焙到模型空间。
// 支持 float VEC3 的 POSITION、NORMAL、COLOR_0 和 16/32 位索引，无外部文件、动画或压缩。
namespace glb {
inline void require(bool ok,const char* what){
    if(!ok){std::fprintf(stderr,"GLB: %s\n",what);throw 3;}
}
using Bytes=const unsigned char*;
struct Vertex {float position[3],normal[3],color[3];};
struct Attribute {Bytes data;uint32_t count,stride,component;};
struct Mesh {
    std::vector<Vertex> vertices;
    std::vector<uint32_t> indices;
    Mesh(Bytes file,size_t length){
        tinygltf3::Model model;
        tinygltf3::ErrorStack errors;
        tg3_parse_options options;
        tg3_parse_options_init(&options);
        options.borrow_input_buffers = 1; // 模型只在本构造函数内读取，直接借用资源的 BIN 块。
        require(tg3_parse_glb(model.get(),errors.get(),file,length,"",0,&options)==TG3_OK,"GLB 2.0 data");
        require(model->meshes_count && model->meshes[0].primitives_count,"missing mesh");
        const auto& p=model->meshes[0].primitives[0];
        require(p.mode==-1 || p.mode==TG3_MODE_TRIANGLES,"expected triangles");
        auto attribute=[&](std::string_view name){
            for(uint32_t i=0;i<p.attributes_count;++i){
                auto& a=p.attributes[i];
                if(a.key.data && std::string_view(a.key.data,a.key.len)==name)return a.value;
            }
            return -1;
        };
        // SDK 负责解析格式。工程按自己的顶点布局检查类型、步长和每段数据的边界。
        auto stream=[&](int32_t id,bool index=false){
            require(id>=0 && uint32_t(id)<model->accessors_count,"missing accessor");
            const auto& a=model->accessors[id];
            require(!a.sparse.is_sparse && a.buffer_view>=0 &&
                    uint32_t(a.buffer_view)<model->buffer_views_count,"accessor view");
            const auto& view=model->buffer_views[a.buffer_view];
            require(view.buffer==0 && model->buffers_count && !model->buffers[0].uri.len,"embedded buffer");
            auto data=model->buffers[0].data;
            uint32_t type=a.component_type;
            require(index?(type==TG3_COMPONENT_TYPE_UNSIGNED_SHORT || type==TG3_COMPONENT_TYPE_UNSIGNED_INT)
                         :type==TG3_COMPONENT_TYPE_FLOAT,"unsupported component type");
            require(a.type==(index?TG3_TYPE_SCALAR:TG3_TYPE_VEC3) && !a.normalized,"accessor layout");
            uint32_t width=index?(type==TG3_COMPONENT_TYPE_UNSIGNED_SHORT?2:4):12;
            uint32_t stride=view.byte_stride?view.byte_stride:width;
            require(data.data && view.byte_offset<=data.count && view.byte_length<=data.count-view.byte_offset &&
                    a.byte_offset<=view.byte_length && a.count && a.count<=UINT32_MAX &&
                    stride>=width && stride<=252 && (a.count-1)*stride+width<=view.byte_length-a.byte_offset,
                    "accessor out of range");
            return Attribute{data.data+view.byte_offset+a.byte_offset,uint32_t(a.count),stride,type};
        };
        auto pos=stream(attribute("POSITION")),normal=stream(attribute("NORMAL")),color=stream(attribute("COLOR_0"));
        auto ids=stream(p.indices,true);
        require(pos.count==normal.count&&pos.count==color.count&&ids.count%3==0,"attribute counts");
        vertices.resize(pos.count);indices.resize(ids.count);
        for(size_t i=0;i<vertices.size();i++){
            auto& v=vertices[i];
            std::memcpy(v.position,pos.data+i*pos.stride,12);
            std::memcpy(v.normal,normal.data+i*normal.stride,12);
            std::memcpy(v.color,color.data+i*color.stride,12);
            for(int k=0;k<3;++k)require(std::isfinite(v.position[k])&&std::isfinite(v.normal[k])&&std::isfinite(v.color[k]),"invalid float");
        }
        for(size_t i=0;i<indices.size();i++){
            uint32_t id=0;std::memcpy(&id,ids.data+i*ids.stride,ids.component==TG3_COMPONENT_TYPE_UNSIGNED_SHORT?2:4);
            require(id<vertices.size(),"index out of range");indices[i]=id;
        }
        std::printf("GLB: %zu vertices, %zu triangles\n",vertices.size(),indices.size()/3);
    }
};
}
