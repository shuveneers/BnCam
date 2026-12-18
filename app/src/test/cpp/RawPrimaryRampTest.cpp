#include "SoftHighlightTone.h"
#include <cassert>
#include <cstdio>
#include <set>
using bncam::highlight::Rgb;
using namespace bncam::tone;

int main() {
    for(float reserve : {0.f,.5f,1.f}) for(int channel : {0,1,2}) {
        float previous=-1.f;
        std::set<int> levels;
        for(int raw=0;raw<=1023;++raw) {
            // Fixed WB/exposure product of 2.4 for a synthetic dominant primary.
            float p=raw*(2.4f/1023.f);
            Rgb input{.15f*p,.18f*p,.12f*p};
            input[channel]=p;
            Rgb c=softHighlightGamut(softHighlightTone(input,reserve));
            assert(bncam::highlight::finiteRgb(c));
            assert(c[channel]>=previous && c[channel]<=1.f);
            previous=c[channel];
            if(raw>=575 && raw<=829) {
                int code=int(std::lround(255.f*(1.055f*std::pow(c[channel],1.f/2.4f)-.055f)));
                levels.insert(code);
            }
        }
        std::printf("reserve=%.1f channel=%d levels=%zu range=%d..%d\n",
            reserve,channel,levels.size(),*levels.begin(),*levels.rbegin());
        assert(levels.size()>=4);
    }
}
