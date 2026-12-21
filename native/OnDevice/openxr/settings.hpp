#pragma once
// 两个入口共享场景参数，单位为米和倍速。
constexpr float modelDistance = 1.75f;
constexpr float animationSpeed = 1.0f;
constexpr float walkSpeed = .85f;  // 摇杆推满时的速度，米 / 秒

// 两个入口共享这一份场景。2D 主循环推进时间，VR 线程读取快照。
#include <atomic>
inline std::atomic<float> sceneSeconds{0};
inline std::atomic<bool> immersive{false};
