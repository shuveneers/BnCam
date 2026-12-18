#pragma once
#include "PhysicalChromaDenoise.h"
#include <atomic>

namespace bncam::luma {
using Pixel = chroma::Pixel;
// Debug process-local override; no saved profile setting or release UI control.
inline std::atomic<bool> debugEnabled{true};
struct Model {
    float varianceY = 0, confidence = 0;
    bool adaptiveCoherentLuma = false;
    bool valid() const {
        return std::isfinite(varianceY) && varianceY > 0 &&
               std::isfinite(confidence) && confidence > 0 && confidence <= 1;
    }
};
inline Model fromNoiseState(const spectra2::NoiseState& state, bool available) {
    Model m{float(state.varianceY), float(state.confidence)};
    return available && m.valid() ? m : Model{};
}
struct Result { Pixel pixel; float hf=0, mid=0, structure=0, pressure=0, support=0, agreement=0, hfDelta=0, midDelta=0; };
#include "vulkan/shaders/luma_reconstruction.glsl"
// Redundant directional lifting residuals at spacing 1 and 2. Each prediction
// reproduces affine illumination exactly; no coarse/DC band is attenuated.
// Five parallel residuals provide noise-normalized continuity evidence, including
// weak lines. All evidence reads immutable demosaic Y; the luma correction is
// added to post-chroma RGB. The CPU uses the same immutable source, including
// when chroma preserves WB/CCM-domain Y rather than camera-domain Y.
template<class Read, class Shape>
Result filter(int x, int y, Model model, Pixel postChroma, Read read, Shape shape, bool adaptive = true) {
    if (!model.valid() || !chroma::finite(postChroma)) return {postChroma};
    const float center=chroma::opponent(read(x,y))[0];
    const float localShape=shape(x,y);
    const float v=model.varianceY*localShape*localShape;
    if (!(v>0) || !std::isfinite(v)) return {postChroma};
    // Dimensionless SNR knee sqrt(1000), independent of ISO and camera identity.
    const float physical=model.confidence*v/(v+0.001f*center*center);
    const float pressure=adaptive ? bncam::physical::noisePressure(v,center) : 0.f;
    float correction=0.f,structure=0.f,support=0.f,agreement=0.f;
    float authority[2],applied[2],previous[4],priorSupport[4];
    // [1,-1/2,-1/2] energy. Use the independent upper estimate for
    // positive, decaying demosaic correlations when no lag model exists.
    float noise=1.5f*v;
    const int dx[4]={1,0,1,1}, dy[4]={0,1,1,-1};
    bool adaptiveCoherentLuma=model.adaptiveCoherentLuma;
    for(int dir=0;dir<4;++dir){
        previous[dir]=0.f;
        priorSupport[dir]=0.f;
    }
    for(int band=0;band<2;++band){
        int radius=band+1;
        float delta=0.f,weight=0.f,veto=0.f;
        for(int dir=0;dir<4;++dir){
            float left=0.f,right=0.f,residual=0.f,power=0.f;
            for(int k=-2;k<=2;++k){
                int xx=x-k*dy[dir], yy=y+k*dx[dir];
                int ax=xx-radius*dx[dir], ay=yy-radius*dy[dir];
                int bx=xx+radius*dx[dir], by=yy+radius*dy[dir];
                float c=chroma::opponent(read(xx,yy))[0];
                float a=chroma::opponent(read(ax,ay))[0];
                float b=chroma::opponent(read(bx,by))[0];
                float r=c-.5f*(a+b);
                if(!std::isfinite(r))return {postChroma};
                if(k<0)left+=.5f*r;
                else if(k>0)right+=.5f*r;
                else residual=r;
                power+=r*r;
            }
            DirectionResult q=lumaDirection(left,right,residual,.2f*power,
                    noise,previous[dir],priorSupport[dir]);
            previous[dir]=residual;
            priorSupport[dir]=q.support;
            support+=.125f*q.support;
            agreement+=.25f*q.agreement;
            // Only a strong repeatable response vetoes unrelated axes.
            // Across-edge weights vanish first, leaving tangent filtering.
            veto=max(veto,lumaRamp((q.support-.62f)/.32f));
            structure+=.125f*q.structure;
            delta+=q.weight*residual;
            weight+=q.weight;
        }
        float cap=band==0?.28f+.32f*pressure:.16f+.20f*pressure;
        if(adaptiveCoherentLuma)cap*=1.f+.20f*(1.f-veto);
        // Both predictors share the centre. Spend only remaining authority
        // on the parent and keep the sum a convex interpolation.
        float gain=.25f*physical*cap*(1.f-veto);
        if(band==1)gain*=1.f-authority[0];
        authority[band]=gain*weight;
        applied[band]=gain*delta;
        correction+=applied[band];
    }
    Pixel out{postChroma[0]-correction,postChroma[1]-correction,postChroma[2]-correction};
    if(!chroma::finite(out)) return {postChroma};
    return {out,authority[0],authority[1],structure,pressure,support,agreement,applied[0],applied[1]};
}
} // namespace bncam::luma
