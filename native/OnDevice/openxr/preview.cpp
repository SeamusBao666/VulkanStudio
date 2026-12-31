// 同一条 Vulkan 交换链，进入 VR 后改画可拖动的三维摇杆。
#define VK_USE_PLATFORM_ANDROID_KHR
#include <android/native_window.h>
#include <studio_vr.hpp>
#include "scene.hpp"
#include "settings.hpp"
#include "movement.hpp"
#include "sound.hpp"
#if __has_include("pico_volume.hpp")
#include "pico_volume.hpp"
#endif
#include <algorithm>
#include <chrono>
#include <thread>
#include <cmath>

struct Window {
    VkInstance instance{};
    VkSurfaceKHR surface{};
    VkPhysicalDevice gpu{};
    VkDevice device{};
    VkQueue queue{};
    uint32_t family=0;
    void init(ANativeWindow* window){
        const char* ext[]={VK_KHR_SURFACE_EXTENSION_NAME,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName="VicoFun preview";
        app.apiVersion=VK_API_VERSION_1_1;
        ci.pApplicationInfo=&app;
        ci.enabledExtensionCount=2;ci.ppEnabledExtensionNames=ext;
        VK(vkCreateInstance(&ci,nullptr,&instance));
        VkAndroidSurfaceCreateInfoKHR android{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
        android.window=window;
        VK(vkCreateAndroidSurfaceKHR(instance,&android,nullptr,&surface));
        uint32_t n=0;
        VK(vkEnumeratePhysicalDevices(instance,&n,nullptr));
        std::vector<VkPhysicalDevice> devices(n);
        VK(vkEnumeratePhysicalDevices(instance,&n,devices.data()));
        for(auto candidate:devices){
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&n,nullptr);
            std::vector<VkQueueFamilyProperties> families(n);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&n,families.data());
            for(family=0;family<n;family++){
                VkBool32 present=0;
                VK(vkGetPhysicalDeviceSurfaceSupportKHR(candidate,family,surface,&present));
                if(present && (families[family].queueFlags&VK_QUEUE_GRAPHICS_BIT)){gpu=candidate;break;}
            }
            if(gpu)break;
        }
        if(!gpu){printf("No Vulkan presentation queue\n");throw 2;}
        float priority=1;
        VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        q.queueFamilyIndex=family;q.queueCount=1;q.pQueuePriorities=&priority;
        const char* swap=VK_KHR_SWAPCHAIN_EXTENSION_NAME;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount=1;di.pQueueCreateInfos=&q;
        di.enabledExtensionCount=1;di.ppEnabledExtensionNames=&swap;
        VK(vkCreateDevice(gpu,&di,nullptr,&device));
        vkGetDeviceQueue(device,family,0,&queue);
        printf("Vulkan preview device ready\n");
    }
    ~Window(){
        if(device)vkDestroyDevice(device,nullptr);
        if(surface)vkDestroySurfaceKHR(instance,surface,nullptr);
        if(instance)vkDestroyInstance(instance,nullptr);
    }
};
struct Swap {
    VkDevice device{};
    VkSwapchainKHR chain{};
    VkSemaphore acquired{};
    ~Swap(){
        vkDestroySemaphore(device,acquired,nullptr);
        vkDestroySwapchainKHR(device,chain,nullptr);
    }
};

