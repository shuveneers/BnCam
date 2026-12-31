#pragma once
#include <algorithm>
#include <cmath>

namespace bncam::residual {
// Frozen-weight estimate of Var((1-a)*centre+a*prediction)/Var(centre).
// This is an RMS model, never a measurement of residual image texture.
// The common mode passes through. No second confidence or fusion discount.
inline double bandPowerRatio(int octave,int component,double removal,double pair){
    if(!std::isfinite(removal)||!std::isfinite(pair)||octave<0||octave>=4)return 1.;
    // Fine Y can restore the five-row projection, once on axial and twice
    // on diagonal predictors, so reserve .85 * (1+2)/(2*5) of the centre.
    // The whitened chroma mean includes its centre. Coarse synthesis has
    // a mean central bilinear contribution of .75 squared per level.
    // Chroma now reports removal on the band itself. The central synthesis
    // weight does not compound with depth: parent samples are interpolated DC.
    const double centre=octave==0?(component==0?1.-.85*.3:24./25.):
        (component==0?std::pow(.5625,octave):1.);
    const double a=std::clamp(removal,0.,1.)*centre;
    const double supportEnergy=octave==0&&component!=0?1./24.:.25;
    const double rho=std::clamp(pair,0.,1.);
    return rho+(1.-rho)*((1.-a)*(1.-a)+a*a*supportEnergy);
}
}
