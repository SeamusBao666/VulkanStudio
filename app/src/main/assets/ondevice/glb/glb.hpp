#pragma once
#include <cstdint>
#include <cstring>
#include <cmath>
#include <algorithm>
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
inline uint32_t word(Bytes p){uint32_t v;std::memcpy(&v,p,4);return v;}

// 只遍历所需 JSON 字段。所有视图引用 GLB 的 JSON 块，不复制 BIN 块。
struct Json {
    std::string_view s;
    char peek(){
        auto i=s.find_first_not_of(" \t\r\n");
        require(i!=s.npos,"unexpected end of JSON");s.remove_prefix(i);
        return s.front();
    }
    void take(char c){require(peek()==c,"invalid JSON delimiter");s.remove_prefix(1);}
    std::string_view string(){
        take('"');
        for(size_t i=0;i<s.size();++i){
            if(s[i]=='\\'){++i;continue;}
            if(s[i]=='"'){auto text=s.substr(0,i);s.remove_prefix(i+1);return text;}
        }
        require(false,"unterminated JSON string");return {};
    }
    Json value(unsigned depth=0){
        require(depth<48,"JSON nesting");
        char c=peek();auto before=s;
        if(c=='"')string();
        else if(c=='{'||c=='['){
            char end=c=='{'?'}':']';
            take(c);
            if(peek()!=end)for(;;){
                if(c=='{'){string();take(':');}
                value(depth+1);
                if(peek()==end)break;
                take(',');
            }
            take(end);
        }else{
            auto n=s.find_first_of(",]} \t\r\n");
            require(n>0,"missing JSON value");s.remove_prefix(std::min(s.size(),n));
        }
        return {before.substr(0,before.size()-s.size())};
    }
    Json field(std::string_view name,bool required=true)const{
        Json j=*this;j.take('{');
        while(j.peek()!='}'){
            auto key=j.string();j.take(':');auto child=j.value();
            if(key==name)return child;
            if(j.peek()=='}')break;
            j.take(',');
        }
        require(!required,"missing required field");return {};
    }
    Json at(uint32_t index)const{
        Json j=*this;j.take('[');
        for(uint32_t i=0;;++i){
            auto item=j.value();
            if(i==index)return item;
            j.take(',');
        }
    }
    uint32_t number()const{
        uint64_t n=0;require(!s.empty(),"missing integer");
        for(char c:s){
            require(c>='0'&&c<='9',"expected unsigned integer");
            n=n*10+(c-'0');require(n<=UINT32_MAX,"integer overflow");
        }
        return uint32_t(n);
    }
    uint32_t opt(std::string_view key,uint32_t fallback=0)const{
        auto child=field(key,false);
        return child.s.empty()?fallback:child.number();
    }
};
struct Vertex {float position[3],normal[3],color[3];};
struct Attribute {Bytes data;uint32_t count,stride,component;};
struct Mesh {
    std::vector<Vertex> vertices;
    std::vector<uint32_t> indices;
    Mesh(Bytes file,size_t length){
        require(length>=28&&word(file)==0x46546c67&&word(file+4)==2&&word(file+8)==length,"GLB 2.0 header");
        size_t bytes=word(file+12);
        require(bytes%4==0&&bytes<=length-28&&word(file+16)==0x4e4f534a,"JSON chunk");
        Json root{std::string_view(reinterpret_cast<const char*>(file+20),bytes)};
        Bytes bin=file+28+bytes;
        size_t size=word(bin-8);
        require(word(bin-4)==0x004e4942&&size==length-28-bytes,"BIN chunk");
        auto buffer=root.field("buffers").at(0);
        uint32_t used=buffer.field("byteLength").number();
        require(used<=size&&buffer.field("uri",false).s.empty(),"embedded buffer");
        auto accessors=root.field("accessors"),views=root.field("bufferViews");
        auto stream=[&](Json id,bool index=false){
            auto a=accessors.at(id.number());
            auto view=views.at(a.field("bufferView").number());
            uint32_t type=a.field("componentType").number(),count=a.field("count").number();
            require(index?(type==5123||type==5125):type==5126,"unsupported component type");
            require(a.field("type").string()==(index?"SCALAR":"VEC3")&&a.field("sparse",false).s.empty(),"accessor layout");
            uint32_t width=index?(type==5123?2:4):12,stride=view.opt("byteStride",width);
            size_t offset=view.opt("byteOffset"),span=view.field("byteLength").number(),first=a.opt("byteOffset");
            require(view.field("buffer").number()==0&&count&&stride>=width&&stride<=252&&
                    offset+span<=used&&first+size_t(count-1)*stride+width<=span,"accessor out of range");
            return Attribute{bin+offset+first,count,stride,type};
        };
        auto p=root.field("meshes").at(0).field("primitives").at(0);
        require(p.opt("mode",4)==4,"expected triangles");
        auto attrs=p.field("attributes");
        auto pos=stream(attrs.field("POSITION")),normal=stream(attrs.field("NORMAL")),color=stream(attrs.field("COLOR_0"));
        auto ids=stream(p.field("indices"),true);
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
            uint32_t id=0;std::memcpy(&id,ids.data+i*ids.stride,ids.component==5123?2:4);
            require(id<vertices.size(),"index out of range");indices[i]=id;
        }
        std::printf("GLB: %zu vertices, %zu triangles\n",vertices.size(),indices.size()/3);
    }
};
}
