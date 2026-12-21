#pragma once
// 两个入口共享场景参数，单位为米和倍速。
constexpr float modelDistance = 1.75f;
constexpr float animationSpeed = 1.0f;
constexpr float walkSpeed = .85f;  // 摇杆推满时的速度，米 / 秒

// 两个入口共享这一份场景。2D 主循环推进时间，VR 线程读取快照。
#include <atomic>
inline std::atomic<float> sceneSeconds{0};
inline std::atomic<bool> immersive{false};

// 曙光号 · assets/dawn.glb 由 glb.hpp 解析，mesh.hpp 上传到 Vulkan。
#define DAWN_GLB
#include "studio_input.hpp"
#include <algorithm>
struct Angles {float yaw=.62f,pitch=.5f;};
inline std::atomic<Angles> spin{Angles{}};
struct Orbit {
    int id=-1;
    float x=0,y=0,last=0;
    void drag(const studio::TouchState& points,float time){
        auto a=spin.load();
        if(id<0)for(auto& p:points)if(p.pressed&&p.down){
            id=p.id;x=p.x;y=p.y;break;
        }
        bool held=false;
        for(auto& p:points)if(p.id==id&&p.down){
            a.yaw-=5.f*(p.x-x);
            a.pitch=std::clamp(a.pitch+4.f*(p.y-y),-1.5f,1.5f);
            x=p.x;y=p.y;held=true;break;
        }
        if(!held){id=-1;a.yaw+=.18f*std::min(time-last,.05f)*animationSpeed;}
        last=time;
        spin.store(a);
    }
};
