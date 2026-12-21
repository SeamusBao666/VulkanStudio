#pragma once
#include "sound.hpp"
#include "studio_assets.hpp"
#include <cstring>

// 直接解析 assets/click.wav。点击资源可替换为 8 / 16 位 PCM 单声道或立体声 WAV。
// 不假设 data 总是在第 44 字节，跳过 LIST、JUNK 等附加块。
namespace click {
struct Clip {
    const unsigned char* data=nullptr;
    uint32_t rate=0,frames=0,channels=0,bytes=0;
    static uint32_t u16(const unsigned char* p){return p[0]|(uint32_t(p[1])<<8);}
    static uint32_t u32(const unsigned char* p){return u16(p)|(u16(p+2)<<16);}
    Clip(const unsigned char* p,size_t n){
        if(n<12||memcmp(p,"RIFF",4)||memcmp(p+8,"WAVE",4))return;
        size_t end=8ull+u32(p+4);
        if(end>n)return;
        uint32_t size=0;
        for(size_t at=12;at+8<=end;){
            auto chunk=p+at;
            size_t len=u32(chunk+4);
            at+=8;
            if(len>end-at)return;
            if(!memcmp(chunk,"fmt ",4)){
                if(len<16||u16(p+at)!=1)return;
                channels=u16(p+at+2); rate=u32(p+at+4);
                auto bits=u16(p+at+14);
                if((channels!=1&&channels!=2)||(bits!=8&&bits!=16)||rate<1000||rate>384000)return;
                bytes=bits/8;
                if(u16(p+at+12)!=channels*bytes)return;
            }else if(!memcmp(chunk,"data",4)){
                data=p+at;size=uint32_t(len);
            }
            at+=len+(len&1);
        }
        if(data&&bytes)frames=size/(channels*bytes);
    }
    float at(uint32_t i)const{
        auto p=data+size_t(i)*channels*bytes;
        auto channel=[&](const unsigned char* s){
            return bytes==1?(int(s[0])-128)/128.f:int16_t(u16(s))/32768.f;
        };
        return channels==1?channel(p):.5f*(channel(p)+channel(p+bytes));
    }
};
// studio_assets.hpp 提供只读字节数组。使用设备的采样时钟做线性插值。
inline const Clip& source(){
    static const Clip clip(studio::assets_click_wav,sizeof(studio::assets_click_wav));
    return clip;
}
inline float sample(float seconds){
    const Clip& c=source();
    double pos=double(seconds)*c.rate;
    if(pos>=c.frames)return 0;
    auto i=uint32_t(pos);
    return c.at(i)+float(pos-i)*(c.at(std::min(i+1,c.frames-1))-c.at(i));
}
inline void play(float pan){
    const Clip& c=source();
    if(c.frames)audio::post({0,0,float(c.frames)/c.rate,.64f,pan,0,0,sample});
    else audio::tone(680,340,.09f,.15f,pan);
}
} // namespace click
