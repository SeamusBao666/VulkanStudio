#pragma once
#include <cstdint>

// Coordinates run from the top left (0, 0) to the bottom right (1, 1).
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
