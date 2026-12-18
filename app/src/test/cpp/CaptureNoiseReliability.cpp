#include "../../main/cpp/CaptureNoiseRefinement.h"
#include <cassert>
#include <random>
using namespace bncam::raw;

int main() {
    std::mt19937 gen(456);
    std::normal_distribution<double> normal;
    auto fit=refine(1536,1152,0,0,.0001,.00001,1e-8,1.,[&](int x,int){
        double signal=x<768?.035:.48;
        return signal+normal(gen)*std::sqrt(.00015*signal+.000008);
    });
    assert(fit.confidence>.30 && fit.shot>fit.read && fit.shot>1);
    auto dark=refine(1536,1152,0,0,.0001,.00001,1e-8,1.,[](int,int){return .0001;});
    assert(dark.accepted==0 && dark.confidence==0);
    RecentRefinement cache;
    cache.resolve(0,fit,"A",1,false);
    auto other=dark;
    other.body=fit.body;
    cache.resolve(1,other,"A",2,false);
    assert(other.confidence==0);
    auto match=other;
    cache.resolve(0,match,"A",1000000001,false);
    assert(match.confidence>0 && match.confidence<fit.confidence);
    cache.resolve(0,other,"B",1100000001,false);
    assert(other.confidence==0 && other.shot==1);
    cache.resolve(0,other,"B",1200000001,true);
    assert(std::string(other.source)=="calibrated");
}
