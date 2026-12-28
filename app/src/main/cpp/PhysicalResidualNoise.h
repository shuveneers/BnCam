#pragma once
#include "PhysicalNoiseMaps.h"
#include "ResidualTransfer.h"

namespace bncam::physical {
// RMS transfer from sparsely sampled correction fractions. Fine stencils
// overlap, so they share the complement of the three Laplacian energies.
// The terminal low pass remains unchanged. Each covariance is transformed
// by diagonal congruence, never by subtracting an estimated signal power.
struct ResidualNoise {
    std::array<double,3> amplitude{1,1,1},fine{1,1,1};
    std::array<std::array<double,4>,5> remaining{};
    std::array<std::array<double,3>,5> octave{};
};
inline ResidualNoise residualNoise(const Maps& maps,const std::array<double,12>& removal){
    ResidualNoise out;
    for(auto& o:out.octave)o.fill(1.);
    if(maps.tiles.empty())return out;
    double input[3]{},bandInput[5][3]{};
    for(const auto& t:maps.tiles){
        double y=0;
        for(float v:t.luma)y+=.25*v;
        double total[]={y,t.chroma[1],t.chroma[2]};
        double power[5][3]{},amp[5][3]{};
        for(int c=0;c<3;c++){
            input[c]+=total[c];
            double coarse=0;
            for(int i=1;i<5;i++){
                power[i][c]=std::max(0.,i==4?.25*t.low[2][c]:double(t.band[i-1][c]));
                coarse+=power[i][c];
            }
            power[0][c]=std::max(0.,total[c]-coarse);

            for(int i=0;i<5;i++){
                if(coarse>total[c])power[i][c]*=total[c]/coarse;
                double g=i<4?removal[3*i+c]:0.;
                if(!std::isfinite(g))g=0;
                bandInput[i][c]+=power[i][c];
                const double pair=i==0&&c!=0?t.info[c-1]:0.;
                amp[i][c]=std::sqrt(power[i][c]*residual::bandPowerRatio(i,c,g,pair));
                out.remaining[i][c]+=amp[i][c]*amp[i][c];
            }
        }
        for(int i=0;i<5;i++){
            const auto& v=i==0?t.chroma:i==4?t.low[2]:t.band[i-1];
            double rho=v[1]>0&&v[2]>0?v[3]/std::sqrt(double(v[1])*v[2]):0.;
            out.remaining[i][3]+=amp[i][1]*amp[i][2]*std::clamp(rho,-1.,1.);
        }
    }
    for(int c=0;c<3;c++){
        double sum=0;
        for(auto& band:out.remaining)sum+=band[c];
        if(input[c]>0&&sum<input[c])out.amplitude[c]=std::sqrt(sum/input[c]);
        for(int i=0;i<5;i++)if(bandInput[i][c]>0)
            out.octave[i][c]=std::sqrt(out.remaining[i][c]/bandInput[i][c]);
        out.fine[c]=out.octave[0][c];
        if(!(removal[c]>0||removal[c+3]>0||removal[c+6]>0||removal[c+9]>0))
            out.amplitude[c]=out.fine[c]=1.;
    }
    for(auto& band:out.remaining)for(auto& v:band)v/=maps.tiles.size();
    return out;
}
}
