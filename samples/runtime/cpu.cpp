// Save as main.cpp alongside video.hpp and intra.hpp. No window, GPU or external assets.
#include "intra.hpp"
#include <cmath>

void tone() {
    constexpr uint32_t rate = 16000;
    struct Wave {
        char riff[4]; uint32_t length; char wave[4], fmt[4];
        uint32_t chunk; uint16_t pcm, channels; uint32_t hz, bytes;
        uint16_t stride, bits; char data[4]; uint32_t size;
    } header{{'R','I','F','F'},36+rate*2,{'W','A','V','E'},{'f','m','t',' '},
        16,1,1,rate,rate*2,2,16,{'d','a','t','a'},rate*2};
    static_assert(sizeof(header)==44); // Both VicoFun ABIs are little-endian.
    std::ofstream out;
    out.exceptions(std::ios::failbit | std::ios::badbit);
    out.open(files::output("tone.wav"), std::ios::binary);
    out.write(reinterpret_cast<char*>(&header), sizeof(header));
    for (int i=0; i<rate; ++i) {
        int16_t sample = int16_t(12000 * std::sin(6.283185307*440*i/rate));
        out.write(reinterpret_cast<char*>(&sample), 2);
    }
    out.close();
    std::puts("tone.wav OK");
}
int main() try {
    tone();
    auto draw = [](int t, Frame& rgba) {
        // Bright vertical bar moving to the right.
        for (int y=0; y<H; ++y) for (int x=0; x<W; ++x)
            rgba[y*W+x] = (x>=t*12 && x<t*12+40) ? 0xffffffff : 0xff171717;
    };
#ifdef TEST_SYSTEM_ENCODER
    // Diagnostic only. On isolated Android 16, Codec2 can abort on service denial.
    Encoder{}.encode("cpu.mp4", draw);
#else
    intra("cpu.mp4", draw);
#endif
    return 0;
} catch(const std::exception& e) {
    std::fprintf(stderr, "CPU: %s\n", e.what());
    return 1;
}
