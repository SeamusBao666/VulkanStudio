#pragma once
#include <cstdint>

// touch() and touches() use top-left (0, 0) to bottom-right (1, 1).
namespace studio {
struct Touch { float x, y; bool down; };
using Reader = std::uint64_t (*)();
inline Reader inputReader = nullptr;

// Window preference only. The project controls its own frame timing and presentation.
using RateReader = unsigned (*)();
inline RateReader rateReader = nullptr;
inline unsigned target_fps() { return rateReader ? rateReader() : 60U; }

// A slow frame is still a frame. Only reset animation timing on an actual resume.
inline RateReader resumeReader = nullptr;
inline unsigned resume_count() { return resumeReader ? resumeReader() : 0U; }

struct WindowSize { int width, height; };
struct Pointer {
    int id;
    float x, y;
    bool down, pressed, released, tapped;
};
struct TouchState {
    Pointer points[32];
    int count;
    const Pointer* begin() const { return points; }
    const Pointer* end() const { return points + count; }
};
using PointReader = int (*)(std::uint64_t*, int);
inline PointReader pointReader = nullptr;
inline Reader sizeReader = nullptr;
inline void (*presented)() = nullptr;

// Surface pixel extent requested by the host, independent of any existing swapchain.
inline WindowSize window_size() {
    auto bits = sizeReader ? sizeReader() : 0;
    return {int(bits >> 32), int(bits & 0xffffffffu)};
}
// One coherent sample. All distances are pixels. width/height are the render
// target, view_* is its displayed rectangle inside the Android window (origin
// top left). During IME input the view may be uniformly scaled. Insets are
// relative to the WINDOW; do not subtract them again from the fitted target.
struct WindowInsets { int left, top, right, bottom; };
struct WindowInfo {
    int width, height;
    int view_left, view_top, view_width, view_height;
    int window_width, window_height;
    int rotation; // Android Display rotation from natural orientation: 0/90/180/270 degrees
    int density_dpi; // px per dp = density_dpi / 160.f
    bool fullscreen, ime, visible, focused;
    WindowInsets safe_insets, ime_insets; // visible system bars + cutout, then IME
    unsigned generation; // changes on metadata too; not a swapchain serial
};
using ViewportReader = void (*)(std::int32_t*, int);
using MotionReader = int (*)(std::int32_t*, int);
inline ViewportReader viewportReader = nullptr;
inline MotionReader motionReader = nullptr;
inline WindowInfo window_info() {
    std::int32_t v[23]{};
    if (viewportReader) viewportReader(v, 23);
    return {v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9],
            bool(v[10]), bool(v[11]), bool(v[12]), bool(v[13]),
            {v[14], v[15], v[16], v[17]}, {v[18], v[19], v[20], v[21]}, unsigned(v[22])};
}

// Android MotionEvent values, compatible with AMOTION_EVENT_* in <android/input.h>.
// Local render pixels (unclamped), already mapped through view scaling and rotation.
// IDs persist for a contact, indices can change on every event.
struct MotionPoint {
    int id, tool_type;
    float x, y, pressure, size, touch_major, touch_minor, orientation, tilt, hscroll, vscroll;
};
struct MotionEvent {
    int action, action_index, count; // masked action; use index for down/up only
    std::uint64_t time_ms, down_time_ms; // Android uptime
    int source, buttons, meta_state, flags, action_button, device_id;
    unsigned generation; // window_info() sample at dispatch
    MotionPoint points[32]; // only [0,count) is valid, including any lifting pointer
};
// Optional FIFO, independent of touches(). Drain with while (poll_motion(e)).
// Includes batched moves, hover, scroll and buttons delivered to the viewport.
// ACTION_CANCEL ends the stream. A host reset or overflow (256 samples) can
// replace unread events with a zero-point CANCEL; wait for a new DOWN.
inline bool poll_motion(MotionEvent& e) {
    std::int32_t v[14 + 12 * 32];
    if (!motionReader || !motionReader(v, 14 + 12 * 32)) return false;
    auto bits = [](int lo, int hi) { return std::uint32_t(lo) | (std::uint64_t(hi) << 32); };
    auto f = [](int n) { float value; __builtin_memcpy(&value, &n, sizeof(value)); return value; };
    e.action = v[0]; e.action_index = v[1]; e.count = v[2];
    e.time_ms = bits(v[3], v[4]); e.down_time_ms = bits(v[12], v[13]);
    e.source = v[5]; e.buttons = v[6]; e.meta_state = v[7]; e.flags = v[8];
    e.action_button = v[9]; e.generation = unsigned(v[10]); e.device_id = v[11];
    for (int i = 0; i < e.count; ++i) {
        auto p = v + 14 + i * 12;
        e.points[i] = {p[0], p[1], f(p[2]), f(p[3]), f(p[4]), f(p[5]),
                       f(p[6]), f(p[7]), f(p[8]), f(p[9]), f(p[10]), f(p[11])};
    }
    return true;
}
// Optional metric. Call once after each successful or suboptimal presentation.
inline void frame_presented() { if (presented) presented(); }

// Read once per frame. Edges are latched per Android pointer ID until read.
// A short tap between frames can set both pressed and released with down=false.
inline TouchState touches() {
    TouchState result{};
    std::uint64_t raw[32];
    if (pointReader) result.count = pointReader(raw, 32);
    for (int i = 0; i < result.count; ++i) {
        auto bits = raw[i], flags = bits >> 37;
        result.points[i] = {int((bits >> 32) & 31), float(bits & 65535) / 65535.f,
            float((bits >> 16) & 65535) / 65535.f, bool(flags & 1), bool(flags & 2),
            bool(flags & 4), bool(flags & 8)};
    }
    return result;
}

inline Touch touch() {
    const auto bits = inputReader ? inputReader() : 0;
    return {float(bits & 65535) / 65535.f, float((bits >> 16) & 65535) / 65535.f, bool(bits >> 32)};
}
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_window(
        studio::Reader size, studio::PointReader points, void (*present)()) {
    studio::sizeReader = size;
    studio::pointReader = points;
    studio::presented = present;
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_input(studio::Reader reader) {
    studio::inputReader = reader;
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_rate(studio::RateReader reader) {
    studio::rateReader = reader;
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_resumes(studio::RateReader reader) {
    studio::resumeReader = reader;
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_motion(
        studio::ViewportReader viewport, studio::MotionReader motion) {
    studio::viewportReader = viewport;
    studio::motionReader = motion;
}
