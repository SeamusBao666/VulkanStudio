#pragma once
#include "xr_device.hpp"
#include "sound.hpp"
#include "scene.hpp"
#include <algorithm>
#include <cmath>

// 同一帧只定位一次手，左右眼各用自己的视锥投影。所有坐标仍在 LOCAL 空间。
struct Hands {
    static constexpr unsigned count=XR_HAND_JOINT_COUNT_EXT;
    XrHandTrackerEXT trackers[2]{};
    PFN_xrLocateHandJointsEXT locate=nullptr;
    PFN_xrDestroyHandTrackerEXT destroy=nullptr;
    bool pinch[2]{},active[2]{},reported[2]{};
#ifdef DAWN_GLB
    XrVector3f grip[2]{}; // 仅在 pinch 为真时读取
#endif
    std::vector<Bone> bones;
    Hands()=default;
    Hands(const Hands&)=delete;
    ~Hands(){for(auto h:trackers)if(h)destroy(h);}

    void init(XrDevice& d){
        if(!d.handSupport)return;
        PFN_xrCreateHandTrackerEXT create=nullptr;
        auto load=[&](const char* name,auto& proc){
            return XR_SUCCEEDED(xrGetInstanceProcAddr(d.xr,name,
                reinterpret_cast<PFN_xrVoidFunction*>(&proc)))&&proc;
        };
        if(!load("xrCreateHandTrackerEXT",create)||!load("xrLocateHandJointsEXT",locate)||
           !load("xrDestroyHandTrackerEXT",destroy)){
            printf("Hand tracking functions unavailable\n");return;
        }
        bones.reserve(112);
        for(int side=0;side<2;side++){
            XrHandTrackerCreateInfoEXT info{XR_TYPE_HAND_TRACKER_CREATE_INFO_EXT};
            info.hand=side==0?XR_HAND_LEFT_EXT:XR_HAND_RIGHT_EXT;
            info.handJointSet=XR_HAND_JOINT_SET_DEFAULT_EXT;
            XrHandTrackerEXT tracker{};
            XrResult result=create(d.session,&info,&tracker);
            if(XR_SUCCEEDED(result))trackers[side]=tracker;
            printf("xrCreateHandTrackerEXT %s %d\n",side?"R":"L",int(result));
        }
    }
    bool available()const{return trackers[0]||trackers[1];}

    // 每根手指单独从腕部开始，不能把相邻两根手指的首尾连起来。
    void append(int side,const XrHandJointLocationEXT* joints){
        auto valid=[&](unsigned i){return (joints[i].locationFlags&XR_SPACE_LOCATION_POSITION_VALID_BIT)!=0;};
        constexpr auto thumb=XR_HAND_JOINT_THUMB_TIP_EXT, index=XR_HAND_JOINT_INDEX_TIP_EXT;
        bool closed=false;
        if(valid(thumb)&&valid(index)){
            auto a=joints[thumb].pose.position,b=joints[index].pose.position;
            float dx=a.x-b.x,dy=a.y-b.y,dz=a.z-b.z;
            // 捏合、松开的阈值分开，避免在临界距离反复闪动。
            float limit=pinch[side]?.038f:.026f;
            closed=dx*dx+dy*dy+dz*dz<limit*limit;
#ifdef DAWN_GLB
            if(closed)grip[side]={(a.x+b.x)*.5f,(a.y+b.y)*.5f,(a.z+b.z)*.5f};
#endif
        }
        if(pinch[side]!=closed)printf("Pinch %s %d\n",side?"R":"L",int(closed));
        if(closed&&!pinch[side])audio::reward(side?784:523,side?.6f:-.6f);
        pinch[side]=closed;
        auto link=[&](unsigned a,unsigned b,float radius,bool gold=false){
            if(!valid(a)||!valid(b))return;
            auto p=joints[a].pose.position,q=joints[b].pose.position;
            Bone bone{{p.x,p.y,p.z,radius},{q.x,q.y,q.z,b==a?1.f:0.f},
                      {side?.73f:.16f,side?.54f:1.f,side?1.f:.89f,1.f}};
            if(gold){bone.tint[0]=1;bone.tint[1]=.67f;bone.tint[2]=.18f;}
            bones.push_back(bone);
        };
        constexpr unsigned roots[]={XR_HAND_JOINT_THUMB_METACARPAL_EXT,XR_HAND_JOINT_INDEX_METACARPAL_EXT,
            XR_HAND_JOINT_MIDDLE_METACARPAL_EXT,XR_HAND_JOINT_RING_METACARPAL_EXT,XR_HAND_JOINT_LITTLE_METACARPAL_EXT};
        for(unsigned root:roots){
            link(XR_HAND_JOINT_WRIST_EXT,root,.0028f);
            unsigned tip=root+(root==roots[0]?3:4);
            for(unsigned i=root;i<tip;i++)link(i,i+1,.0037f,closed&&i+1<=index);
        }
        link(XR_HAND_JOINT_WRIST_EXT,XR_HAND_JOINT_PALM_EXT,.004f);
        if(closed)link(thumb,index,.004f,true);
        for(unsigned i=0;i<count;i++)if(valid(i)){
            bool highlight=closed&&(i==thumb||i==index);
            float r=std::clamp(joints[i].radius*.68f,.0052f,.009f);
            link(i,i,highlight?.011f:r,highlight);
        }
    }
    void update(XrSpace space,XrTime displayTime){
        bones.clear();
        XrHandJointsLocateInfoEXT info{XR_TYPE_HAND_JOINTS_LOCATE_INFO_EXT};
        info.baseSpace=space;info.time=displayTime;
        for(int side=0;side<2;side++){
            if(!trackers[side])continue;
            XrHandJointLocationEXT joints[count]{};
            XrHandJointLocationsEXT out{XR_TYPE_HAND_JOINT_LOCATIONS_EXT};
            out.jointCount=count;out.jointLocations=joints;
            auto result=locate(trackers[side],&info,&out);
            bool visible=XR_SUCCEEDED(result)&&out.isActive&&out.jointCount==count;
            if(!reported[side]||active[side]!=visible){
                printf("xrLocateHandJointsEXT %s result=%d active=%d\n",side?"R":"L",int(result),visible);
                reported[side]=true;active[side]=visible;
            }
            if(visible)append(side,joints);
            else pinch[side]=false;
        }
    }
};
