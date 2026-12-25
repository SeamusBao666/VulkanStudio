#pragma once
#include <studio_input.hpp>

// Optional Android window requests for studio_main. No window is created by
// including this header. Console, XR-only and Spatial-only entries return
// Unavailable. The Android system may constrain or ignore any request.
namespace studio {
enum class Orientation { System, Sensor, Landscape, Portrait, Locked };
enum class DisplayMode { Normal, EdgeToEdge, Immersive };
enum class WindowRequest { Invalid = -1, Unavailable = 0, Queued = 1 };
struct WindowState {
    bool can_orient, can_set_display, can_avoid_cutout, can_keep_screen_on;
    Orientation requested_orientation;
    DisplayMode requested_display;
    bool avoid_cutout, keep_screen_on; // requested policy
    bool status_bar_visible, navigation_bar_visible, insets_known; // observed
};
namespace window_detail {
using Control = int (*)(int, int);
inline Control control = nullptr;
inline WindowRequest request(int op, int value) {
    return control ? static_cast<WindowRequest>(control(op, value)) : WindowRequest::Unavailable;
}
}
// These capabilities indicate host support. Queued is asynchronous, same-field
// requests can coalesce and requests may expire on pause or exit. Read back
// window_info() for actual pixels, display rotation, focus, IME and insets.
// Decide how to handle layout, swapchains, projection and input in your project.
inline WindowState window_state() {
    int s = window_detail::control ? window_detail::control(0, 0) : 0;
    return {bool(s&1), bool(s&2), bool(s&4), bool(s&8),
            Orientation((s>>4)&7), DisplayMode((s>>7)&3), bool(s&512), bool(s&1024),
            bool(s&2048), bool(s&4096), bool(s&8192)};
}
inline WindowRequest set_orientation(Orientation value) {
    return window_detail::request(1, int(value));
}
inline WindowRequest set_display_mode(DisplayMode value) {
    return window_detail::request(2, int(value));
}
inline WindowRequest set_fullscreen(bool on) {
    return set_display_mode(on ? DisplayMode::Immersive : DisplayMode::Normal);
}
inline WindowRequest avoid_cutout(bool on) { return window_detail::request(3, on); }
inline WindowRequest keep_screen_on(bool on) { return window_detail::request(4, on); }
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_window_controls(
        studio::window_detail::Control control) {
    studio::window_detail::control = control;
}
