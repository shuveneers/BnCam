#include "../../main/cpp/PhysicalLumaDenoise.h"
#include "../../main/cpp/PhysicalResidualNoise.h"
#include "../../main/cpp/FusionVarianceGrid.h"
#include "../../main/cpp/vulkan/shaders/ResidualChroma.glsl"
#include <cassert>
#include <cstdio>
#include <random>
using namespace bncam;
using namespace bncam::physical;

int main(){
    constexpr int w=193,h=163;
    auto kernels=fixedKernels(0,true);
    // The compact observer starts at (2,2). Parity stays fixed with
    // even strides and alternates for odd strides.
    Cfa variance{.001,.002,.003,.004};
    auto even=kernels->expectedHighPass(variance,8);
    auto odd=kernels->expectedHighPass(variance,7);
    assert(even.values==kernels->highPass[0].apply(variance).values);
    assert(project(odd,Y,Y)>0&&odd.values!=even.values);
    DemosaicMap d{1,1};
    d.add({.0001,.0001,.0001,.0001},kernels,Route::Malvar2004,.95);
    Maps maps;
    maps.build(d,kernels,{1,0,0,0,1,0,0,0,1});
    auto& t=maps.tiles.front();
    t.spatial={1,1,1,1};
    for(int i=0;i<3;i++){
        for(int c=0;c<3;c++){
            assert(t.band[i][c]>0&&t.low[i][c]>0);
            if(i)assert(t.low[i][c]<t.low[i-1][c]);
        }
        assert(t.band[i][3]*t.band[i][3]<=t.band[i][1]*t.band[i][2]);
    }
    std::vector<Pyramid::vec3> image(w*h);
    std::mt19937 rng(11);
    std::normal_distribution<float> gaussian;
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        auto& p=image[y*w+x];
        p={.12f+.004f*gaussian(rng),.006f*gaussian(rng),.008f*gaussian(rng)};
        if(x>2*w/3)p[1]+=.22f;
    }
    auto read=[&](int x,int y){return image[y*w+x];};
    View view{&maps,w,h};
    Pyramid both{w,h,view,true,true,read,{}},lumaOnly{w,h,view,true,false,read,{}},
        chromaOnly{w,h,view,false,true,read,{}},off{w,h,view,false,false,read,{}};
    both.build();lumaOnly.build();chromaOnly.build();off.build();
    double before[3]{},after[3]{};
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        auto p=read(x,y);
        auto v=t.chroma;v[0]=t.luma[(x&1)+2*(y&1)];
        float bothGuard,lumaGuard,otherGuard,offGuard;
        auto a=both.liftBand(x,y,p,v,bothGuard),b=lumaOnly.liftBand(x,y,p,v,lumaGuard),
             c=chromaOnly.liftBand(x,y,p,v,otherGuard),z=off.liftBand(x,y,p,v,offGuard);
        assert(bothGuard==lumaGuard&&otherGuard==0&&offGuard==0);
        assert(a[0]==b[0]&&c[0]==0&&b[1]==0&&b[2]==0&&a[1]==c[1]&&a[2]==c[2]);
        for(int k=0;k<3;k++){
            assert(z[k]==0&&std::isfinite(a[k]));
            double delta=p[k]-(k==0?.12:k==1&&x>2*w/3?.22:0);
            before[k]+=delta*delta;after[k]+=(delta+a[k])*(delta+a[k]);
        }
        if(x==2*w/3||x==2*w/3+1)assert(std::abs(a[1])<.01);
    }
    for(int c=0;c<3;c++)assert(after[c]<before[c]);
    std::array<double,12> gains{};
    for(auto amp:residualNoise(maps,gains).amplitude)assert(amp==1.);
    gains[0]=.5;gains[4]=.4;
    auto r=residualNoise(maps,gains);
    assert(r.amplitude[0]<1&&r.amplitude[1]<1&&r.amplitude[2]==1);
    for(auto band:r.remaining)assert(band[3]*band[3]<=band[1]*band[2]+1e-20);
    assert(residualNoise(Maps{},gains).amplitude[0]==1.);
    FusionSample s;
    s.start(1,.001f);s.add(1,.001f,.1f,1,.1f,.2f,0);
    assert(!s.trust&&s.effective()==2);
    s.jpegModel=.001f;s.jpegFactor=.25f;
    auto jpeg=s.forJpeg();
    assert(std::abs(jpeg.variance()-.001*1.0625/1.5625)<1e-9);
    assert(jpeg.effective()<2&&s.effective()==2);
    s.jpegFactor=0;
    assert(s.forJpeg().effective()==1&&s.forJpeg().variance()==s.anchorVariance);
    std::puts("Multiscale tests passed");
}
