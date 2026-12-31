#include "../../main/cpp/PhysicalLumaDenoise.h"
#include "../../main/cpp/FusionVarianceGrid.h"
#include <cassert>
#include <cstdio>

using namespace bncam;
using namespace bncam::physical;

static bool close(double a,double b){
    return std::abs(a-b)<=1e-6*std::max(1e-12,std::abs(b));
}

int main(){
    const Cfa variance{.001,.002,.003,.004};
    for(int pattern=0;pattern<4;pattern++){
        Kernels kernels(pattern,true);
        DemosaicMap d{1,1};
        d.add(variance,&kernels,Route::Malvar2004,.8);
        Maps m;
        m.build(d,&kernels,{1,0,0,0,1,0,0,0,1});
        auto& cell=m.tiles[0];
        assert(cell.chroma[3]*cell.chroma[3]<=cell.chroma[1]*cell.chroma[2]);
        // Direct impulse response of the entire three-point residual.
        for(int p=0;p<4;p++)for(int band=0;band<2;band++)for(int dir=0;dir<4;dir++){
            double expected=0;
            for(int y=-4;y<=4;y++)for(int x=-4;x<=4;x++){
                double response=0;
                for(int n=-1;n<=1;n++){
                    int u=n*(1+band)*dx[dir],v=n*(1+band)*dy[dir];
                    auto rgb=tap(pattern,p^(u&1)^((v&1)<<1),x-u,y-v,true);
                    for(int i=0;i<3;i++)response+=(n?-.5:1.)*Y[i]*rgb[i];
                }
                int ch=raw::canonicalPlaneAtMosaicSite(pattern,x+p%2,y+p/2);
                expected+=variance[ch]*response*response;
            }
            assert(close(cell.residual[p][band][dir],expected));
        }
        // A 2x2/4x4 box average is a sum of overlapping kernels.
        for(int level=0;level<2;level++){
            int side=2<<level;
            for(int axis:{0,2}){
                double expected=0;
                for(int y=-2;y<side+2;y++)for(int x=-2;x<side+2;x++){
                    double impulse=0;
                    for(int i=0;i<side;i++)for(int j=0;j<side;j++){
                        auto k=tap(pattern,(i&1)+2*(j&1),x-i,y-j,true);
                        impulse+=(k[axis]-k[1])/(side*side);
                    }
                    expected+=impulse*impulse*variance[raw::canonicalPlaneAtMosaicSite(pattern,x,y)];
                }
                assert(close(cell.box[2*level+axis/2],expected));
            }
        }
        auto luma=cell.luma;
        auto chroma=cell.chroma;
        m.build(d,&kernels,{2,0,0,0,1,0,0,0,1});
        assert(luma==cell.luma && chroma[2]==cell.chroma[2] && chroma[1]!=cell.chroma[1]);
        auto read=[](int x,int y){return luma::Pixel{.1f+.001f*(x%3),.2f+.002f*(y%4),.15f};};
        auto unity=[](int,int){return 1.f;};
        View view{&m,32,32};
        auto a=luma::filter(8,8,{.001f,.8f,true},read(8,8),read,unity,true,view);
        auto b=luma::filter(8,8,{.001f,.8f,true},{.5f,.5f,.5f},read,unity,true,view);
        assert(a.hfDelta==b.hfDelta&&a.midDelta==b.midDelta&&std::isfinite(a.hfDelta));
        DemosaicMap adaptive{1,1};
        adaptive.add(variance,nullptr,Route::AmazeInspired,.6,.5);
        m.build(adaptive,nullptr,{1,0,0,0,1,0,0,0,1});
        assert(close(cell.residual[0][0][0],1.5*cell.luma[0]));
    }
    chroma::Model cm{.001f,.002f,.003f,.0001f};
    cm.colorDomain=true;
    Maps independent;
    independent.peakRG=1.e-7f;
    independent.peakBG=1.e-4f;
    auto levels=cm.residualLevels(100,100,&independent);
    assert(levels.red==0&&levels.blue==3);
    assert(cm.residualLevels(45,65,&independent).blue==2);
    assert(cm.residualLevels(30,65,&independent).blue==0);
    FusionVarianceGrid grid;
    assert(!grid.temporal.available&&grid.encode().empty());
    FusionSample s;
    s.start(2,.001f);
    assert(close(s.variance(),.001)&&s.effective()==1);
    s.add(1,.004f,0,1,1,1,0);
    assert(close(s.variance(),.008/9)&&close(s.effective(),9./5));
    s.correlation=.5;
    assert(close(s.variance(),.012/9));
    grid.add(0,0,32,32,0,s,3);
    assert(grid.temporal.available&&grid.planes[0].rejected==2&&grid.encode().size()==6144);
    FusionSample motion;
    motion.start(1,.001f);motion.add(.5,.001f,.1,1,0,0,0);
    assert(!motion.trust);
    FusionSample bad=s;
    bad.delta=std::numeric_limits<float>::quiet_NaN();
    assert(grid.add(1,1,32,32,0,bad,3)==1&&grid.planes[3].count==0);
    DemosaicMap zero{1,1};
    zero.add({},nullptr,Route::AmazeInspired,.75);
    assert(zero.tiles[0].confidence>0&&zero.mean.at(0,0)==0);
    std::puts("Independent noise checks passed");
}
