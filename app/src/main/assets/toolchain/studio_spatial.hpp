#pragma once
#include <jni.h>

// Borrowed for this run. env belongs to the calling thread. Use one thread
// to drain poll_activity() and delete each returned JNI local reference.
struct StudioSpatialContext {
    JavaVM* vm;
    JNIEnv* env;
    jobject application;
    jclass activity_class;
    jobject (*poll_activity)();  // newly created Activity, or nullptr
    bool (*stop_requested)();
};

extern "C" int studio_spatial_main(const StudioSpatialContext* host);

// An existing main(), studio_main() or VR callback can request a context
// instead. Only a call emits this binding into the linked project. In
// particular, merely including this header must not opt a console into the
// application-UID service. The runner binds once, before any entry executes.
using StudioSpatialReader = const StudioSpatialContext* (*)();
extern "C" {
__attribute__((visibility("default"))) inline StudioSpatialReader studio_spatial_reader = nullptr;
}
namespace studio {
// Null on unsupported devices, before entry, or on a detached thread.
inline const StudioSpatialContext* spatial_context() {
    return studio_spatial_reader ? studio_spatial_reader() : nullptr;
}
}
