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

inline Touch touch() {
    const auto bits = inputReader ? inputReader() : 0;
    return {float(bits & 65535) / 65535.f, float((bits >> 16) & 65535) / 65535.f, bool(bits >> 32)};
}
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_input(studio::Reader reader) {
    studio::inputReader = reader;
}
extern "C" __attribute__((used, visibility("default"))) inline void studio_bind_rate(studio::RateReader reader) {
    studio::rateReader = reader;
}
