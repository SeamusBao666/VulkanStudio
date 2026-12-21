#include "mesh.hpp"
#include <cmath>

// 每面各用一组顶点，边界处位置与法线连续，但 UV 可以各自从 0 到 1。
Mesh makeSceneMesh() {
    Mesh mesh;
    constexpr float tau = 6.28318530718f;
    auto vertex = [&](float x, float y, float z, float nx, float ny, float nz, float u, float v) {
        mesh.vertices.push_back(Vertex{{x,y,z},{nx,ny,nz},{u,v}});
    };
    auto triangle = [&](int a, int b, int c) {
        mesh.indices.push_back(uint16_t(a));
        mesh.indices.push_back(uint16_t(b));
        mesh.indices.push_back(uint16_t(c));
    };
    auto beginPart = [&](Part part) {
        mesh.start[part] = uint32_t(mesh.indices.size());
        return int(mesh.vertices.size());
    };
    // 全屏背景三角形。
    beginPart(Sky);
    vertex(-1,-1,0,0,0,1,0,0);
    vertex(3,-1,0,0,0,1,2,0);
    vertex(-1,3,0,0,0,1,0,2);
    triangle(0,1,2);
    beginPart(Block);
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
    // 火焰和浓烟使用真正的三维球面网格，在顶点着色器中扰动轮廓。
    {
        int base = beginPart(Puff);
        constexpr int nx = 24, ny = 16;
        for (int j = 0; j <= ny; ++j) {
            float v = float(j) / ny;
            float lat = (v - 0.5f) * tau * 0.5f;
            for (int i = 0; i <= nx; ++i) {
                float u = float(i) / nx;
                float x = cosf(lat) * cosf(tau*u);
                float y = sinf(lat);
                float z = cosf(lat) * sinf(tau*u);
                vertex(x,y,z,x,y,z,u,v);
            }
        }
        for (int j = 0; j < ny; ++j) for (int i = 0; i < nx; ++i) {
            int a = base + j*(nx+1) + i;
            triangle(a,a+nx+1,a+1);
            triangle(a+1,a+nx+1,a+nx+2);
        }
    }
    // 沿局部 Z 轴拉伸的尖锐火舌和速度线。
    {
        int base = beginPart(Lance);
        constexpr int sides = 12;
        constexpr float zs[] = {0.0f,0.18f,0.50f,0.81f,1.0f};
        constexpr float rs[] = {0.0f,1.0f,0.64f,0.22f,0.0f};
        constexpr float ns[] = {-0.85f,-0.12f,0.31f,0.49f,0.72f};
        for (int j=0;j<5;++j) for (int i=0;i<=sides;++i) {
            float a=tau*float(i)/sides;
            vertex(rs[j]*cosf(a),rs[j]*sinf(a),zs[j],cosf(a),sinf(a),ns[j],zs[j],float(i)/sides);
        }
        for (int j=0;j<4;++j) for (int i=0;i<sides;++i) {
            int a=base+j*(sides+1)+i;
            triangle(a,a+1,a+sides+1);
            triangle(a+1,a+sides+2,a+sides+1);
        }
    }
    // 立体冲击波圆环，顶点着色器控制带宽和波纹。
    {
        int base=beginPart(Orbit);
        constexpr int segments=160;
        for(int i=0;i<=segments;++i) {
            float u=float(i)/segments;
            float x=cosf(tau*u), y=sinf(tau*u);
            vertex(x,y,0,0,0,1,u,-1);
            vertex(x,y,0,0,0,1,u,1);
        }
        for(int i=0;i<segments;++i) {
            int a=base+2*i;
            triangle(a,a+1,a+2);
            triangle(a+2,a+1,a+3);
        }
    }
    // 四角漫画星芒，中心到边缘的 UV 用来区分白芯和金边。
    {
        int base=beginPart(Spark);
        vertex(0,0,0,0,0,1,0,0);
        for(int i=0;i<8;++i) {
            float a=tau*float(i)/8.0f;
            float rad=(i&1)?0.205f:1.0f;
            vertex(rad*cosf(a),rad*sinf(a),0,0,0,1,1,float(i&1));
        }
        for(int i=0;i<8;++i) triangle(base,base+1+i,base+1+(i+1)%8);
    }
    mesh.start[PartCount]=uint32_t(mesh.indices.size());
    return mesh;
}

