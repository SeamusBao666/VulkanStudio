#pragma once
// 纯 C++ 建模。修改经度片数、纵剖面或面料配色，导出的文件和预览会一起变化。
#include <vector>
#include <cmath>
namespace balloon {
struct Vec { float x, y, z; };
inline Vec operator+(Vec a, Vec b) { return {a.x+b.x,a.y+b.y,a.z+b.z}; }
inline Vec operator-(Vec a, Vec b) { return {a.x-b.x,a.y-b.y,a.z-b.z}; }
inline Vec operator*(Vec a, float s) { return {a.x*s,a.y*s,a.z*s}; }
inline Vec cross(Vec a, Vec b) { return {a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x}; }
inline Vec unit(Vec v) { return v*(1.f/std::sqrt(v.x*v.x+v.y*v.y+v.z*v.z)); }
struct Vertex { Vec position, normal, color; };
static_assert(sizeof(Vertex)==36);
constexpr float tau=6.28318530718f;
inline Vec ring(float r,float y,float turn) { return {r*cosf(turn*tau),y,r*sinf(turn*tau)}; }

inline std::vector<Vertex> sculpt() {
    std::vector<Vertex> data;
    auto face=[&](Vec a,Vec b,Vec c,Vec color) {
        Vec normal=unit(cross(b-a,c-a));
        for(auto p:{a,b,c}) data.push_back({p,normal,color});
    };
    auto quad=[&](Vec a,Vec b,Vec c,Vec d,Vec color) {
        face(a,b,c,color); face(a,c,d,color);
    };
    constexpr Vec gold{1,.46f,.045f}, cream{1,.85f,.53f}, coral{.96f,.068f,.03f},
        navy{.012f,.043f,.11f}, jade{.01f,.41f,.42f}, wine{.48f,.015f,.049f};
    constexpr Vec silk[]={coral,gold,cream,jade,navy,jade,cream,gold,coral,wine};
    // 按经度缝合 20 片微微鼓起的气囊，每片再细分四条。纬线控制轮廓和装饰带。
    constexpr int panels=20, slices=4, n=panels*slices;
    constexpr float y[]={-.66f,-.608f,-.58f,-.41f,-.16f,.02f,.05f,.155f,.26f,.29f,
                         .48f,.68f,.88f,1.065f,1.2f,1.305f,1.36f,1.382f};
    constexpr float r[]={.202f,.207f,.23f,.327f,.539f,.708f,.732f,.81f,.865f,.875f,
                         .933f,.941f,.89f,.768f,.61f,.423f,.216f,.103f};
    auto point=[&](int row,int j) {
        float bulge=1.f+.052f*sinf((j%slices)*3.141593f/slices);
        return ring(r[row]*bulge,y[row],float(j%n)/n);
    };
    for(int j=0;j<n;j++){
        int panel=j/slices;
        for(int row=0;row<17;row++){
            Vec color=silk[panel%10];
            if(row==0||row==16) color=navy;
            if(row==1||row==5||row==8||row==15) color=gold;
            if(row==6||row==7) color=(panel+row)%2==0?cream:coral;
            quad(point(row,j),point(row+1,j),point(row+1,j+1),point(row,j+1),color);
        }
        face({0,1.394f,0},point(17,j+1),point(17,j),gold);
    }
    // 编织吊篮、包边、燃烧器与倾斜吊索。全部写入同一个网格。
    auto tube=[&](Vec a,Vec b,float radius,int sides,Vec color){
        Vec axis=unit(b-a), u=unit(cross(axis,{0,0,1}))*radius, v=cross(u,axis);
        auto edge=[&](int i){float t=tau*(i%sides)/sides;return u*cosf(t)+v*sinf(t);};
        for(int i=0;i<sides;i++){
            Vec p=edge(i), q=edge(i+1);
            quad(a+p,b+p,b+q,a+q,color);
            face(b,b+q,b+p,color); face(a,a+p,a+q,color);
        }
    };
    for(int i=0;i<12;i++){
        float u=i/12.f,v=(i+1)%12/12.f;
        auto basket=[](int k,float t){return ring(.179f+k*.005f,-1.383f+k*.035f,t);};
        for(int k=0;k<7;k++)
            quad(basket(k,u),basket(k+1,u),basket(k+1,v),basket(k,v),gold*((i+k)%2?.61f:.39f));
        face({0,-1.383f,0},basket(0,u),basket(0,v),navy);
        face({0,-1.138f,0},basket(7,v),basket(7,u),navy);
        tube(basket(7,u),basket(7,v),.022f,6,cream);
        tube(basket(0,u),basket(0,v),.013f,6,navy);
        if(i%2==0){
            tube(basket(7,u),ring(.18f,-.883f,u),.009f,6,navy);
            for(float d:{-.055f,.055f}) tube(ring(.18f,-.883f,u),ring(.205f,-.645f,u+d),.008f,6,navy);
        }
    }
    tube({0,-.958f,0},{0,-.889f,0},.098f,12,navy);
    tube({0,-.889f,0},{0,-.77f,0},.045f,8,gold);
    return data;
}
} // namespace balloon
