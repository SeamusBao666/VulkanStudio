#pragma once
#include "hands.hpp"
#include "movement.hpp"

// 单手捏住后，左右移动转向，上下移动俯仰。按头部水平朝向投影
// 手的位移，转头本身不会带动飞船。两只眼共用一次更新的角度。
struct PinchOrbit {
    int owner=-1;
    XrVector3f last{};
    XrTime previous=0;
    unsigned resume=0;

    void release(){owner=-1;previous=0;}
    void update(const Hands& hands,const Walk& walk,XrTime displayTime){
        unsigned generation=studio::resume_count();
        if(generation!=resume || displayTime<=previous || displayTime-previous>150000000)
            release();
        resume=generation;
        previous=displayTime;
        if(owner>=0 && !hands.pinch[owner])owner=-1;
        if(owner<0){
            // 两手同时捏住时锁定先抓取的手。换手、重获追踪只记录新起点。
            for(int side=0;side<2;side++)if(hands.pinch[side]){
                owner=side;
                last=hands.grip[side];
                break;
            }
            return;
        }
        auto p=hands.grip[owner];
        float dx=p.x-last.x,dy=p.y-last.y,dz=p.z-last.z;
        float d2=dx*dx+dy*dy+dz*dz;
        if(d2<.0015f*.0015f)return; // 累积微小位移，抑制静止时的指尖抖动
        last=p;
        if(!std::isfinite(d2)||d2>.12f*.12f)return; // 追踪跳变时重新定位
        auto a=spin.load();
        float right=-walk.forwardZ*dx+walk.forwardX*dz;
        a.yaw-=9.f*right;
        a.pitch=std::clamp(a.pitch-7.f*dy,-1.5f,1.5f);
        spin.store(a);
    }
};
