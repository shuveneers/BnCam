#pragma once
#include <array>
#include <algorithm>
#include <cmath>

namespace bncam::baseline {
// Project the diagonal sensor shot/read model onto the same R-G and B-G
// axes as the still covariance. The preview has no full demosaic covariance.
// Estimate neutral channel levels relative to the measured raw green.
// This is evaluated once per frame after choosing the final WB and CCM.
inline std::array<float,2> previewColorNoise(const std::array<float,6>& so,
        const std::array<float,3>& wb,const std::array<float,9>& matrix) {
    std::array<float,2> result{};
    for (int c=0;c<3;++c) {
        const float rg=(matrix[c]-matrix[c+3])*wb[c];
        const float bg=(matrix[c+6]-matrix[c+3])*wb[c];
        const float energy=0.5f*(rg*rg+bg*bg);
        result[0]+=energy*so[2*c]*wb[1]/std::max(1.e-5f,wb[c]);
        result[1]+=energy*so[2*c+1];
    }
    return result;
}
}
