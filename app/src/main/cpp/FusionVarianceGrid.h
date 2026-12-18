#pragma once
#include <array>
#include <algorithm>
#include <cmath>
#include <string>

namespace bncam {
// Same normalized tile coordinates as the spatial noise field. Accumulate only
// the samples already visited by fusion statistics, never another image pass.
struct FusionVarianceGrid {
    std::array<double,192> sum{};
    std::array<unsigned,192> count{};
    void add(unsigned x,unsigned y,unsigned w,unsigned h,double scale) {
        if(!std::isfinite(scale)||scale<=0||!w||!h)return;
        unsigned k=std::min(11u,y*12/h)*16+std::min(15u,x*16/w);
        sum[k]+=scale; ++count[k];
    }
    std::string encode() const {
        constexpr char hex[]="0123456789abcdef";
        std::string out;
        for(unsigned k=0;k<192;k++){
            if(!count[k])return {};
            int q=std::clamp(int(std::round(255*sum[k]/count[k])),1,255);
            out+=hex[q/16]; out+=hex[q%16];
        }
        return out;
    }
};
}
