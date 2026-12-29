#pragma once
// Both projects supply RGBA frames. No VicoFun-specific encoder or capture API.
#include <studio_files.hpp>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaMuxer.h>
#include <cstdio>
#include <cstring>
#include <memory>

namespace files = studio::files;
constexpr int W = 320, H = 192, frames = 24, fps = 12;
using Frame = std::vector<uint32_t>;
inline void require(bool ok, const char* what) {
    if (!ok) throw std::runtime_error(what);
}

// Limited range luma with neutral chroma. Works with planar and semiplanar 4:2:0.
inline void grayscale(const Frame& pixels, uint8_t* dst) {
    for (int i = 0; i < W*H; ++i) {
        uint32_t v = pixels[i];
        dst[i] = 16 + (66*(v&255) + 129*((v>>8)&255) + 25*((v>>16)&255) + 128)/256;
    }
    std::memset(dst + W*H, 128, W*H/2);
}

struct Encoder {
    AMediaCodec* codec = nullptr;
    AMediaMuxer* mux = nullptr;
    int fd = -1, track = -1;
    bool started = false;
    ~Encoder() {
        if (codec) {
            if (started) AMediaCodec_stop(codec);
            AMediaCodec_delete(codec);
        }
        if (mux) AMediaMuxer_delete(mux);
        if (fd >= 0) close(fd);
    }
    void open(const char* name) {
        using Format = std::unique_ptr<AMediaFormat, decltype(&AMediaFormat_delete)>;
        Format f(AMediaFormat_new(), AMediaFormat_delete);
        require(bool(f), "AMediaFormat_new");
        AMediaFormat_setString(f.get(), "mime", "video/avc");
        AMediaFormat_setInt32(f.get(), "width", W);
        AMediaFormat_setInt32(f.get(), "height", H);
        AMediaFormat_setInt32(f.get(), "bitrate", 500000);
        AMediaFormat_setInt32(f.get(), "frame-rate", fps);
        AMediaFormat_setInt32(f.get(), "i-frame-interval", 1);
        // Prefer planar, then semiplanar. configure() validates the requested layout.
        for (int layout : {19, 21}) {
            codec = AMediaCodec_createEncoderByType("video/avc");
            require(codec, "AMediaCodec_createEncoderByType: AVC encoder unavailable");
            AMediaFormat_setInt32(f.get(), "color-format", layout);
            if (AMediaCodec_configure(codec,f.get(),nullptr,nullptr,AMEDIACODEC_CONFIGURE_FLAG_ENCODE)==AMEDIA_OK) {
                std::printf("AVC color format %d\n", layout);
                break;
            }
            AMediaCodec_delete(codec);
            codec = nullptr;
        }
        require(codec, "AVC configure: no supported YUV420 layout");
        started = AMediaCodec_start(codec)==AMEDIA_OK;
        require(started, "AMediaCodec_start");
        fd = files::open_fd(files::output(name), O_RDWR | O_CREAT | O_TRUNC);
        require(fd >= 0 && lseek(fd, 0, SEEK_SET)==0, "seekable MP4 fd");
        mux = AMediaMuxer_new(fd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
        require(mux, "AMediaMuxer_new");
    }

    template<class Draw> void encode(const char* name, Draw draw) {
        Frame rgba(W*H);
        draw(0, rgba);
        std::printf("first frame generated: %s\n", name);
        std::fflush(stdout);
        open(name);
        constexpr int size = W*H*3/2;
        int next = 0, written = 0, idle = 0;
        for (;;) {
            require(++idle < 500, "AVC timeout");
            if (next <= frames) {
                auto slot = AMediaCodec_dequeueInputBuffer(codec, 10000);
                if (slot >= 0) {
                    bool eos = next == frames;
                    if (!eos) {
                        size_t capacity = 0;
                        auto dst = AMediaCodec_getInputBuffer(codec, slot, &capacity);
                        require(dst && capacity >= size, "AVC input buffer");
                        if (next) draw(next, rgba);
                        grayscale(rgba, dst);
                    }
                    require(AMediaCodec_queueInputBuffer(codec, slot, 0, eos ? 0 : size,
                        next*1000000LL/fps, eos ? AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM : 0)==AMEDIA_OK,
                        "queueInputBuffer");
                    ++next;
                    idle = 0;
                } else require(slot==AMEDIACODEC_INFO_TRY_AGAIN_LATER, "dequeueInputBuffer");
            }
            AMediaCodecBufferInfo info{};
            auto slot = AMediaCodec_dequeueOutputBuffer(codec, &info, 10000);
            if (slot == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
                auto format = AMediaCodec_getOutputFormat(codec);
                require(format, "AVC output format");
                track = AMediaMuxer_addTrack(mux, format);
                AMediaFormat_delete(format);
                require(track >= 0 && AMediaMuxer_start(mux)==AMEDIA_OK, "MP4 start");
            } else if (slot >= 0) {
                idle = 0;
                if (info.size && !(info.flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG)) {
                    size_t capacity = 0;
                    auto src = AMediaCodec_getOutputBuffer(codec, slot, &capacity);
                    require(track >= 0 && src && info.offset >= 0 && size_t(info.offset)+info.size <= capacity,
                            "AVC output buffer");
                    require(AMediaMuxer_writeSampleData(mux, track, src, &info)==AMEDIA_OK, "MP4 sample");
                    ++written;
                }
                require(AMediaCodec_releaseOutputBuffer(codec, slot, false)==AMEDIA_OK, "releaseOutputBuffer");
                if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) break;
            } else require(slot==AMEDIACODEC_INFO_TRY_AGAIN_LATER || slot==AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED,
                           "dequeueOutputBuffer");
        }
        require(AMediaMuxer_stop(mux)==AMEDIA_OK && written==frames, "MP4 finalize");
        AMediaMuxer_delete(mux);
        mux = nullptr;
        require(fsync(fd)==0, "MP4 flush");
        std::printf("%s: %d frames, %lld bytes\n", name, written, (long long)lseek(fd, 0, SEEK_END));
    }
};
