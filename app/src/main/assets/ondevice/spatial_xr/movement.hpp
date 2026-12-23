#pragma once
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include "settings.hpp"
#include "studio_input.hpp"

struct Stick { float x=0,z=0; };

// 平面线程只发布手势，双目线程每帧只取一次。窗口失去更新时停止移动。
struct Controls {
    using Clock=std::chrono::steady_clock;
    std::atomic<Stick> value{Stick{}};
    std::atomic<int64_t> updated{0};
    static int64_t now(){
        return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch()).count();
    }
    void publish(Stick next){
        value.store(next);
        updated.store(now());
    }
    Stick read(){
        return now()-updated.load()<200?value.load():Stick{};
    }
};
inline Controls controls;

// 按下的位置是中点。手指移出球头也能继续拖动，第二根手指不会夺走控制权。
struct Drag {
    int id=-1;
    float startX=0,startY=0;
    Stick sample(const studio::TouchState& points,float w,float h){
        if(id<0)for(auto& p:points)if(p.pressed&&p.down){
            id=p.id;startX=p.x;startY=p.y;break;
        }
        for(auto& p:points)if(p.id==id&&p.down){
            float radius=.20f*std::min(w,h);
            float x=(p.x-startX)*w/radius,z=(p.y-startY)*h/radius;
            float length=std::hypot(x,z);
            if(length<.075f)return {};
            float power=(std::min(1.f,length)-.075f)/.925f;
            return {x*power/length,z*power/length};
        }
        id=-1;
        return {};
    }
};

struct Walk {
    float x=0,z=0;
    float forwardX=0,forwardZ=-1;
    // 取头部朝向在水平面上的投影。低头操纵时不会改变高度。
    void advance(Stick input,float dt,float fx,float fz){
        float length=std::hypot(fx,fz);
        if(length>.15f){forwardX=fx/length;forwardZ=fz/length;}
        float step=walkSpeed*std::clamp(dt,0.f,.05f);
        x+=step*(-forwardZ*input.x-forwardX*input.z);
        z+=step*( forwardX*input.x-forwardZ*input.z);
    }
};
