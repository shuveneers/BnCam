#include "PhysicalLumaDenoise.h"
#include <cassert>
#include <cmath>

using namespace bncam;
int main() {
    // The production path reads immutable demosaiced Y but applies its
    // correction to the output of the separate chroma owner.
    auto read=[](int x,int y) {
        float v = x==0 && y==0 ? .105f : .100f;
        return chroma::Pixel{v,v,v};
    };
    auto shape=[](int,int){return 1.f;};
    auto n=spectra2::makeState("RAW","S/O","VALID",1,
        spectra2::diagonalCovariance(.00018,.00025,.00039));
    assert(!luma::fromNoiseState(n,false).valid());
    assert(!chroma::fromNoiseState(n,false).valid());
    auto lm=luma::fromNoiseState(n,true);
    assert(lm.valid() && chroma::fromNoiseState(n,true).valid());
    const auto orig=read(0,0);
    chroma::Pixel colour{.14f,.10f,.07f};
    const auto a=luma::filter(0,0,lm,orig,read,shape);
    const auto b=luma::filter(0,0,lm,colour,read,shape);
    assert(a.hf==b.hf && a.mid==b.mid && a.pressure==b.pressure);
    assert(std::abs(a.pixel[0]-orig[0])>1.e-6f);
    for(int k=0;k<3;k++)
        assert(std::abs((b.pixel[k]-colour[k])-(a.pixel[0]-orig[0]))<1.e-7f);
    auto low=luma::filter(0,0,{3.3e-6f,1},orig,read,shape);
    assert(a.pressure>low.pressure);
    n.confidence=0;
    assert(!chroma::fromNoiseState(n,true).valid());
    assert(luma::filter(0,0,luma::fromNoiseState(n,true),colour,read,shape).pixel==colour);
}
