#pragma once
#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_VULKAN
#include <jni.h>
#include <vulkan/vulkan.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <cstdio>
#include <cstring>
#include <vector>

#define XR(call) do { XrResult r_=(call); if(XR_FAILED(r_)){ \
    printf("%s:%d %s XrResult=%d\n",__FILE__,__LINE__,#call,int(r_)); throw 1; } } while(0)
#define VK(call) do { VkResult r_=(call); if(r_!=VK_SUCCESS){ \
    printf("%s:%d %s VkResult=%d\n",__FILE__,__LINE__,#call,int(r_)); throw 2; } } while(0)

// 先让运行时指定 GPU，再用同一个设备创建 XR Session 和绘图资源。
struct XrDevice {
    XrInstance xr{};
    XrSystemId system{};
    VkInstance instance{};
    VkPhysicalDevice gpu{};
    VkDevice device{};
    uint32_t family{};
    VkQueue queue{};
    XrSession session{};
    XrSpace space{};
    bool handSupport=false;
    XrEnvironmentBlendMode blend{XR_ENVIRONMENT_BLEND_MODE_OPAQUE};
    template<class T> T proc(const char* name) {
        PFN_xrVoidFunction f{};
        XR(xrGetInstanceProcAddr(xr,name,&f));
        return reinterpret_cast<T>(f);
    }
    void init(JavaVM* vm, jobject activity) {
        // Android Loader 的初始化由工程完成。此处使用本次 VR 窗口的上下文。
        PFN_xrInitializeLoaderKHR initLoader=nullptr;
        XR(xrGetInstanceProcAddr(XR_NULL_HANDLE,"xrInitializeLoaderKHR",
            reinterpret_cast<PFN_xrVoidFunction*>(&initLoader)));
        if(!initLoader)throw 1;
        XrLoaderInitInfoAndroidKHR loader{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
        loader.applicationVM=vm;
        loader.applicationContext=activity;
        XR(initLoader(reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR*>(&loader)));

        std::vector<const char*> extensions={XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,XR_KHR_VULKAN_ENABLE2_EXTENSION_NAME};
        uint32_t n=0;
        XR(xrEnumerateInstanceExtensionProperties(nullptr,0,&n,nullptr));
        std::vector<XrExtensionProperties> props(n,{XR_TYPE_EXTENSION_PROPERTIES});
        XR(xrEnumerateInstanceExtensionProperties(nullptr,n,&n,props.data()));
        for(auto name:extensions){
            bool found=false;
            for(auto& p:props) if(!strcmp(p.extensionName,name))found=true;
            if(!found){printf("Missing %s\n",name); throw 1;}
        }
        // 只启用运行时公布的标准可选扩展，不假设设备支持手部追踪。
#if !__has_include("pico_volume.hpp")
        for(const auto& p:props)if(!strcmp(p.extensionName,XR_EXT_HAND_TRACKING_EXTENSION_NAME)){
            extensions.push_back(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
            break;
        }
#endif
        XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        android.applicationVM=vm;
        android.applicationActivity=activity;
        XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
        info.next=&android;
        strcpy(info.applicationInfo.applicationName,"Vulkan Studio");
        info.applicationInfo.apiVersion=XR_API_VERSION_1_0;
        info.enabledExtensionCount=uint32_t(extensions.size());
        info.enabledExtensionNames=extensions.data();
        auto created=xrCreateInstance(&info,&xr);
        if(XR_FAILED(created)&&extensions.size()>2){
            printf("Optional hand extension rejected (%d), retrying without it\n",int(created));
            info.enabledExtensionCount=2;
            created=xrCreateInstance(&info,&xr);
        }
        XR(created);
        XrInstanceProperties runtime{XR_TYPE_INSTANCE_PROPERTIES};
        XR(xrGetInstanceProperties(xr,&runtime));
        printf("OpenXR: %s\n",runtime.runtimeName);
        XrSystemGetInfo get{XR_TYPE_SYSTEM_GET_INFO};
        get.formFactor=XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
        XR(xrGetSystem(xr,&get,&system));
        if(info.enabledExtensionCount>2){
            XrSystemHandTrackingPropertiesEXT hands{XR_TYPE_SYSTEM_HAND_TRACKING_PROPERTIES_EXT};
            XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES};
            properties.next=&hands;
            handSupport=XR_SUCCEEDED(xrGetSystemProperties(xr,system,&properties))&&hands.supportsHandTracking;
        }
        printf("XR_EXT_hand_tracking enabled=%d supported=%d\n",info.enabledExtensionCount>2,handSupport);
        auto stereo=XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
        XR(xrEnumerateEnvironmentBlendModes(xr,system,stereo,0,&n,nullptr));
        std::vector<XrEnvironmentBlendMode> modes(n);
        XR(xrEnumerateEnvironmentBlendModes(xr,system,stereo,n,&n,modes.data()));
        if(!n)throw 1;
        blend=modes.front();
        for(auto m:modes)if(m==XR_ENVIRONMENT_BLEND_MODE_OPAQUE)blend=m;

        XrGraphicsRequirementsVulkan2KHR req{XR_TYPE_GRAPHICS_REQUIREMENTS_VULKAN2_KHR};
        XR(proc<PFN_xrGetVulkanGraphicsRequirements2KHR>("xrGetVulkanGraphicsRequirements2KHR")(xr,system,&req));
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName="Studio OpenXR";
        app.apiVersion=VK_API_VERSION_1_1;
        if(req.minApiVersionSupported>XR_MAKE_VERSION(1,1,0))
            app.apiVersion=VK_MAKE_API_VERSION(0,XR_VERSION_MAJOR(req.minApiVersionSupported),XR_VERSION_MINOR(req.minApiVersionSupported),0);
        VkInstanceCreateInfo vi{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        vi.pApplicationInfo=&app;
        XrVulkanInstanceCreateInfoKHR xi{XR_TYPE_VULKAN_INSTANCE_CREATE_INFO_KHR};
        xi.systemId=system;
        xi.pfnGetInstanceProcAddr=vkGetInstanceProcAddr;
        xi.vulkanCreateInfo=&vi;
        VkResult result{};
        XR(proc<PFN_xrCreateVulkanInstanceKHR>("xrCreateVulkanInstanceKHR")(xr,&xi,&instance,&result));
        VK(result);
        XrVulkanGraphicsDeviceGetInfoKHR query{XR_TYPE_VULKAN_GRAPHICS_DEVICE_GET_INFO_KHR};
        query.systemId=system;
        query.vulkanInstance=instance;
        auto selected=proc<PFN_xrGetVulkanGraphicsDevice2KHR>("xrGetVulkanGraphicsDevice2KHR")(xr,&query,&gpu);
        printf("\nxrGetVulkanGraphicsDevice2KHR=%d\n",int(selected));
        XR(selected);
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,&n,nullptr);
        std::vector<VkQueueFamilyProperties> families(n);
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,&n,families.data());
        while(family<n && !(families[family].queueFlags&VK_QUEUE_GRAPHICS_BIT))++family;
        if(family==n)throw 2;
        float priority=1;
        VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        q.queueFamilyIndex=family;q.queueCount=1;q.pQueuePriorities=&priority;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount=1;di.pQueueCreateInfos=&q;
        XrVulkanDeviceCreateInfoKHR xd{XR_TYPE_VULKAN_DEVICE_CREATE_INFO_KHR};
        xd.systemId=system;
        xd.pfnGetInstanceProcAddr=vkGetInstanceProcAddr;
        xd.vulkanPhysicalDevice=gpu;
        xd.vulkanCreateInfo=&di;
        XR(proc<PFN_xrCreateVulkanDeviceKHR>("xrCreateVulkanDeviceKHR")(xr,&xd,&device,&result));
        VK(result);
        vkGetDeviceQueue(device,family,0,&queue);
        XrGraphicsBindingVulkan2KHR binding{XR_TYPE_GRAPHICS_BINDING_VULKAN2_KHR};
        binding.instance=instance;binding.physicalDevice=gpu;binding.device=device;
        binding.queueFamilyIndex=family;
        XrSessionCreateInfo si{XR_TYPE_SESSION_CREATE_INFO};
        si.next=&binding;si.systemId=system;
        XR(xrCreateSession(xr,&si,&session));
        XrReferenceSpaceCreateInfo local{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
        local.referenceSpaceType=XR_REFERENCE_SPACE_TYPE_LOCAL;
        local.poseInReferenceSpace.orientation.w=1;
        XR(xrCreateReferenceSpace(session,&local,&space));
        printf("xrCreateSession OK, LOCAL space, blend=%d\n",int(blend));
    }
    ~XrDevice(){
        if(device)vkDeviceWaitIdle(device);
        if(space)xrDestroySpace(space);
        if(session)xrDestroySession(session);
        if(device)vkDestroyDevice(device,nullptr);
        if(instance)vkDestroyInstance(instance,nullptr);
        if(xr)xrDestroyInstance(xr);
    }
};
