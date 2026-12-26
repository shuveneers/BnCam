// Compact transfer model, indexed by sqrt(linear Rec.709 luminance).
// Slots 0..31 are post-tone Y standard deviations. 32..63 are bounded
// removal fractions for the newly visible part of that variance only.
#ifdef __cplusplus
#pragma once
#include <array>
#include <algorithm>
#include <cmath>
namespace bncam::display {
using std::max;
using std::min;
using std::abs;
using std::sqrt;
using Table=std::array<float,66>;
#define DISPLAY_FN inline
#define DISPLAY_PARAM const Table& table,
#define DISPLAY_AT(i) table[i]
#else
#define DISPLAY_FN
#define DISPLAY_PARAM
// Existing binding 3, following the 8192 tone, 4097 sRGB and 445 Photo words.
#define DISPLAY_AT(i) toneLut[12734+(i)]
#endif
DISPLAY_FN float displaySample(DISPLAY_PARAM float y,int offset){
    float z=31.f*sqrt(min(1.f,max(0.f,y)));
    int i=min(30,int(z));
    float a=DISPLAY_AT(offset+i);
    return a+(z-float(i))*(DISPLAY_AT(offset+i+1)-a);
}
DISPLAY_FN float displaySquare(float x){return x*x;}
DISPLAY_FN float displayGate(float x){
    x=min(1.f,max(0.f,x));
    return x*x*(3.f-2.f*x);
}
// Directional second differences have zero response on affine illumination.
// Under positive decaying correlation, 1.5 sigma^2 is a conservative upper
// bound on curvature variance. Reject slopes and unsupported extremes.
DISPLAY_FN float displayInnovation(float y,float a,float b,float variance){
    float r=y-.5f*(a+b);
    float energy=(r*r+.25f*displaySquare(a-b))/variance;
    return r*(1.f-displayGate((energy-1.5f)/5.f));
}
DISPLAY_FN float displayCorrection(float y,float l,float r,float u,float d,float sigma,float gain){
    if(!(sigma>0.f && gain>0.f))return 0.f;
    float v=max(1.e-14f,sigma*sigma);
    float x=displayInnovation(y,l,r,v),z=displayInnovation(y,u,d,v);
    return -.5f*gain*(x+z);
}
// Noise-subtracted energy with a continuous coring interval. An isolated
// impulse has zero neighbouring support, even if its own SNR is very high.
DISPLAY_FN float bandConfidence(float energy,float noise,float neighbours){
    float signal=max(0.f,energy-noise);
    return signal/(signal+2.f*noise+1.e-14f)*displayGate((neighbours-noise)/(4.f*noise+1.e-14f));
}
#ifdef __cplusplus
struct Transfer {
    std::array<double,32> power{},weight{};
    double encodedPower=0;
    void add(float y,double v){
        if(!std::isfinite(v)||!std::isfinite(y)||v<0)return;
        float z=31.f*sqrt(std::clamp(y,0.f,1.f));
        int i=min(30,int(z));
        double t=z-i;
        power[i]+=(1-t)*v;power[i+1]+=t*v;
        weight[i]+=1-t;weight[i+1]+=t;
        double slope=y<=.0031308f?12.92:1.055/2.4*std::pow(y,1./2.4-1.);
        encodedPower+=v*slope*slope;
    }
    Table finish(double prior,float fine,float medium,float trust,bool cleanup) const {
        Table out{};
        out[64]=std::clamp(trust,0.f,1.f);
        out[65]=medium;
        for(int i=0;i<32;i++){
            int l=max(0,i-1),r=min(31,i+1);
            double n=weight[l]+2*weight[i]+weight[r];
            if(!(n>0))continue;
            double v=(power[l]+2*power[i]+power[r])/n;
            float y=displaySquare(i/31.f);
            float slope=y<=.0031308f?12.92f:1.055f/2.4f*std::pow(y,1.f/2.4f-1.f);
            out[i]=float(sqrt(v))*fine;
            if(cleanup && prior>0 && v>0) {
                double codeVariance=v*slope*slope;
                double excess=max(0.,codeVariance-prior);
                out[32+i]=.24f*out[64]*float(excess/(codeVariance+1./(255.*255.))*n/(n+8.));
            }
        }
        return out;
    }
};
}
#else
vec3 displayResidualAt(int x,int y){
    vec3 rgb=workingAt(x,y);
    if(pc.isRawBayer==0u || PHOTO_AT(15)==0.0)return rgb;
    if(any(lessThan(rgb,vec3(0)))||any(greaterThan(rgb,vec3(1))))return rgb;
    float y0=lumaOf(rgb);
    float gain=displaySample(y0,32);
    if(gain<=0.0)return rgb;
    float delta=displayCorrection(y0,lumaOf(workingAt(x-1,y)),lumaOf(workingAt(x+1,y)),
            lumaOf(workingAt(x,y-1)),lumaOf(workingAt(x,y+1)),displaySample(y0,0),gain);
    // Equal RGB offsets leave both opponent components unchanged.
    return rgb+vec3(clamp(delta,-min(rgb.r,min(rgb.g,rgb.b)),1.0-max(rgb.r,max(rgb.g,rgb.b))));
}
#endif
#undef DISPLAY_AT
#undef DISPLAY_PARAM
#undef DISPLAY_FN
