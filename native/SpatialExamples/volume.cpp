// 用户工程的独立 Spatial 帧循环。主线程仍然负责 Vulkan 窗口。
#include "pico_volume.hpp"
#include "gallery.hpp"
#include <atomic>

namespace volume {
static std::atomic<bool> quit{false};
static std::atomic<float> yaw{0}, pitch{0};

void rotate(float y, float p) { yaw.store(y); pitch.store(p); }
bool stopping() {
    auto* host = studio::spatial_context();
    return host && host->stop_requested();
}

Worker::Worker() {
    auto* entry = studio::spatial_context();
    if (!entry) { puts("Spatial unavailable. Vulkan continues."); return; }
    thread = std::thread([vm = entry->vm] {
        JNIEnv* env = nullptr;
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        // 必须在本线程重新获取 JNIEnv。只传 JavaVM，不跨线程传 JNIEnv。
        auto* host = studio::spatial_context();
        gallery::Program program;
        program.models.push_back({"Dawn", studio::assets_dawn_glb, sizeof(studio::assets_dawn_glb), .23f, 38.f});
        program.stopped = []{ return quit.load(); };
        program.update = [&](auto*, auto&, float) {
            program.yaw = yaw.load();
            program.pitch = pitch.load();
            return true;
        };
        if (gallery::run(host, program)) puts("Volume stopped. Vulkan continues.");
        vm->DetachCurrentThread();
    });
}

Worker::~Worker() {
    quit.store(true);
    if (thread.joinable()) thread.join();
}
} // namespace volume
