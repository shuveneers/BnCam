#pragma once
#include <array>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <sstream>
#include "RawCameraDngForwardTransform.h"

namespace bncam::color {
template <size_t N>
inline std::string colorVector(const std::array<float,N>& a) {
    std::ostringstream s;
    s.precision(8);
    for (size_t i=0;i<N;++i) s << (i?",":"") << a[i];
    return s.str();
}

inline float colorCondition(const std::array<float,9>& m) {
    float norm=0, adj=0, det=0;
    for (int i=0;i<3;++i) {
        float a=0, b=0;
        for(int j=0;j<3;++j) {
            const int r=(j+1)%3*3, t=(j+2)%3*3, u=(i+1)%3, v=(i+2)%3;
            const float minor=m[r+u]*m[t+v]-m[r+v]*m[t+u];
            if (!i) det+=m[j*3]*minor;
            a+=std::abs(m[3*i+j]);
            b+=std::abs(minor);
        }
        norm=std::max(norm,a);
        adj=std::max(adj,b);
    }
    return std::abs(det)>1e-10f ? norm*adj/std::abs(det) : INFINITY;
}

// Fingerprint the actual linear stage, excluding exposure and nonlinear profile tables.
inline std::string colorTrace(const std::array<float,9>& m, std::array<float,3> wb,
                              float greenRatio, const RawCameraDngForwardTransformResult& d,
                              bool applied) {
    uint64_t hash=14695981039346656037ull;
    auto mix=[&](float x) {
        uint32_t bits;
        std::memcpy(&bits,&x,sizeof(bits));
        hash=(hash^bits)*1099511628211ull;
    };
    mix(greenRatio);
    for (float x:wb) mix(x);
    auto t=m;
    for (int i=0;i<9;++i) {
        mix(m[i]);
        t[i]*=wb[i%3];
    }
    std::ostringstream s;
    s << "linearFingerprint=" << std::hex << hash << std::dec
      << "; linearDomain=individualRGB_to_signed_sRGB_D65"
      << "; linearWb=" << colorVector(wb) << "; linearGreenRatio=" << greenRatio
      << "; linearFinalMatrix=" << colorVector(m)
      << "; linearMatrixCount=1; linearConditionInf=" << colorCondition(m)
      << "; linearNoiseTPreExposure=" << colorVector(t)
      << "; linearDngApplied=" << applied;
    if (d.ready) {
        s << "; linearCandidateCC=" << colorVector(d.interpolatedCC)
          << "; linearCandidateF=" << colorVector(d.interpolatedF)
          << "; linearCandidateInvNeutral=" << colorVector(d.inverseNeutral)
          << "; linearCandidateD50ToRGB=" << colorVector(d.pcsToRgb)
          << "; linearCandidateD50Error=" << d.neutralD50Error
          << "; linearCandidateMatrix=" << colorVector(d.postWbToLinearSrgb);
    }
    return s.str();
}
}
