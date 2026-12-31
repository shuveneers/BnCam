#pragma once
#include "HighlightGamutProtectionV2.h"

namespace bncam::tone {
#include "vulkan/shaders/RawShoulder.glsl"

inline highlight::Rgb softHighlightTone(highlight::Rgb color,float reserve=0.f) noexcept {
    if (!highlight::finiteRgb(color)) return {};
    const float y=rawY(color.r,color.g,color.b);
    if (!(y>1.e-12f)) return {};
    const float cone=rawConeGain(color.r,color.g,color.b,y);
    const float peak=y+cone*(rawPeak(color.r,color.g,color.b,y)-y);
    const float target=rawShoulder(y,reserve);
    const float spread=std::max({color.r,color.g,color.b})-std::min({color.r,color.g,color.b});
    const float gain=cone*rawOpponentGain(y,target,peak,reserve,cone*spread);
    for (int c=0;c<3;c++) color[c]=target+(color[c]-y)*gain;
    return color;
}

inline highlight::Rgb softHighlightGamut(highlight::Rgb color,highlight::Rgb original={}) noexcept {
    if (!highlight::finiteRgb(color)) return {};
    const float y=rawY(color.r,color.g,color.b);
    if (y<=0) return {};
    if (y>=1) return {1,1,1};
    const float prior=rawOccupancy(original.r,original.g,original.b,rawY(original.r,original.g,original.b));
    const float gain=rawOutputGain(color.r,color.g,color.b,y,prior);
    for(int c=0;c<3;++c) color[c]=std::clamp(y+(color[c]-y)*gain,0.f,1.f);
    return color;
}
}
