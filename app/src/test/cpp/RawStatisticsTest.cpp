#include "../../main/cpp/FusionVarianceGrid.h"
#include <cassert>
#include <cstdio>
#include <set>
#include <limits>
using namespace bncam;
static void check(double a,double b){
    assert(std::isfinite(a)&&std::abs(a-b)<2e-6);
}
int main(){
    for(auto shape: {std::pair{4000u,3000u},{4096u,3072u},{4080u,3060u},{8192u,6144u},{131u,99u},{65u,65u}}){
        auto [w,h]=shape;
        for(unsigned stride:{1u,15u,16u,32u,64u}){
            if(w>200&&stride==1)continue;
            unsigned cols=((w-9)/stride+1)&~1u,rows=((h-9)/stride+1)&~1u;
            if(!cols||!rows)continue;
            unsigned counts[4]{};
            for(unsigned j=0;j<rows;j++)for(unsigned i=0;i<cols;i++){
                unsigned hash=statistics::spatialHash(i/2,j/2);
                unsigned x=statistics::sceneAxis(i,cols,w,hash);
                unsigned y=statistics::sceneAxis(j,rows,h,hash>>16);
                assert(x>=4&&y>=4&&x+4<w&&y+4<h);
                counts[x%2+2*(y%2)]++;
            }
            for(unsigned n:counts)assert(n==rows*cols/4);
        }
        unsigned cols=(w+31)/32,rows=(h+31)/32;
        unsigned counts[4]{};
        std::set<unsigned> indices;
        for(unsigned j=0;j<rows;j++)for(unsigned i=0;i<cols;i++){
            unsigned x=fusionCoord(i,w),y=fusionCoord(j,h);
            assert(x<w&&y<h&&x/32==i&&y/32==j);
            unsigned k=y/32*cols+x/32;
            assert(indices.insert(k).second&&5*k+4<5*cols*rows);
            counts[x%2+2*(y%2)]++;
            for(unsigned cfa=0;cfa<4;cfa++)for(unsigned phase=0;phase<4;phase++)
                assert(raw::canonicalPlaneAtMosaicSite(cfa^phase,x,y)==(cfa^phase^(x%2+2*(y%2))));
        }
        printf("%ux%u %u %u %u %u\n",w,h,counts[0],counts[1],counts[2],counts[3]);
    }
    for(int n:{1,2,4,8}){
        FusionSample s;s.start(1,.01);
        for(int i=1;i<n;i++)s.add(1,.01,0,1,1,1,0);
        check(s.effective(),n);check(s.variance(),.01/n);
        s.add(0,100,0,1,1,1,0);
        check(s.variance(),.01/n);
    }
    FusionSample t;t.start(1,.01);
    t.add(.5,.04,.05,1,1,1,.4);
    check(t.effective(),1.8);
    check(t.variance(),(.01+.25*.04+2*.4*.5*.02)/2.25);
    t.jpegFactor=0;t.jpegModel=.01;
    check(t.forJpeg().variance(),.01);
    FusionVarianceGrid g;
    // Dense reference for spatially varying support, channel-disjoint rejection.
    double dense[4]{};
    for(unsigned y=0;y<768;y++)for(unsigned x=0;x<1024;x++){
        unsigned ch=x%2+2*(y%2);
        FusionSample a;a.start(1,.01);
        int n=x<512?1:1+ch;
        for(int i=1;i<n;i++)a.add(1,.01,0,1,1,1,0);
        dense[ch]+=1./n;
        if(x==fusionCoord(x/32,1024)&&y==fusionCoord(y/32,768))g.add(x,y,1024,768,0,a,3);
    }
    for(int ch=0;ch<4;ch++){
        auto& m=g.byChannel[ch];
        check(m.variance/m.model,dense[ch]/(1024*768/4));
        check(double(m.anchorOnly)/m.count,ch==0?1:.5);
    }
    assert(g.encode().size()==6144);
    FusionVarianceGrid empty;
    t.weight=std::numeric_limits<float>::quiet_NaN();
    empty.add(0,0,32,32,0,t,1);
    assert(empty.encode().empty());
    puts("PASS");
}
