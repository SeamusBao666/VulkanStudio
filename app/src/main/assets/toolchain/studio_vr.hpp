#pragma once
#include <jni.h>

// Optional Activity events, independent of any graphics API. Both callbacks run
// on one worker, concurrently with studio_main. Keep context only until exit.
// A long enter loop must check stop_requested() so exit can be dispatched.
struct StudioVrContext {
    JavaVM* vm;
    jobject activity;
    bool (*stop_requested)();
    void (*request_exit)();
    JNIEnv* env; // Only on the callback thread. Never pass this to another thread.
};
extern "C" void studio_vr_enter(const StudioVrContext* context);
extern "C" void studio_vr_exit(const StudioVrContext* context);

// For studio_main and attached project threads. The returned reference belongs
// to the caller's thread. DeleteLocalRef after use. Null outside a VR visit.
namespace studio {
// Window requests are asynchronous and use the same Activity as the toolbar.
// They do not load OpenXR. Call once per button press, not on every frame.
using VrStateReader = int (*)(); // 0 unavailable, 1 closed, 2 open
using VrRequest = void (*)(bool);
inline VrStateReader readVrState=nullptr;
inline VrRequest requestVr=nullptr;
inline bool vr_available(){return readVrState && readVrState()!=0;}
inline bool vr_active(){return readVrState && readVrState()==2;}
// Keep availability truthful. A user-initiated request on a phone opens VicoFun's VR guidance.
inline void enter_vr(){if(requestVr && !vr_active())requestVr(true);}
inline void exit_vr(){if(requestVr && vr_active())requestVr(false);}
// Optional measurement only. Call once after a successful non-empty VR frame,
// never once per eye. The project retains control of its own render loop.
using VrPresented = void (*)();
inline VrPresented reportVrFrame=nullptr;
inline void vr_frame_presented(){if(reportVrFrame)reportVrFrame();}
using ActivityReader = jobject (*)(JNIEnv*);
inline ActivityReader readActivity=nullptr;
inline JavaVM* vm=nullptr;
inline JavaVM* java_vm(){return vm;}
inline jobject vr_activity(JNIEnv* env){return env&&readActivity?readActivity(env):nullptr;}
}
extern "C" __attribute__((used,visibility("default"))) inline void studio_bind_vr_window(
        studio::VrStateReader read,studio::VrRequest request){
    studio::readVrState=read;
    studio::requestVr=request;
}
extern "C" __attribute__((used,visibility("default"))) inline void studio_bind_vr(
        JavaVM* vm,studio::ActivityReader reader){
    studio::vm=vm;
    studio::readActivity=reader;
}
extern "C" __attribute__((used,visibility("default"))) inline void studio_bind_vr_frames(
        studio::VrPresented presented){
    studio::reportVrFrame=presented;
}
