// 画面右上角与顶部 VR 按钮都能进出。拖动摇杆，松手即停。
// hands.hpp 可视化可选的标准手部追踪。settings.hpp 可调行走速度。
#include <studio_vr.hpp>
#include "xr_device.hpp"
#include "scene.hpp"
#include "hands.hpp"
#include "exit_panel.hpp"
#include "movement.hpp"
#include <chrono>
#include <cmath>
#include <thread>
#include <memory>

#include "settings.hpp"
#ifdef DAWN_GLB
#include "pinch.hpp"
#endif

struct Eye {
    XrSwapchain chain{};
    std::unique_ptr<Scene> scene;
    void create(XrDevice& d,VkFormat format,XrViewConfigurationView view,bool hands,int eye){
        XrSwapchainCreateInfo ci{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        ci.usageFlags=XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
        ci.format=format;ci.sampleCount=ci.faceCount=ci.arraySize=ci.mipCount=1;
        ci.width=view.recommendedImageRectWidth;
        ci.height=view.recommendedImageRectHeight;
        auto created=xrCreateSwapchain(d.session,&ci,&chain);
        printf("\n[%s] xrCreateSwapchain=%d%s format=%d\n",eye?"R":"L",int(created),
               created==XR_SUCCESS?" (XR_SUCCESS)":"",int(format));
        XR(created);
        uint32_t n=0;
        XR(xrEnumerateSwapchainImages(chain,0,&n,nullptr));
        std::vector<XrSwapchainImageVulkan2KHR> images(n,{XR_TYPE_SWAPCHAIN_IMAGE_VULKAN2_KHR});
        XR(xrEnumerateSwapchainImages(chain,n,&n,reinterpret_cast<XrSwapchainImageBaseHeader*>(images.data())));
        std::vector<VkImage> handles;
        for(auto& img:images)handles.push_back(img.image);
        scene=std::make_unique<Scene>();
        scene->init(d.device,d.queue,d.family,format,{ci.width,ci.height},handles,true,d.gpu,hands);
        printf("XR eye %ux%u format=%d images=%u\n",ci.width,ci.height,int(format),n);
    }
    void render(const XrView& view,float seconds,XrCompositionLayerProjectionView& layer,
                const Walk& walk,const Hands& hands,bool rotating){
        uint32_t index;
        XR(xrAcquireSwapchainImage(chain,nullptr,&index));
        XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
        wait.timeout=XR_INFINITE_DURATION;
        XR(xrWaitSwapchainImage(chain,&wait));
        const auto& p=view.pose.position;
        const auto& q=view.pose.orientation;
        const auto& f=view.fov;
        Camera cam{{p.x,p.y,p.z,seconds},{q.x,q.y,q.z,q.w},
            {tanf(f.angleLeft),tanf(f.angleRight),tanf(f.angleUp),tanf(f.angleDown)},
            {modelDistance,0,animationSpeed,0},{walk.x,walk.z,0,0}};
#ifdef DAWN_GLB
        auto orbit=spin.load();
        cam.orbit[0]=orbit.yaw;cam.orbit[1]=orbit.pitch;
        cam.orbit[2]=rotating?1.f:0.f;
#endif
        scene->draw(index,cam,VK_NULL_HANDLE,false,&hands.bones);
        XR(xrReleaseSwapchainImage(chain,nullptr));
        layer={XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW};
        layer.pose=view.pose;
        layer.fov=view.fov;
        layer.subImage.swapchain=chain;
        layer.subImage.imageRect.extent={int(scene->extent.width),int(scene->extent.height)};
    }
    ~Eye(){
        scene.reset();
        if(chain)xrDestroySwapchain(chain);
    }
};

constexpr auto stereo=XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
VkFormat chooseFormat(XrSession session){
    uint32_t n=0;
    XR(xrEnumerateSwapchainFormats(session,0,&n,nullptr));
    std::vector<int64_t> formats(n);
    XR(xrEnumerateSwapchainFormats(session,n,&n,formats.data()));
    // 采用运行时的偏好顺序，限于当前着色器支持的颜色格式。
    for(auto value:formats){
        if(value==VK_FORMAT_R8G8B8A8_SRGB || value==VK_FORMAT_B8G8R8A8_SRGB ||
           value==VK_FORMAT_R8G8B8A8_UNORM || value==VK_FORMAT_B8G8R8A8_UNORM)
            return VkFormat(value);
    }
    printf("No supported XR color format\n");throw 1;
}

static int renderStereo(const StudioVrContext* host) {
    try{
        XrDevice d;
        d.init(host->vm,host->activity);
        ExitPanel panel;
        panel.active=panel.init(d);
        if(!panel.active)printf("Exit panel unavailable, use VR button or Back\n");
        uint32_t count=0;
        XrViewConfigurationView config[2]={{XR_TYPE_VIEW_CONFIGURATION_VIEW},{XR_TYPE_VIEW_CONFIGURATION_VIEW}};
        XR(xrEnumerateViewConfigurationViews(d.xr,d.system,stereo,2,&count,config));
        if(count!=2){printf("Stereo views unavailable\n");return 1;}
        auto format=chooseFormat(d.session);
        Hands hands;
        hands.init(d);
        Eye eyes[2];
        for(int i=0;i<2;i++)eyes[i].create(d,format,config[i],hands.available(),i);
        Walk walk;
#ifdef DAWN_GLB
        PinchOrbit grab;
#endif
        XrTime lastDisplay=0;
        bool moving=false;
        bool running=false,quitting=false,focused=false;
        int frames=0;
        int sampleFrame=0;
        unsigned sampleResume=0;
        std::chrono::steady_clock::time_point sampleTime;
        const auto launch=std::chrono::steady_clock::now();
        bool started=false;
        while(true){
            // Android 的前后台和 XR 的会话状态分别处理。
            for(;;){
                XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
                XrResult result=xrPollEvent(d.xr,&event);
                if(result==XR_EVENT_UNAVAILABLE)break;
                XR(result);
                if(event.type==XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING)return 1;
                if(event.type!=XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED)continue;
                auto state=reinterpret_cast<XrEventDataSessionStateChanged*>(&event)->state;
                printf("XR state=%d\n",int(state));
                focused=state==XR_SESSION_STATE_FOCUSED;
#ifdef DAWN_GLB
                if(!focused)grab.release();
#endif
                if(!focused){panel.since=0;panel.armed=false;}
                if(state==XR_SESSION_STATE_READY){
                    if(host->stop_requested())return 0;
                    XrSessionBeginInfo begin{XR_TYPE_SESSION_BEGIN_INFO};
                    begin.primaryViewConfigurationType=stereo;
                    XR(xrBeginSession(d.session,&begin));
                    if(started)printf("XR resumed, stereo frames=%d\n",frames);
                    started=running=true;
                    lastDisplay=0;
                }else if(state==XR_SESSION_STATE_STOPPING){
                    sampleFrame=0;
                    XR(xrEndSession(d.session));
                    running=false;
                    if(quitting||host->stop_requested()){
                        printf("XR stopped, stereo frames=%d\n",frames);
                        return 0;
                    }
                    // 系统短暂切换焦点也会进入 STOPPING。保留会话和窗口，
                    // 轮询后续 IDLE / READY 事件，不在暂停期间提交帧。
                    printf("XR suspended, stereo frames=%d\n",frames);
                    controls.publish({});
                    moving=false;
                }else if(state==XR_SESSION_STATE_EXITING)return 0;
                else if(state==XR_SESSION_STATE_LOSS_PENDING)return 1;
            }
            if(host->stop_requested() && !quitting){
                if(!running)return 0;
                printf("Requesting XR exit at stereo frame %d\n",frames);
                XR(xrRequestExitSession(d.session));
                quitting=true;
            }
            if(!running){
                if(!started && std::chrono::steady_clock::now()-launch>std::chrono::seconds(12)){
                    printf("XR session not ready\n");return 1;
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(10));
                continue;
            }
            XrFrameState frame{XR_TYPE_FRAME_STATE};
            XR(xrWaitFrame(d.session,nullptr,&frame));
            XR(xrBeginFrame(d.session,nullptr));
            XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO};
            end.displayTime=frame.predictedDisplayTime;end.environmentBlendMode=d.blend;
            XrCompositionLayerProjectionView projection[2]{};
            XrCompositionLayerProjection layer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
            const XrCompositionLayerBaseHeader* layers[2]={
                reinterpret_cast<const XrCompositionLayerBaseHeader*>(&layer),
                reinterpret_cast<const XrCompositionLayerBaseHeader*>(&panel.quad)
            };
            if(frame.shouldRender && !quitting){
                XrViewLocateInfo locate{XR_TYPE_VIEW_LOCATE_INFO};
                locate.viewConfigurationType=stereo;
                locate.displayTime=frame.predictedDisplayTime;locate.space=d.space;
                XrView views[2]={{XR_TYPE_VIEW},{XR_TYPE_VIEW}};
                XrViewState state{XR_TYPE_VIEW_STATE};
                XR(xrLocateViews(d.session,&locate,&state,2,&count,views));
                auto valid=XR_VIEW_STATE_POSITION_VALID_BIT|XR_VIEW_STATE_ORIENTATION_VALID_BIT;
                if(count==2 && (state.viewStateFlags&valid)==valid){
                    float seconds=sceneSeconds.load();
                    float dt=lastDisplay?float(end.displayTime-lastDisplay)*1e-9f:0;
                    lastDisplay=end.displayTime;
                    // 双眼前向量的平均值，避免使用单侧非对称视角决定前进方向。
                    float fx=0,fz=0;
                    for(auto& v:views){
                        auto q=v.pose.orientation;
                        fx-=q.x*q.z+q.w*q.y;
                        fz+=q.x*q.x+q.y*q.y-.5f;
                    }
                    auto stick=controls.read();
                    walk.advance(stick,dt,fx,fz);
                    bool nowMoving=stick.x!=0||stick.z!=0;
                    if(nowMoving!=moving){
                        moving=nowMoving;
                        printf("Stick %s · X %.2f m  Z %.2f m\n",moving?"move":"stop",walk.x,walk.z);
                    }
                    hands.update(d.space,end.displayTime);
                    bool rotating=false;
#ifdef DAWN_GLB
                    if(focused)grab.update(hands,walk,end.displayTime);
                    rotating=grab.owner>=0;
#endif
                    for(int i=0;i<2;i++)eyes[i].render(views[i],seconds,projection[i],walk,hands,rotating);
                    layer.space=d.space;layer.viewCount=2;layer.views=projection;
                    end.layers=layers;end.layerCount=1;
                    if(focused && panel.active && panel.update(end.displayTime,host))++end.layerCount;
                }
            }
#ifdef DAWN_GLB
            if(!end.layerCount)grab.release();
#endif
            // 即便 shouldRender 为 false 也要完成这一帧。
            auto submitted=xrEndFrame(d.session,&end);
            XR(submitted);
            // 只统计成功提交的双目帧。空层帧、暂停间隔和 2D 摇杆不计入。
            if(!end.layerCount || submitted!=XR_SUCCESS)continue;
            studio::vr_frame_presented(); // 两只眼合为一次提交
            ++frames;
            if(!sampleFrame || frames-sampleFrame>=300){
                auto now=std::chrono::steady_clock::now();
                unsigned resume=studio::resume_count();
                if(sampleFrame && resume==sampleResume){
                    double seconds=std::chrono::duration<double>(now-sampleTime).count();
                    if(seconds>0)printf("VR 双目提交 %.1f FPS · stereo=%d\n",(frames-sampleFrame)/seconds,frames);
                }else if(frames==1){
                    printf("xrEndFrame=%d stereo=%d distance=%.2fm\n",int(submitted),frames,modelDistance);
                }
                sampleFrame=frames;
                sampleResume=resume;
                sampleTime=now;
            }
        }
    }catch(int result){return result;}
}

// VicoFun 只派发窗口事件。这个示例选择在进入时启用 OpenXR 和低头退出层。
// 两个回调在同一工作线程执行，与 preview.cpp 的 studio_main 共享数据。
extern "C" void studio_vr_enter(const StudioVrContext* host){
    printf("VR enter t=%.2f\n",sceneSeconds.load());
    controls.publish({});
    immersive.store(true);
#ifdef DAWN_GLB
    printf("单手捏合显示三轴环，左右或上下移动手来旋转飞船，松开隐藏圆环并保留角度。\n");
#endif
#if __has_include("pico_volume.hpp")
    puts("拖动橙色摇杆移动并旋转 Volume 飞船，松手即停。");
#else
    printf("拖动橙色摇杆移动，松手即停。双手捏合时指尖变为金色。\n");
#endif
    if(renderStereo(host)!=0)
        fprintf(stderr,"OpenXR unavailable, returning to preview\n");
    host->request_exit();
}

extern "C" void studio_vr_exit(const StudioVrContext*){
    immersive.store(false);
    controls.publish({});
    printf("VR exit t=%.2f\n",sceneSeconds.load());
}
