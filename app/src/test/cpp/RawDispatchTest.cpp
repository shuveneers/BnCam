#include "vulkan/RawDispatch.h"
#include "FusionVarianceGrid.h"
#include <cassert>
#include <vector>
using namespace bncam::vulkan::dispatch;

int main(){
    Limits d{65535,65535,1,256,256,1,256,16384,134217728,128,16,4096,256,"synthetic"};
    for(auto shape:{std::pair{1920u,1080u},{4000u,3000u},{4096u,3072u},{4080u,3072u},
                    {8192u,6144u},{131u,99u},{17u,18u},{32u,17u},{1u,1u}}){
        auto [w,h]=shape;
        Wide words=divUp(Wide(w)*h,2);
        for(auto g:{d.plane(U(divUp(w,2)),h),d.linear(words,256)}){
            assert(g && g.x<=d.x && g.y<=d.y && Wide(g.x)*g.y*256>=words);
            if(w==8192)continue;
            std::vector<char> seen(words,0);
            for(U y=0;y<g.y*16;y++)for(U x=0;x<g.x*16;x++){
                U word=x+y*g.x*16;
                if(word<words)assert(!seen[word]++);
            }
            assert(seen.front() && seen.back() && std::count(seen.begin(),seen.end(),1)==words);
        }
    }
    auto large=d.linear(8192*6144/2,256);
    assert(large.x==49152 && large.y==2);
    assert(!d.fits(Wide(8192)*6144*4) && !d.linear(UINT64_MAX,256));
    assert(!d.plane(UINT32_MAX,UINT32_MAX)&&!d.plane(0,512));
    assert(!d.local(512,1)&&!d.local(16,16,16385)&&!d.local(16,16,0,129));
    d.x=7;d.y=3;
    assert(d.linear(21*256,256)&&!d.linear(21*256+1,256));
    d.x=2000000;assert(d.linear(8192*6144/2,256).y==1);
    d.invocations=128;assert(!d.plane(128,128)&&!d.linear(1,256));
    struct Completion {
        bool success=false,submissionMayRemainInFlight=false;
        U width=2,height=2;
        std::vector<unsigned short> outputRaw16{1,2,3,4};
        bool residentOutputProduced=false;
        Wide residentOutputGeneration=0;
    } r;
    assert(!publishable(r,2,2,10)); // allocation, validation or submission failed
    r.success=true;r.residentOutputProduced=true;r.residentOutputGeneration=10;
    assert(publishable(r,2,2,10));
    assert(!publishable(r,2,2,11)&&!publishable(r,1,4,10));
    r.submissionMayRemainInFlight=true;
    assert(!publishable(r,2,2,10));
    r.submissionMayRemainInFlight=false;r.outputRaw16.pop_back();
    assert(!publishable(r,2,2,10));
    bncam::FusionVarianceGrid g;
    bncam::FusionSample a;a.start(1,.01f);
    g.add(0,0,33,32,0,a,1);
    a.add(.25f,.04f,0,1,1,1,.5f);
    g.add(32,0,33,32,0,a,1);
    assert(g.spatial().find("rawFusionContributionCoverage=0.030303")!=std::string::npos);
    assert(g.spatial().find("rawPhysicalVarianceScale=unavailable")!=std::string::npos);
    assert(std::abs(a.variance()-(.01+.0025+.005)/1.5625)<1.e-7);
    auto j=a;j.jpegModel=.01f;j.jpegFactor=.5f;
    assert(std::abs(j.forJpeg().effective()-1.125*1.125/(1+.125*.125))<1.e-6);
    a.squared=.01f;g.add(0,0,33,32,0,a,1);
    assert(g.distribution.size()==2);
}
