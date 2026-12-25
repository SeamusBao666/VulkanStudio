#pragma once
#include <cerrno>

// Android grants belong to the app UID, not a project. Request only after an
// explicit user action, with the flat window in the foreground. Never block rendering.
extern "C" int studio_permission(int capability, int request);

namespace studio {
enum class permission { microphone = 1, camera = 2, android_hand_tracking = 4, pico_hand_tracking = 8 };

// 0 granted; EACCES not granted; EINPROGRESS pending; ENOTSUP isolated
// console or missing declaration/platform hand permission; EPERM automated request; EBUSY other request; ENODEV no broker.
// Recheck on resume and always handle failure when opening the actual device.
inline int check_permission(permission p) {
    return studio_permission(static_cast<int>(p), 0);
}
// Nonblocking. One prompt per permission per manual run. Poll check_permission.
inline int request_permission(permission p) {
    return studio_permission(static_cast<int>(p), 1);
}
}