namespace {
constexpr float TAU=6.28318530718f;
constexpr V3 X{1,0,0}, Y{0,1,0}, Z{0,0,1}, O{0,0,0};
V3 operator+(V3 a,V3 b){return {a.x+b.x,a.y+b.y,a.z+b.z};}
V3 operator-(V3 a,V3 b){return {a.x-b.x,a.y-b.y,a.z-b.z};}
V3 operator*(V3 a,float b){return {a.x*b,a.y*b,a.z*b};}
float dot3(V3 a,V3 b){return a.x*b.x+a.y*b.y+a.z*b.z;}
V3 cross3(V3 a,V3 b){return {a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x};}
V3 unit(V3 v){return v*(1.0f/sqrtf(fmaxf(0.0000001f,dot3(v,v))));}
float sat(float x){return fminf(1.0f,fmaxf(0.0f,x));}
float ease(float a,float b,float t){float x=sat((t-a)/(b-a));return x*x*(3.0f-2.0f*x);}
V3 turn(V3 v,float yaw,float pitch){
    float a=cosf(yaw),b=sinf(yaw),c=cosf(pitch),d=sinf(pitch);
    float x=a*v.x+b*v.z,z=-b*v.x+a*v.z;
    return {x,c*v.y-d*z,d*v.y+c*z};
}
uint32_t hash32(uint32_t x){
    x^=x>>16;x*=0x7feb352du;x^=x>>15;x*=0x846ca68bu;x^=x>>16;
    return x;
}
}

