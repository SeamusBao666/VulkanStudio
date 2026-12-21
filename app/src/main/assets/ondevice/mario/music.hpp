#pragma once
#include "sound.hpp"

// 原创 16 小节循环。150 BPM，每格一个八分音符，0 是休止符。
// 前八小节是 G 大调，后半段用拨弦和高音回答。调 transpose 改变整段调性。
namespace music {
constexpr int transpose=0;
constexpr float volume=.76f;
inline float hz(int note){return 440*std::exp2((note+transpose-69)/12.f);}
inline void play(audio::Mixer& m,unsigned tick){
    constexpr int melody[][8]={
        {71,74, 0,79, 0,76,74,71}, {69, 0,73,76,78, 0,76, 0},
        {67,71,74, 0,76,79, 0,74}, {72, 0,71,69, 0,66,69, 0},
        {71,74, 0,79, 0,81,79,74}, {78, 0,74,71,69, 0,66, 0},
        {67,69,72,76, 0,74,72,69}, {71, 0,69,66,67, 0, 0, 0},
        {76, 0,79,83, 0,81,79,76}, {74, 0,71,74,78, 0,74, 0},
        {72,76, 0,79,81, 0,79,76}, {78,74, 0,69, 0,73,74, 0},
        {76,79,83, 0,81,79, 0,76}, {74, 0,78,81,83, 0,81,78},
        {79, 0,76,72,74, 0,69,66}, {67,71,74,79, 0, 0,74,69}
    };
    constexpr int roots[]={43,45,40,38,43,42,36,43,40,35,36,38,40,38,36,43};
    const int bar=(tick/8)%16,k=tick%8;
    const int note=melody[bar][k],root=roots[bar];
    auto chip=[&](int key,float length,float gain,float pan,float delay=0){
        float f=hz(key);
        audio::Voice voice{f,f,length,volume*gain,pan,delay};
        voice.chip=true;m.add(voice);
    };
    if(note){
        chip(note, k%4==0?.29f:.205f,.135f,-.12f);
        chip(note+12,.09f,.032f,.23f,.009f);
        if(k==3||k==6)chip(note,.14f,.042f,.48f,.15f);
    }
    if((k&1)==0){
        float f=hz(root+(k==2?7:k==6?12:0));
        m.add({f,f,.35f,volume*.15f});
        if(k%4==0)m.add({154,47,.15f,volume*.135f});
        else m.add({240,140,.126f,volume*.074f,.08f,0,.88f});
    }else{
        chip(root+19,.114f,.068f,.35f);
        chip(root+24,.118f,.052f,.35f);
        m.add({500,300,.058f,volume*.049f,-.24f,0,1});
    }
    if((bar==7||bar==15)&&k==7)chip(78,.082f,.07f,.2f,.1f);
}
inline void lost(){
    audio::reset(false);
    int i=0;
    for(int key:{79,74,70,67,62,55}){
        audio::tone(hz(key),hz(key-1),.27f,.16f,0,i*.115f);
        ++i;
    }
}
inline void power(){
    int i=0;
    for(int key:{60,64,67,72,76,79}){
        audio::tone(hz(key),hz(key),.155f,.15f,0,i*.067f);
        ++i;
    }
}
} // namespace music
