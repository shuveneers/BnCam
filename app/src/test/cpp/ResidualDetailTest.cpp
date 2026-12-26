#include "PhysicalLumaDenoise.h"
#include "ResidualTransfer.h"
#include "vulkan/shaders/DisplayResidual.glsl"
#include <cassert>
#include <cstdio>
#include <random>
#include <vector>

using namespace bncam;
using chroma::Pixel;

int main(){
    constexpr int n=96;
    std::mt19937 rand(81221);
    std::normal_distribution<float> gaussian;
    auto shape=[](int,int){return 1.f;};
    for(int pattern=0;pattern<4;pattern++){
        std::vector<Pixel> image(n*n);
        std::vector<float> truth(n*n);
        constexpr float v=.000025f;
        for(int y=0;y<n;y++)for(int x=0;x<n;x++){
            int i=n*y+x;
            float a=pattern==0?.12f:pattern==1?.04f+.001f*x:
                    pattern==2?.09f+.012f*std::sin(.85f*x):x>y?.24f:.04f;
            truth[i]=a;
            float sample=std::sqrt(.0001f*a+.000013f)*gaussian(rand);
            image[i]=chroma::rgb({a+sample,.02f+.007f*gaussian(rand),.04f+.007f*gaussian(rand)});
        }
        auto read=[&](int x,int y){return image[n*std::clamp(y,0,n-1)+std::clamp(x,0,n-1)];};
        double noise=0,after=0,chromatic=0,corrected=0,texture=0,projected=0;
        for(int y=4;y<n-4;y++)for(int x=4;x<n-4;x++){
            Pixel src=read(x,y);
            auto model=chroma::Model{v,2*v,2*v,.4f*v};
            model.adaptiveSpatialNoise=true;
            auto col=chroma::filter(x,y,model,read,shape).pixel;
            auto lum=luma::filter(x,y,{v,.9f,true},src,read,shape);
            auto full=luma::filter(x,y,{v,.9f,true},col,read,shape);
            assert(chroma::filter(x,y,{},read,shape).pixel==src);
            assert(luma::filter(x,y,{},col,read,shape).pixel==col);
            assert(lum.hf==full.hf && lum.mid==full.mid);
            auto p=chroma::opponent(src),q=chroma::opponent(col),f=chroma::opponent(full.pixel);
            assert(chroma::finite(f) && std::abs(q[0]-p[0])<2.e-7f);
            for(int c=1;c<=2;c++){
                assert(std::abs(f[c]-q[c])<2.e-7f);
                chromatic+=display::displaySquare(p[c]-.02f*c);
                corrected+=display::displaySquare(f[c]-.02f*c);
            }
            float t=truth[y*n+x];
            noise+=display::displaySquare(p[0]-t);
            after+=display::displaySquare(f[0]-t);
            texture+=(t-.09f)*(t-.09f);
            projected+=(f[0]-.09f)*(t-.09f);
        }
        std::printf("pattern %d Y RMS %.5f chroma RMS %.5f contrast %.5f\n",pattern,
                    std::sqrt(after/noise),std::sqrt(corrected/chromatic),projected/texture);
        assert(after<noise && corrected<chromatic);
        if(pattern>=2)assert(std::abs(projected/texture-1.)<.05);
    }
    for(int c=0;c<3;c++)for(int band=0;band<4;band++){
        assert(residual::bandPowerRatio(band,c,0,0)==1.);
        assert(residual::bandPowerRatio(band,c,.8,1)==1.);
        assert(residual::bandPowerRatio(band,c,.8,.1)>0.);
        assert(residual::bandPowerRatio(band,c,.8,.1)<1.);
    }
    assert(residual::bandPowerRatio(4,0,1,0)==1.);
    display::Transfer transfer;
    for(int i=0;i<64;i++)transfer.add(.02f,.000025);
    auto off=transfer.finish(.000025,1,1,.9f,false);
    auto on=transfer.finish(.000025,1,1,.9f,true);
    assert(display::displaySample(off,.02f,32)==0);
    float gain=display::displaySample(on,.02f,32);
    assert(gain>0 && gain<=.24f);
    assert(display::displayCorrection(.02f,.02f,.02f,.02f,.02f,.005f,gain)==0);
    assert(display::displayCorrection(.02f,.018f,.022f,.02f,.02f,.005f,0)==0);
    assert(display::displayCorrection(.02f,.02f,.02f,.02f,.02f,0,gain)==0);
    assert(display::displayCorrection(.021f,.02f,.02f,.02f,.02f,.005f,gain)<0);
    assert(display::bandConfidence(.5f,.0001f,0)==0);
    assert(display::bandConfidence(.00001f,.0001f,.01f)==0);
    assert(display::bandConfidence(.01f,.0001f,.01f)>.9f);
    assert(residual::octaveRemoval(0,1,0,2)==0);
    assert(residual::eigenRemoval(16)==0);
    assert(residual::eigenRemoval(15.999f)<1.e-6f);
}