extern "C" int studio_main(ANativeWindow* window){
    try{
#ifdef PICO_VOLUME_DEMO
        volume::Worker volumeThread; // 切换 VR 不重启 Volume 会话
#endif
        audio::Player player;
        Window w;
        w.init(window);
        using Clock=std::chrono::steady_clock;
        auto last=Clock::now();
        unsigned resume=studio::resume_count();
        // XR availability is set before studio_main. Keep the original cadence for
        // the entire XR-capable run, including the asynchronous entry and exit.
#ifdef PICO_VOLUME_DEMO
        constexpr bool flatOnly=false;
#else
        const bool flatOnly=!studio::vr_available();
#endif
        float time=0;
        bool first=true;
#ifdef DAWN_GLB
        Orbit orbit;
#endif
        for(;;){
            auto bounds=studio::window_size();
            VkSurfaceCapabilitiesKHR caps{};
            VK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(w.gpu,w.surface,&caps));
            uint32_t n=0;
            VK(vkGetPhysicalDeviceSurfaceFormatsKHR(w.gpu,w.surface,&n,nullptr));
            if(!n){printf("No Android surface formats\n");throw 2;}
            std::vector<VkSurfaceFormatKHR> formats(n);
            VK(vkGetPhysicalDeviceSurfaceFormatsKHR(w.gpu,w.surface,&n,formats.data()));
            auto f=formats.front();
            for(auto option:formats)if(option.format==VK_FORMAT_R8G8B8A8_UNORM)f=option;
            VkSwapchainCreateInfoKHR ci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
            ci.surface=w.surface;ci.imageFormat=f.format;ci.imageColorSpace=f.colorSpace;
            ci.minImageCount=caps.minImageCount+1;
            if(caps.maxImageCount)ci.minImageCount=std::min(ci.minImageCount,caps.maxImageCount);
            // 本工程按平面窗口坐标绘制和命中测试，不对顶点预旋转。
            ci.imageExtent.width=std::clamp(uint32_t(bounds.width),caps.minImageExtent.width,caps.maxImageExtent.width);
            ci.imageExtent.height=std::clamp(uint32_t(bounds.height),caps.minImageExtent.height,caps.maxImageExtent.height);
            ci.imageArrayLayers=1;ci.imageUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
            ci.preTransform=(caps.supportedTransforms&VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
                ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR : caps.currentTransform;
            ci.compositeAlpha=VkCompositeAlphaFlagBitsKHR(caps.supportedCompositeAlpha&-caps.supportedCompositeAlpha);
            ci.presentMode=VK_PRESENT_MODE_FIFO_KHR;ci.clipped=VK_TRUE;
            Swap swap{w.device};
            VK(vkCreateSwapchainKHR(w.device,&ci,nullptr,&swap.chain));
            VK(vkGetSwapchainImagesKHR(w.device,swap.chain,&n,nullptr));
            std::vector<VkImage> images(n);
            VK(vkGetSwapchainImagesKHR(w.device,swap.chain,&n,images.data()));
            VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            VK(vkCreateSemaphore(w.device,&sem,nullptr,&swap.acquired));
            Scene scene;
            scene.init(w.device,w.queue,w.family,f.format,ci.imageExtent,images,false,w.gpu);
            float aspect=float(ci.imageExtent.width)/ci.imageExtent.height;
            float h=.55f*std::max(1.f,1.f/aspect),width=h*aspect;
            Drag drag;
            controls.publish({});
            Clock::time_point deadline{};
            bool deadlineValid=false;
            for(;;){
                auto now=Clock::now();
#ifdef PICO_VOLUME_DEMO
                if(volume::stopping())return 0;
#endif
                auto resumed=studio::resume_count();
                if(resume==resumed)time+=std::chrono::duration<float>(now-last).count();
                else deadlineValid=false;
                resume=resumed;last=now;
                sceneSeconds.store(time);
                auto next=studio::window_size();
                if(next.width!=bounds.width||next.height!=bounds.height)break;
                uint32_t i=0;
                auto r=vkAcquireNextImageKHR(w.device,swap.chain,100000000,swap.acquired,VK_NULL_HANDLE,&i);
                if(r==VK_TIMEOUT)continue;
                if(r==VK_ERROR_OUT_OF_DATE_KHR)break;
                if(r!=VK_SUBOPTIMAL_KHR)VK(r);
                auto points=studio::touches();
                bool panel=immersive.load();
                float wpx=float(ci.imageExtent.width),hpx=float(ci.imageExtent.height);
                // 游戏内开关。请求由 VicoFun 异步处理，按钮颜色只跟随真实窗口状态。
                // 手机上也保留入口。没有 OpenXR 运行时时，VicoFun 会在点击后说明如何体验 VR。
                float buttonState=studio::vr_active()?2.f:1.f;
                {
                    auto& b=scene.button;
                    for(int j=0;j<points.count;j++){
                        auto& p=points.points[j];
                        if(!p.pressed)continue;
                        float x=p.x*wpx-b.offset.x,y=p.y*hpx-b.offset.y;
                        if(x<0||x>=b.extent.width||y<0||y>=b.extent.height)continue;
                        audio::reward(studio::vr_active()?440:660);
                        p.pressed=false; // 点按钮的手指不启动摇杆
                        if(studio::vr_active())studio::exit_vr();
                        else studio::enter_vr();
                        break;
                    }
                }
                for(const auto& p:points)if(p.pressed){
#ifdef DAWN_GLB
                    audio::tone(155,310,.28f,.14f,2*p.x-1,0,.13f);
#else
                    audio::tone(523,659,.14f,.12f,2*p.x-1);
#endif
                }
                Stick stick{};
                if(panel)stick=drag.sample(points,wpx,hpx);
                else drag.id=-1;
                controls.publish(stick);
                Camera camera{{0,0,0,time},{0,0,0,1},{-width,width,h,-h},{modelDistance,0,animationSpeed,buttonState},
                    {stick.x,stick.z,wpx,hpx}};
#ifdef DAWN_GLB
                if(!panel)orbit.drag(points,time);
                else orbit.id=-1;
                auto angles=spin.load();
                camera.orbit[0]=angles.yaw;camera.orbit[1]=angles.pitch;
#endif
                scene.draw(i,camera,swap.acquired,panel);
                VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
                p.swapchainCount=1;p.pSwapchains=&swap.chain;p.pImageIndices=&i;
                p.waitSemaphoreCount=1;p.pWaitSemaphores=&scene.targets[i].ready;
                r=vkQueuePresentKHR(w.queue,&p);
                VK(vkWaitForFences(w.device,1,&scene.targets[i].fence,VK_TRUE,UINT64_MAX));
                if(r==VK_ERROR_OUT_OF_DATE_KHR)break;
                if(r!=VK_SUBOPTIMAL_KHR)VK(r);
                studio::frame_presented();
#ifdef PICO_VOLUME_DEMO
                volume::rotate(stick.x * 90, stick.z * 45);
                static bool logged=false;
                if(panel && !logged){puts("Vulkan 2D joystick presented");logged=true;}
#endif
                if(first){printf("vkQueuePresentKHR=%d · preview\n",r);first=false;}
                // 平面预览和摇杆共用用户选择的档位，双目由 OpenXR 独立控帧。
                const unsigned fps=studio::target_fps();
                const auto step=std::chrono::nanoseconds(1000000000/fps);
                if(!flatOnly||panel||fps!=60){
                    deadlineValid=false;
                    std::this_thread::sleep_until(now+step);
                }else{
                    // 平面 60 FPS 累加截止时间，避免每次唤醒的延迟逐帧累积。
                    if(!deadlineValid||now>=deadline+step)deadline=now;
                    deadline+=step;
                    const auto done=Clock::now();
                    // 落后一整帧就放弃追赶，下一帧从实际开始时间重新计时。
                    deadlineValid=done<deadline+step;
                    if(done<deadline)std::this_thread::sleep_until(deadline);
                }
            }
        }
    }catch(int result){return result;}
}
