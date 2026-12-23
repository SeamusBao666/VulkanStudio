#pragma once
#define PICO_VOLUME_DEMO
#include <thread>

// Owned by the Vulkan entry. Keep the system-rendered volume alive across VR visits.
namespace volume {
struct Worker {
    std::thread thread;
    Worker();
    ~Worker();
};
void rotate(float yaw, float pitch);
bool stopping();
}
