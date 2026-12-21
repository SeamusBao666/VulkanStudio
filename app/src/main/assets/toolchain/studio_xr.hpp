#pragma once
// Compatibility for saved 0.10.0–0.10.7 projects only. New programs include
// studio_vr.hpp and the Khronos headers directly. No frame or layer hooks.
#include <studio_vr.hpp>
#ifndef XR_USE_PLATFORM_ANDROID
#define XR_USE_PLATFORM_ANDROID
#endif
#ifndef XR_USE_GRAPHICS_API_VULKAN
#define XR_USE_GRAPHICS_API_VULKAN
#endif
#include <vulkan/vulkan.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <cstdio>

using StudioXrContext = StudioVrContext;
extern "C" inline bool studio_init_openxr(const StudioVrContext* ctx, bool oldPanel=false){
    if(oldPanel)printf("Use the VR button or Back to exit. The gaze panel is now sample code.\n");
    PFN_xrInitializeLoaderKHR init=nullptr;
    if(!ctx || XR_FAILED(xrGetInstanceProcAddr(XR_NULL_HANDLE,"xrInitializeLoaderKHR",
        reinterpret_cast<PFN_xrVoidFunction*>(&init))) || !init)return false;
    XrLoaderInitInfoAndroidKHR info{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
    info.applicationVM=ctx->vm;
    info.applicationContext=ctx->activity;
    return XR_SUCCEEDED(init(reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR*>(&info)));
}

// The first preview used a blocking entry instead of separate enter/exit events.
extern "C" int studio_xr_main(const StudioXrContext*) __attribute__((weak));
extern "C" __attribute__((used,visibility("default"))) inline void studio_legacy_enter(const StudioVrContext* ctx){
    if(!studio_xr_main)return;
    if(studio_init_openxr(ctx))studio_xr_main(ctx);
    ctx->request_exit();
}
