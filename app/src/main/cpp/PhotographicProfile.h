#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include "PhotoResponse.h"
namespace bncam::photo {
constexpr int inputs=13, words=16+13*33;
using Plan=std::array<float,words>;
// Interpolate measured response offsets once per render, not per pixel.
inline Plan make(const float* raw) {
    Plan p{};
    for (int i=0;i<inputs;i++) {
        // Tone is applied analytically in Photographic.glsl. Only this
        // control has headroom beyond the original measured interval.
        const float maximum=i==12?1.15f:1.f;
        p[i]=std::isfinite(raw[i])?std::clamp(raw[i],i>=10?0.f:-1.f,maximum):0.f;
        if(i!=10 && p[i]!=0.f) {
            p[13]=1.f;
            if(i!=12) p[14]=1.f; // edits remaining after the linear RAW tone step
        }
    }
    if(!p[13]) return p;
    for(int k=0;k<13;k++) {
        int ctrl=k<6?k:k==6?12:k<10?6:7;
        float u=std::min(1.f,p[ctrl])*4.f+4.f;
        int a=std::min(7,int(u));
        for(int i=0;i<=32;i++) {
            auto delta=[&](int row){return row==4?0.f:response[k][row][i]/255.f-i/32.f;};
            p[16+k*33+i]=delta(a)+(u-a)*(delta(a+1)-delta(a));
        }
    }
    return p;
}
using std::clamp;
using std::abs;
using std::pow;
using std::max;
using std::min;
#define PHOTO_CPP
#define PHOTO_AT(i) p[i]
#include "vulkan/shaders/Photographic.glsl"
#undef PHOTO_CPP
#undef PHOTO_AT
inline float encode(float x){return x<=0.0031308f?12.92f*x:1.055f*std::pow(x,1.f/2.4f)-0.055f;}
inline float decode(float x){return x<=0.04045f?x/12.92f:std::pow((x+0.055f)/1.055f,2.4f);}
inline void linear(const Plan& p,float& r,float& g,float& b,float x,float y,bool raw=false) {
    if(!p[raw?14:13])return;
    r=encode(r);g=encode(g);b=encode(b);
    photoControls(p,r,g,b,x,y,raw);
    r=decode(r);g=decode(g);b=decode(b);
}
}
