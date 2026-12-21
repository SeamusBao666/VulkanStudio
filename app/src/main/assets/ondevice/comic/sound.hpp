#pragma once
// 可编辑的 C++ 音效示例。音量范围 0…1，声像 -1 左、+1 右，时间以秒计。
// tone(起始频率, 结束频率, 时长, 音量, 声像, 延迟, 噪声比例)。
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <mutex>
#ifdef __ANDROID__
#include <aaudio/AAudio.h>
#include <cstdio>
#include <thread>
#include <chrono>
#endif

namespace audio {
struct Voice {
    float hz, end, length, gain, pan=0, delay=0, noise=0;
    float (*sample)(float seconds)=nullptr;
    float age=0, phase=0, low=0;
    bool chip=false;
};

// 平面与 XR 线程只提交短消息。写入设备时不持有互斥锁。
inline std::mutex lock;
inline Voice pending[32];
inline int count=0;
inline std::atomic<bool> paused{false};
inline int restart=-1;
inline void reset(bool withMusic){
    std::lock_guard<std::mutex> guard(lock);
    restart=withMusic?1:0;
    count=0;
    paused=false;
}
inline void post(Voice v){
    std::lock_guard<std::mutex> guard(lock);
    if(count<32)pending[count++]=v;
}
inline void tone(float hz,float end,float seconds,float gain,float pan=0,float delay=0,float noise=0){
    post({hz,end,seconds,gain,pan,delay,noise});
}
inline void reward(float pitch=740,float pan=0){
    tone(pitch,pitch,.10f,.17f,pan);
    tone(pitch*1.5f,pitch*1.5f,.21f,.14f,pan,.074f);
}
inline void boom(float pan=0){
    tone(178,42,.38f,.34f,pan,0,.26f);
    tone(97,35,.64f,.31f,pan,.024f,.84f);
}
inline void win(){
    constexpr float notes[]={523,659,784,988,1047};
    for(int i=0;i<5;i++){
        float hz=notes[i];
        tone(hz,hz,.29f,.16f,0,.092f*i);
    }
}

struct Mixer {
    using Score=void (*)(Mixer&,unsigned);
    Voice voices[24]{};
    uint32_t seed=58193;
    int rate, beatFrames=0;
    unsigned beat=0;
    Score score;
    bool musicOn=true;
    explicit Mixer(int sr,Score music=nullptr):rate(sr),score(music){}
    void add(Voice v){
        Voice* slot=voices;
        for(auto& s:voices){
            if(s.length<=0){slot=&s;break;}
            if(s.length-s.age<slot->length-slot->age)slot=&s;
        }
        v.age=-v.delay;*slot=v;
    }
    void render(float* out,int frames){
        if(paused){std::fill_n(out,frames*2,0.f);return;}
        {
            std::lock_guard<std::mutex> guard(lock);
            if(restart>=0){
                for(auto& v:voices)v={};
                beatFrames=0;beat=0;musicOn=restart!=0;restart=-1;
            }
            for(int i=0;i<count;i++)add(pending[i]);
            count=0;
        }
        float dt=1.f/rate;
        for(int i=0;i<frames;i++){
            // 以音频采样为时钟，每八分音符调用一次乐谱，无需跟随渲染帧率。
            if(score&&musicOn&&beatFrames--<=0){score(*this,beat++);beatFrames=rate/5-1;}
            float l=0,r=0;
            for(auto& v:voices){
                if(v.length<=0)continue;
                float t=v.age;v.age+=dt;
                if(t<0)continue;
                if(t>=v.length){v.length=0;continue;}
                float s;
                if(v.sample)s=v.sample(t);
                else{
                    float tail=1-t/v.length;
                    float pitch=v.end+(v.hz-v.end)*tail*tail;
                    v.phase+=pitch*dt;
                    v.phase-=std::floor(v.phase);
                    float wave=std::sin(6.2831853f*v.phase);
                    if(v.chip){
                        // 有限谐波的方波，避免直接对正弦取符号产生刺耳的混叠。
                        float x=wave*wave;
                        wave*=1.9f+x*(-2.35f+1.35f*x);
                    }
                    if(v.noise>0){
                        seed=seed*1664525u+1013904223u;
                        float white=(seed>>8)*(1.f/8388608.f)-1;
                        v.low+=(white-v.low)*(.07f+.43f*tail);
                        wave+=(2*v.low-wave)*v.noise;
                    }
                    s=wave*std::min(1.f,t*400)*tail*tail;
                }
                s*=v.gain;
                l+=s*(1-std::max(0.f,v.pan));
                r+=s*(1+std::min(0.f,v.pan));
            }
            *out++=std::clamp(l,-.95f,.95f);
            *out++=std::clamp(r,-.95f,.95f);
        }
    }
};

#ifdef __ANDROID__
// 工程暂停检查点会挂起用户线程。使用独立写线程，绝不在系统回调里等待恢复。
class Player {
    std::atomic<bool> stop{false};
    std::thread worker;
    void run(Mixer::Score score){
        bool reported=false;
        while(!stop){
            AAudioStreamBuilder* b=nullptr;
            AAudioStream* stream=nullptr;
            auto rc=AAudio_createStreamBuilder(&b);
            if(rc==AAUDIO_OK){
                AAudioStreamBuilder_setUsage(b,AAUDIO_USAGE_GAME);
                AAudioStreamBuilder_setChannelCount(b,2);
                AAudioStreamBuilder_setFormat(b,AAUDIO_FORMAT_PCM_FLOAT);
                AAudioStreamBuilder_setPerformanceMode(b,AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
                rc=AAudioStreamBuilder_openStream(b,&stream);
                AAudioStreamBuilder_delete(b);
            }
            if(rc==AAUDIO_OK){
                const int rate=AAudioStream_getSampleRate(stream);
                int burst=AAudioStream_getFramesPerBurst(stream);
                if(burst>0)AAudioStream_setBufferSizeInFrames(stream,3*burst);
                Mixer mixer(rate,score);
                rc=AAudioStream_requestStart(stream);
                if(rc==AAUDIO_OK){
                    std::printf("AAudio %d Hz · stereo\n",rate);
                    std::fflush(stdout);
                    reported=false;
                }
                float pcm[2*240];
                while(!stop&&rc==AAUDIO_OK){
                    mixer.render(pcm,240);
                    for(int n=0;n<240&&!stop;){
                        auto written=AAudioStream_write(stream,pcm+2*n,240-n,100000000LL);
                        if(written<=0){rc=written<0?written:AAUDIO_ERROR_TIMEOUT;break;}
                        n+=written;
                    }
                }
                AAudioStream_close(stream);
            }
            if(!stop){
                if(!reported)std::printf("AAudio %d · 暂时静音，等待设备\n",rc);
                reported=true;
                for(int i=0;i<20&&!stop;i++)std::this_thread::sleep_for(std::chrono::milliseconds(50));
                std::lock_guard<std::mutex> guard(lock);
                count=0; // 断开期间的音效不在重连时补播
            }
        }
    }
public:
    explicit Player(Mixer::Score score=nullptr):worker([this,score]{run(score);}){}
    ~Player(){stop=true;worker.join();}
};
#endif
} // namespace audio