void Scene::build(){
    for(auto& list:batch) list.clear();
    // 固定种子的解析动画，不依赖帧率，也不在帧之间积累粒子误差。
    auto rnd=[&](int i,int channel){
        uint32_t k=uint32_t(i+1)*0x9e3779b9u+uint32_t(channel+11)*0x85ebca6bu+seed*0xc2b2ae35u;
        return float(hash32(k)>>8)*(1.0f/16777216.0f);
    };
    auto add=[&](Part part,V3 p,V3 a,V3 b,V3 c,float h,float ph,float v){
        batch[part].push_back({p,float(part),a,h,b,ph,c,v});
    };
    auto cloud=[&](V3 p,float radius,float h,float ph,float stretch,float type){
        if(radius<0.009f)return;
        float a=ph*2.3f+time*0.52f;
        V3 x{cosf(a),sinf(a),0},y{-sinf(a),cosf(a),0};
        add(Puff,p,x*radius,y*(radius*stretch),Z*(radius*(0.90f+0.11f*cosf(ph))),h,ph,type);
    };
    auto ray=[&](V3 p,V3 delta,float width,float h,float ph,float style){
        if(width<0.003f||dot3(delta,delta)<0.0004f)return;
        V3 dir=unit(delta);
        V3 a=unit(cross3(dir,fabsf(dir.z)<0.9f?Z:Y));
        V3 b=unit(cross3(dir,a));
        add(Lance,p,a*width,b*width,delta,h,ph,style);
    };
    auto star=[&](V3 p,float size,float rot,float stretch,float h,float ph,float style){
        if(size<0.004f)return;
        V3 a{cosf(rot),sinf(rot),0},b{-sinf(rot),cosf(rot),0};
        add(Spark,p,a*size,b*(size*stretch),Z,h,ph,style);
    };
    auto ring=[&](V3 p,float radius,float width,float tilt,float roll,float phase,float style){
        if(radius<0.05f||width<0.001f)return;
        float c=cosf(roll),s=sinf(roll);
        V3 a{c,s,0};
        V3 b{-s*tilt,c*tilt,-sqrtf(fmaxf(0.0f,1.0f-tilt*tilt))};
        add(Orbit,p,a*radius,b*radius,unit(cross3(a,b)),width,phase,style);
    };
    auto box=[&](V3 p,float size,float a,float b,float roll,float heat,float ph,float type){
        if(size<0.008f)return;
        V3 x=turn(X,a,b),y=turn(Y,a,b),z=turn(Z,a,b);
        V3 u=x*cosf(roll)+y*sinf(roll),v=y*cosf(roll)-x*sinf(roll);
        add(Block,p,u*size,v*(size*(type>0.5f?0.74f:1.0f)),z*(size*(type>0.5f?0.82f:1.0f)),heat,ph,type);
    };
    add(Sky,O,X,Y,Z,0,0,0);
    float t=age;
    if(t<0.0f){
        // 再生、悬浮、蓄力、压缩。
        float born=ease(-1.08f,-0.65f,t);
        float charge=ease(-0.67f,-0.025f,t);
        float squeeze=ease(-0.15f,0.0f,t);
        float radius=(0.88f+0.065f*sinf(time*5.0f)+0.14f*charge-0.29f*squeeze)*born;
        V3 p{0,0.085f*sinf(time*3.2f),0};
        box(p,radius,yaw+time*0.76f,pitch+0.39f,0.08f*sinf(time*2.1f),charge,0,0);
        if(born>0.01f){
            float rr=(1.75f-0.55f*charge)*born;
            ring(p,rr,0.019f+0.011f*charge,0.33f,-0.23f,time*4.1f,2);
            ring(p,rr*1.11f,0.009f,0.48f,0.55f,-time*4.0f,3);
            for(int i=0;i<24;++i){
                float a=TAU*rnd(i,0)+time*(1.15f+0.55f*rnd(i,1));
                float progress=fmodf(time*1.4f+rnd(i,2),1.0f);
                float dist=(1.08f+2.10f*(1.0f-progress))*(1.0f-0.27f*charge);
                V3 d=turn({cosf(a),sinf(a)*0.58f,0.63f*sinf(a*2.0f)},yaw*0.3f,pitch);
                float size=(0.035f+0.055f*rnd(i,3))*sinf(progress*3.14159265f)*born;
                star(p+d*dist,size,time*1.6f+i,1.35f,1.0f,rnd(i,4),i%3==0?0.0f:1.0f);
            }
        }
        return;
    }

    float grow=1.0f-expf(-9.8f*t);
    float lift=0.15f*t+0.43f*t*t;
    float cooling=0.18f*ease(0.30f,0.82f,t)+1.14f*ease(0.67f,1.57f,t);
    float spin=yaw+0.15f*t;
    float pulse=1.0f+0.065f*sinf(11.0f*t)*expf(-2.0f*t);
    V3 core{0,lift,0};

    // 两层异色椭圆冲击波。正面部分会被深度测试正确遮挡。
    if(t<0.98f){
        float e=1.0f-powf(1.0f-sat(t/0.98f),2.4f);
        float r=0.12f+5.55f*e;
        float fade=1.0f-ease(0.40f,0.98f,t);
        float roll=-0.22f+0.10f*sinf(yaw);
        float tilt=0.34f+0.10f*sinf(pitch+0.3f);
        ring({0,-0.16f,0},r,(0.045f+0.036f*(1.0f-e))*fade,tilt,roll,t*3.3f,0);
        ring({0,-0.16f,0},r*1.035f,0.012f*fade,tilt,roll,t*3.3f+1.4f,2);
        ring({0,-0.16f,0},r*0.89f,0.017f*fade,tilt,roll,t*3.9f,1);
    }
    if(t>0.055f&&t<0.86f){
        float k=sat((t-0.055f)/0.805f);
        float r=4.45f*(1.0f-(1.0f-k)*(1.0f-k));
        ring({0,0.08f,0},r,0.023f*(1.0f-k),0.46f,0.60f+0.12f*cosf(yaw),-t*4.0f,3);
    }

    // 爆心后方的漫画锯齿状火焰射线。
    if(t<0.88f){
        for(int i=0;i<19;++i){
            float a=TAU*(float(i)+0.31f*rnd(i,0))/19.0f+0.14f*sinf(yaw);
            float delay=0.012f+0.042f*rnd(i,1);
            float u=t-delay;
            if(u<=0)continue;
            float k=1.0f-expf(-14.0f*u);
            float fade=1.0f-ease(0.22f+0.12f*rnd(i,2),0.56f+0.27f*rnd(i,3),u);
            if(fade<=0)continue;
            V3 d=unit({cosf(a),sinf(a),-0.49f+0.76f*rnd(i,4)});
            float len=(2.60f+1.88f*rnd(i,5))*k;
            float width=(0.22f+0.35f*rnd(i,6))*k*fade;
            V3 start=d*(0.24f+0.75f*(1.0f-fade));
            ray(start,d*(len*fade),width,0.75f+0.25f*rnd(i,7),float(i),0);
        }
    }

    // 核心先白热，随后冷却成卷曲的烟团。
    float bodyFade=1.0f-ease(0.94f,2.02f,t);
    cloud(core,1.55f*grow*bodyFade*pulse,1.18f-cooling,1.0f,1.04f,0);
    for(int i=0;i<27;++i){
        float h=1.0f-2.0f*(float(i)+0.5f)/27.0f;
        float a=2.39996323f*float(i)+0.23f*rnd(i,0);
        float r=sqrtf(fmaxf(0.0f,1.0f-h*h));
        V3 d=turn({r*cosf(a),h,r*sinf(a)},spin,pitch);
        float u=t-0.052f*rnd(i,1);
        if(u<=0)continue;
        float bloom=1.0f-expf(-8.4f*u);
        float fade=1.0f-ease(0.91f+0.38f*rnd(i,2),1.78f+0.65f*rnd(i,3),u);
        if(fade<0.002f)continue;
        float ph=TAU*rnd(i,4);
        float reach=(1.25f+0.49f*rnd(i,5)+0.22f*u)*bloom;
        V3 p=d*reach;
        p.y+=lift*(0.66f+0.74f*rnd(i,6));
        p.x+=0.18f*sinf(ph+1.7f*u)*u;
        p.z+=0.10f*cosf(ph+2.1f*u)*u;
        float size=(0.61f+0.42f*rnd(i,7))*bloom*fade*pulse;
        float heat=0.48f+0.52f*d.z+0.17f*(1.0f-ease(0.04f,0.46f,u));
        heat+=0.17f*(rnd(i,8)-0.5f)-cooling;
        heat-=0.11f*fmaxf(0.0f,d.y);
        cloud(p,size,heat,ph,0.91f+0.22f*rnd(i,9),0);
        // 独立的小卷云让轮廓产生层叠的卡通花瓣感。
        for(int j=0;j<2;++j){
            float b=ph+float(j)*2.8f+u*(0.8f+0.45f*rnd(i,10));
            V3 side=unit({cosf(b),sinf(b),0.7f*sinf(b*1.7f+ph)});
            V3 q=p+(side*0.72f+d*0.24f)*size;
            float small=size*(0.39f+0.20f*rnd(i,11+j));
            cloud(q,small,heat-0.035f-0.12f*rnd(i,13+j),ph+float(j)*1.9f,1.04f,1);
        }
    }

    // 爆心前部的白金色热浪，避免中心变成平坦的色块。
    if(t<1.36f){
        float front=1.0f-ease(0.59f,1.36f,t);
        for(int i=0;i<7;++i){
            float a=TAU*float(i)/7.0f+0.3f*sinf(yaw)+t*0.58f;
            float rr=(0.38f+0.40f*rnd(i,17))*grow;
            V3 p{cosf(a)*rr,sinf(a)*rr+0.65f*lift,(1.66f+0.27f*rnd(i,18))*grow};
            float size=(0.40f+0.27f*rnd(i,19))*grow*front;
            cloud(p,size,1.10f-0.48f*ease(0.32f,1.18f,t),a,1.05f,2);
        }
    }

    // 原方块炸裂为自转的三维碎片，每块都有独立的抛物线与拖尾。
    for(int i=0;i<23;++i){
        float u=t-0.025f-0.06f*rnd(i,20);
        float life=1.13f+0.92f*rnd(i,21);
        if(u<=0||u>=life)continue;
        float a=TAU*(float(i)+0.65f*rnd(i,22))/23.0f;
        V3 d=unit(turn({cosf(a),sinf(a),-0.85f+1.70f*rnd(i,23)},yaw,pitch));
        float speed=3.25f+2.9f*rnd(i,24);
        float accel=2.85f+1.65f*rnd(i,25);
        auto point=[&](float v){
            float distance=speed*(1.0f-expf(-accel*v));
            return d*distance+V3{0,(1.05f+1.55f*rnd(i,26))*v-2.35f*v*v,0};
        };
        V3 p=point(u);
        float fade=1.0f-ease(life*0.63f,life,u);
        float size=(0.067f+0.135f*rnd(i,27))*fade*ease(0,0.055f,u);
        float spinRate=3.5f+9.0f*rnd(i,28);
        float hot=1.0f-ease(0.09f,0.82f,u);
        box(p,size,a+u*spinRate,1.7f*a-u*spinRate*0.7f,u*spinRate*0.6f,hot,a,1);
        if(u<0.77f){
            V3 prev=point(fmaxf(0.0f,u-0.10f));
            ray(p,prev-p,size*0.65f*hot,hot,a,1);
            if(i%2==0){
                V3 smoke=point(fmaxf(0.0f,u-0.16f));
                cloud(smoke,size*0.75f*hot,hot*0.68f,a,1.12f,1);
            }
        }
    }

    // 细长高温飞溅物。
    for(int i=0;i<42;++i){
        float u=t-0.035f-0.21f*rnd(i,30);
        float life=0.43f+0.68f*rnd(i,31);
        if(u<=0||u>life)continue;
        float a=TAU*(float(i)+rnd(i,32))/42.0f;
        V3 d=unit(turn({cosf(a),sinf(a),1.3f*rnd(i,33)-0.5f},yaw*0.52f,pitch));
        float k=u/life;
        float dist=(3.2f+2.8f*rnd(i,34))*(1.0f-expf(-4.5f*u));
        V3 p=d*dist+V3{0,0.45f*u-1.35f*u*u,0};
        float width=(0.023f+0.048f*rnd(i,35))*(1.0f-k);
        V3 tail=d*(-(0.23f+0.82f*rnd(i,36))*(1.0f-k));
        ray(p,tail,width,1.0f-k*0.4f,a,2);
        if(i%3==0)star(p,width*1.55f,a+u,1.1f,1,a,0);
    }

    // 燃烧余烬和四角星芒，在烟雾消散后继续上升。
    for(int i=0;i<88;++i){
        float delay=0.04f+0.54f*rnd(i,40);
        float u=t-delay;
        float life=0.60f+1.53f*rnd(i,41);
        if(u<=0||u>=life)continue;
        float k=u/life;
        float a=TAU*rnd(i,42);
        V3 d=unit(turn({cosf(a),sinf(a),1.65f*rnd(i,43)-0.65f},yaw*0.58f,pitch));
        float dist=(1.52f+3.74f*rnd(i,44))*(1.0f-expf(-3.9f*u));
        V3 p=d*dist;
        p.x+=0.16f*sinf(u*4.3f+a)*u;
        p.y+=u*(0.52f+1.25f*rnd(i,45))-0.22f*u*u;
        p.z+=0.23f*sinf(a+1.2f*u);
        float wave=0.70f+0.30f*sinf(13.0f*u+6.28f*rnd(i,46));
        float fade=ease(0.0f,0.08f,k)*(1.0f-ease(0.45f,1.0f,k));
        float size=(0.026f+0.108f*powf(rnd(i,47),2.5f))*wave*fade;
        float style=(i%8==0)?1.0f:0.0f;
        star(p,size,a+u*(1.0f+3.0f*rnd(i,48)),1.0f+0.85f*rnd(i,49),1.0f-k,a,style);
    }
}
