#pragma once
#include "HighlightGamutProtectionV2.h"

namespace bncam::highlight {
inline Rgb cellChannelReliability(const std::array<float,4>& values, unsigned pattern) {
    std::array<float,4> q{};
    for(int i=0;i<4;++i) q[i]=float(std::lround((1-defaultRawSampleLoss(values[i]))*255.f))/255.f;
    const int red[4]={0,1,2,3}, blue[4]={3,2,1,0};
    const int r=red[std::min(pattern,3u)], b=blue[std::min(pattern,3u)];
    float green=0; for(int i=0;i<4;++i) if(i!=r && i!=b) green+=q[i]*.5f;
    return {q[r],green,q[b]};
}
template<class Read>
Rgb channelReliabilityAt(int x,int y,Read read) {
    const float cx=x*.5f-.25f, cy=y*.5f-.25f;
    const int ix=int(std::floor(cx)), iy=int(std::floor(cy));
    const auto wx=defaultRawConfidenceWeights(cx-ix), wy=defaultRawConfidenceWeights(cy-iy);
    Rgb q{};
    for(int j=0;j<4;++j) for(int i=0;i<4;++i) {
        const auto c=read(ix+i-1,iy+j-1); const float w=wx[i]*wy[j];
        for(int k=0;k<3;++k) q[k]+=w*c[k];
    }
    return q;
}
inline float chromaticReliability(Rgb q) {
    return std::max({std::min(q.r,q.g),std::min(q.r,q.b),std::min(q.g,q.b)});
}
// Multiscale, edge-aware log-ratio extension. Only censored channels are estimated.
// The reliable guide supplies its measured gradients; ratios are low-frequency
// boundary conditions, with hue/guide edges vetoing transport across colour borders.
template<class ReadRgb,class ReadConfidence>
Rgb reconstructHighlight(int x,int y,const Rgb& center,const Rgb& q,
        const Rgb& gains,ReadRgb read,ReadConfidence reliability) {
    if(std::min({q.r,q.g,q.b})>.999999f) return center;
    // A hard choice between nearly equal channel confidences makes the
    // extrapolated radiance jump. Freeze one continuous WB-balanced guide
    // over the ray, downweighting dark and unreliable measurements.
    const float best=std::max({q.r,q.g,q.b});
    const float neutralFloor=std::max({center.r*gains.r,center.g*gains.g,center.b*gains.b});
    if (best<=1.e-6f) return {neutralFloor/gains.r,neutralFloor/gains.g,neutralFloor/gains.b};
    Rgb weightsQ{};
    float sumQ=0;
    for (int c=0;c<3;c++) {
        const float q2=(q[c]/best)*(q[c]/best);
        weightsQ[c]=q2*q2*smoothstep(.005f,.035f,center[c]);
        sumQ+=weightsQ[c];
    }
    const float usable=smoothstep(0.f,.002f,sumQ);
    for (int c=0;c<3;c++) weightsQ[c]/=std::max(1.e-8f,sumQ);
    const auto guide=[&](Rgb v) {
        return weightsQ.r*gains.r*v.r+weightsQ.g*gains.g*v.g+weightsQ.b*gains.b*v.b;
    };
    const float base=std::max(.001f,guide(center));
    const int dx[8]={1,-1,0,0,1,1,-1,-1},dy[8]={0,0,1,-1,1,-1,1,-1};
    Rgb out=center;
    for(int c=0;c<3;++c) {
        const float recovery=(1-q[c])*usable*(1-weightsQ[c]);
        if(recovery<=1.e-6f) continue;
        float sum=0, weights=0;
        // Long taps can land on similar light beyond a dark frame. Keep the
        // weakest guide continuity along each ray, even when the endpoint matches.
        float path[8]={1,1,1,1,1,1,1,1};
        for(int radius:{2,8,32,128}) for(int d=0;d<8;++d) {
            const int nx=x+dx[d]*radius, ny=y+dy[d]*radius;
            const Rgb n=read(nx,ny), nq=reliability(nx,ny);
            const float mid=guide(read(x+dx[d]*(radius/2),y+dy[d]*(radius/2)));
            const float nearGuide=guide(n);
            path[d]=std::min(path[d],smoothstep(.10f,.55f,std::min(mid,nearGuide)/base));
            if(path[d]<=0.f || n[c]<=.005f) continue;
            const float edge=std::log2(std::max(.001f,nearGuide/base));
            float hue=0;
            for(int k=0;k<3;++k) if(k!=c) {
                float trust=smoothstep(.55f,.95f,std::min(q[k],nq[k]));
                float a=std::max(.001f,center[k]/base), b=std::max(.001f,n[k]/nearGuide);
                hue=std::max(hue,trust*std::abs(std::log2(a/b)));
            }
            const float reliable=weightsQ.r*nq.r+weightsQ.g*nq.g+weightsQ.b*nq.b;
            const float w=path[d]*nq[c]*reliable*smoothstep(.005f,.025f,n[c])*
                    std::exp(-1.5f*edge*edge-8.f*hue*hue);
            sum+=w*std::clamp(std::log2(n[c]*gains[c]/nearGuide),-4.f,4.f);
            weights+=w;
        }
        // With no compatible boundary, use only a neutral WB ratio. No fabricated texture.
        const float support=chromaticReliability(q);
        const float ratio=support*sum/(weights+.5f);
        float estimate=base*std::exp2(ratio)/gains[c];
        const float e=estimate-center[c];
        estimate=center[c]+.5f*(e+std::sqrt(e*e+1e-6f));
        estimate=std::min(estimate,std::max(.02f,center[c])*4.f);
        out[c]=center[c]+(estimate-center[c])*recovery;
    }
    const float fullLoss=1-smoothstep(0.f,.65f,best);
    for(int c=0;c<3;++c) out[c]=out[c]*(1-fullLoss)+(neutralFloor/gains[c])*fullLoss;
    return out;
}

}
