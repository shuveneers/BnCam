#include "PhysicalAwbEstimator.h"
#include "PhotographicProfile.h"
#include "vulkan/shaders/RawShoulder.glsl"
#include "vulkan/shaders/RawBaselineColor.glsl"
#include <cassert>
#include <cstdio>

using namespace bncam;
using RGB = std::array<double,3>;
static awb::Estimate scene(RGB prior, double r, double b, int mode) {
    std::vector<awb::LinearOpponentSample> samples;
    for (int tile=0; tile<192; ++tile) {
        const double delta = mode == 1 ? ((tile%5)-2)*0.043 : mode == 2 ? (tile%2 ? -0.37 : 0.37) : 0;
        for (int i=0; i<32; ++i) {
            double green = 0.22 + 0.02*(i%3);
            double rg = green*(std::exp(delta)/r-1), bg = green*(std::exp(-delta)/b-1);
            samples.push_back({green+0.2126*rg+0.0722*bg, rg,bg,0,tile});
        }
    }
    return awb::resolve(samples,prior,0.001);
}

int main(int argc, char** argv) {
    const RGB indoor{1.42321,1,2.51388}, yellow{1.96422,1,1.97471};
    for (auto prior : {indoor,yellow,RGB{1.41895,1,2.41992},RGB{1.95508,1,1.96777}}) {
        for (auto cast : {RGB{1.212,1,2.97}, RGB{1.81,1,2.21}, RGB{1.0,1,3.2},
                          RGB{2.6,1,0.7}, RGB{2.7,1,2.9}}) {
            auto a=scene(prior,cast[0],cast[2],0);
            assert(a.ambiguity>0.99 && a.confidence<0.001 && a.dataAuthority==0.0);
            for (auto owner : {awb::Owner::Exact,awb::Owner::Recent,awb::Owner::Gains,awb::Owner::Explicit}) {
                auto rich=scene(prior,prior[0]*0.96,prior[2]*1.04,1);
                awb::applyOwner(rich,owner,prior);
                assert(rich.dataAuthority==0.0 && rich.finalGainsRgb==prior);
            }
        }
    }
    auto wall=scene(indoor,1.212,2.97,0);
    assert(wall.validTileCount==192 && wall.acceptedSampleCount==6144);
    auto mixed=scene(indoor,indoor[0],indoor[2],2);
    assert(mixed.confidence<0.10);
    auto rich=scene({1,1,1},1.06,1.09,1);
    awb::applyOwner(rich,awb::Owner::Scene,{1,1,1});
    assert(rich.confidence>0.5 && rich.dataAuthority>0.0);
    assert(std::hypot(std::log(rich.finalGainsRgb[0]),std::log(rich.finalGainsRgb[2]))<=0.080001);
    // Optionally emit the real native plan and independent CPU JPEG references for the Vulkan test.
    FILE* file=argc>1 ? std::fopen(argv[1],"wb") : nullptr;
    if (argc>1) assert(file);
    for(float wp : {-1.f,-0.5f,0.f,0.20f,0.39f,0.60f,1.f}) {
        float controls[photo::inputs]{};
        controls[4]=wp;
        auto plan=photo::make(controls);
        if(file) std::fwrite(plan.data(),sizeof(float),plan.size(),file);
        float last=-1.f;
        for(int i=0;i<=4095;++i){
            float input=rawShoulder(i/4095.f,0.f);
            float r=input,g=input,b=input;
            photo::linear(plan,r,g,b,0,0,true);
            assert(r==g && r==b && r>=last-1.e-6f && r>=0 && r<=1.00001f);
            if(wp==0) assert(r==input);
            float encoded=photo::encode(input);
            assert(std::abs(photo::encode(r)-(encoded+photo::photoDelta(plan,4,encoded)))<2.e-6f);
            last=r;
        }
        for(int code : {41,205,737,1638,2457,3276,4013}) {
            float base=rawShoulder(code/4095.f,0.f);
            float r=base,g=base,b=base;
            photo::linear(plan,r,g,b,0,0,true);
            float out=photo::encode(r);
            if(code==737){
                std::printf("wp %+.2f: grey %.2f -> %.2f\n",wp,255*photo::encode(base),255*out);
                assert(wp==0 ? r==base : (wp>0 ? r>base : r<base));
            }
            if(file) std::fwrite(&out,sizeof(out),1,file);
        }
        // Warm RGGB patch with the HONOR prior. All channels stay on the
        // linear part of the shoulder and inside the gamut knee.
        float r=825.f/4095*1.42321f, g=818.f/4095, b=216.f/4095*2.51388f;
        const float y=rawY(r,g,b);
        const float chroma=baseline::rawColorGain(r,g,b,y,0);
        r=y+(r-y)*chroma; g=y+(g-y)*chroma; b=y+(b-y)*chroma;
        photo::linear(plan,r,g,b,0,0,true);
        assert(r>g && g>b);
        for (float v : {r,g,b}) {
            float out=photo::encode(v);
            if(file) std::fwrite(&out,sizeof(out),1,file);
        }
    }
    if(file) std::fclose(file);
}
