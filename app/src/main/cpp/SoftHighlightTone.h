#pragma once
#include "HighlightGamutProtectionV2.h"

namespace bncam::tone {
#include "vulkan/shaders/RawShoulder.glsl"

inline highlight::Rgb softHighlightTone(highlight::Rgb color, float reserve=0.f) noexcept {
    if (!highlight::finiteRgb(color)) return {};
    for(int c=0;c<3;++c) color[c]=std::max(0.f,color[c]);
    float peak=std::max({color.r,color.g,color.b});
    if (peak<=.44f) return color;
    float lo=std::min({color.r,color.g,color.b});
    float offset=(lo<.08f ? lo-6.25f*lo*lo : .04f)*highlight::smoothstep(.44f,.60f,peak);
    for(int c=0;c<3;++c) color[c]-=offset;
    peak-=offset;
    if (peak<=.60f) return color;
    const float y=highlight::luma(color);
    const float target=rawShoulder(y,reserve);
    const float span=peak-y;
    float gain=target/std::max(y,1e-8f);
    const float secant=(rawShoulder(peak,reserve)-target)/std::max(span,1e-6f);
    gain+=(std::min(gain,secant)-gain)*highlight::smoothstep(0.f,.015f,span);
    for(int c=0;c<3;++c) color[c]=target+(color[c]-y)*gain;
    return color;
}
// Continuous grey-axis chroma compression. Both opponent components share one
// gain, preserving hue and luminance; approach the gamut boundary asymptotically.
inline highlight::Rgb softHighlightGamut(highlight::Rgb color) noexcept {
    if(!highlight::finiteRgb(color)) return {};
    const float y=highlight::luma(color);
    if(y<=0) return {};
    if(y>=1) return {1,1,1};
    const float high=std::max({color.r,color.g,color.b})-y;
    const float low=y-std::min({color.r,color.g,color.b});
    const float ratio=std::max(high/std::max(1e-8f,1-y),low/std::max(1e-8f,y));
    if(ratio<=.85f) return color;
    const float t=ratio-.85f;
    const float mapped=.85f+.15f*t/(.15f+t);
    for(int c=0;c<3;++c) color[c]=y+(color[c]-y)*(mapped/ratio);
    return color;
}
}
