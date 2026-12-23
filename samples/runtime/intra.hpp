#pragma once
#include "video.hpp"

// Tiny educational H.264 Baseline encoder. One IDR slice per frame, all macroblocks
// are I_PCM (uncompressed YUV). No codec service. Deliberately large output.
struct Bits {
    std::vector<uint8_t> data;
    int used=0;
    void put(unsigned value,int width=1) {
        while (width--) {
            if (!used) data.push_back(0);
            data.back() |= ((value >> width)&1) << (7-used);
            used=(used+1)&7;
        }
    }
    void ue(unsigned value) {
        int bits=32-__builtin_clz(value+1);
        put(value+1,2*bits-1);
    }
    std::vector<uint8_t> nal(uint8_t header) {
        put(1);
        std::vector<uint8_t> result{0,0,0,1,header};
        int zeros=0;
        for (auto b:data) {
            if (zeros>=2 && b<=3) {result.push_back(3); zeros=0;}
            result.push_back(b);
            zeros=b?0:zeros+1;
        }
        return result;
    }
};
template<class Draw> void intra(const char* name,Draw draw) {
    static_assert(W%16==0 && H%16==0);
    Encoder writer;
    writer.fd=files::open_fd(files::output(name),O_RDWR|O_CREAT|O_TRUNC);
    require(writer.fd>=0,"output fd");
    writer.mux=AMediaMuxer_new(writer.fd,AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
    require(writer.mux,"AMediaMuxer_new");
    Bits s,p;
    s.put(66,8); s.put(0xc0,8); s.put(30,8); // constrained Baseline, level 3
    s.ue(0); s.ue(0); s.ue(2); s.ue(1); s.put(0);
    s.ue(W/16-1); s.ue(H/16-1); s.put(1); s.put(1); s.put(0); s.put(0);
    p.ue(0); p.ue(0); p.put(0,2); p.ue(0); p.ue(0); p.ue(0);
    p.put(0,3); p.ue(0); p.ue(0); p.ue(0); p.put(0,3);
    auto sps=s.nal(0x67),pps=p.nal(0x68);
    auto f=AMediaFormat_new();
    require(f,"format");
    AMediaFormat_setString(f,"mime","video/avc");
    AMediaFormat_setInt32(f,"width",W);
    AMediaFormat_setInt32(f,"height",H);
    AMediaFormat_setInt32(f,"frame-rate",fps);
    AMediaFormat_setBuffer(f,"csd-0",sps.data(),sps.size());
    AMediaFormat_setBuffer(f,"csd-1",pps.data(),pps.size());
    auto track=AMediaMuxer_addTrack(writer.mux,f);
    AMediaFormat_delete(f);
    require(track>=0 && AMediaMuxer_start(writer.mux)==AMEDIA_OK,"start muxer");
    Frame rgba(W*H);
    std::vector<uint8_t> plane(W*H*3/2);
    for (int t=0;t<frames;t++) {
        draw(t,rgba);
        grayscale(rgba,plane.data());
        Bits slice;
        slice.ue(0); slice.ue(2); slice.ue(0); slice.put(0,4);
        slice.ue(t%2); slice.put(0,2); slice.ue(0);
        for (int y=0;y<H;y+=16) for (int x=0;x<W;x+=16) {
            slice.ue(25);
            while (slice.used) slice.put(0);
            for (int row=0;row<16;row++) {
                auto start=plane.begin()+(y+row)*W+x;
                slice.data.insert(slice.data.end(),start,start+16);
            }
            slice.data.insert(slice.data.end(),128,128);
        }
        auto bytes=slice.nal(0x65);
        AMediaCodecBufferInfo info{0,int32_t(bytes.size()),t*1000000LL/fps,AMEDIACODEC_BUFFER_FLAG_KEY_FRAME};
        require(AMediaMuxer_writeSampleData(writer.mux,track,bytes.data(),&info)==AMEDIA_OK,"write IDR");
    }
    require(AMediaMuxer_stop(writer.mux)==AMEDIA_OK,"stop muxer");
    std::printf("CPU I_PCM + AMediaMuxer: %d frames\n",frames);
}
