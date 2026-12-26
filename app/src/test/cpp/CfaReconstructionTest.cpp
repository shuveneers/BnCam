#include "../../main/cpp/CfaReconstruction.h"
#include "../../main/cpp/PhysicalNoisePropagation.h"
#include <cassert>
#include <iostream>

using namespace bncam;

// Check the shared GLSL/C++ production arithmetic independently of OpenCV.
int main() {
    using namespace cfa;
    constexpr float v = .003f*.003f;
    double before = 0, after = 0;
    for (int pattern=0; pattern<4; ++pattern) {
        for (int edge=0; edge<4; ++edge) {
            auto channel = [=](int x,int y) {
                constexpr int colors[] = {0,1,1,2};
                return colors[((x&1)+2*(y&1))^pattern];
            };
            auto raw = [&](int x,int y) {
                int k = channel(x,y);
                bool bright = (edge==0 ? x : edge==1 ? y : edge==2 ? x+y : x-y) >= 0;
                if (k==1) return .1f;
                if (edge==1) return k==2 && bright ? .95f : .1f;
                if (edge==2) return k==0 && bright ? 1.35f : .1f;
                return k==0 ? (bright ? .78f : .05f) : (bright ? .9f : .35f);
            };
            for (int y=-6;y<=6;y++) for (int x=-6;x<=6;x++) {
                if (channel(x,y)==1) continue;
                CfaPatch p{raw(x,y),raw(x-1,y),raw(x+1,y),raw(x,y-1),raw(x,y+1),
                    raw(x-2,y),raw(x+2,y),raw(x,y-2),raw(x,y+2),
                    raw(x-1,y-1),raw(x+1,y-1),raw(x-1,y+1),raw(x+1,y+1)};
                float m = .5f*p.c+.25f*(p.l+p.r+p.u+p.d)-.125f*(p.ll+p.rr+p.uu+p.dd);
                auto out = cfaResolve(p,0,m,.1f,1,0,v,0,v);
                before += std::abs(m-.1f);
                after += std::abs(out.value-.1f);
                auto hybrid = cfaResolve(p,0,m,.1f,.8f,.2f,v,0,v);
                assert(std::abs(hybrid.value-.1f)<.001f);
                if (std::abs(m-.1f)>.04f) assert(hybrid.malvar==0);
            }
        }
    }
    assert(before>1 && after<.01*before);
    // Opposite excursions, both candidates unsupported. Signed headroom is legal.
    for (float level : {-.02f,.1f,1.35f}) {
        CfaPatch p{.8f,level,level,level,level,.1f,.1f,.1f,.1f,level,level,level,level};
        for (int kind=0;kind<4;kind++) {
            auto out = cfaResolve(p,kind,level-.12f,level+.14f,.5f,.5f,v,0,v);
            assert(std::abs(out.value-level)<1.e-6f);
        }
    }
    // A narrow stroke supported on its crest, and a real two-pixel texture.
    CfaPatch stroke{.9f,.05f,.05f,.9f,.9f,.05f,.05f,.9f,.9f,.05f,.05f,.05f,.05f};
    assert(cfaResolve(stroke,1,.35f,.9f,0,1,v,0,v).value>.89f);
    CfaPatch stripes{.75f,.25f,.75f,.75f,.75f,.25f,.25f,.75f,.75f,.25f,.75f,.25f,.75f};
    assert(cfaResolve(stripes,0,.75f,.75f,.5f,.5f,v,0,v).value>.74f);
    CfaPatch noisy{.102f,.101f,.099f,.1f,.1f,.1f,.1f,.1f,.1f,.1f,.1f,.1f,.1f};
    assert(cfaResolve(noisy,0,.101f,.1f,1,0,v,0,v).value<.1005f);

    physical::ReconstructionField field;
    field.collect({0,0,0,0,191.f+float(31u|(8u<<10))/32768.f,1,0,0});
    assert(field.tiles[191].count==1 && field.mean.malvar==1);
    auto fixed = physical::protectedCovariance(1,1,1,field.mean);
    auto base = physical::protectedCovariance(1,1,1,{0,0,.375,1});
    auto half = physical::protectedCovariance(1,1,1,{.5,0,.375,1});
    assert(fixed.at(1,1)==.78125 && base.at(1,1)==.625);
    assert(half.at(1,1)==.625+.25*.15625 && half.at(0,1)>0);
    field.collect({0,0,0,0,2.f+float(7u<<10)/32768.f,1,0,0});
    auto input = spectra2::makeState("RAW","S/O","VALID",.9,spectra2::diagonalCovariance(1,1,1));
    auto local = physical::propagateProtected(input,input,field);
    assert(std::abs(local.covariance.at(1,1)-.5*(fixed.at(1,1)+base.at(1,1)))<1.e-6);
    std::cout << "Green absolute error sum " << before << " -> " << after << '\n';
}
