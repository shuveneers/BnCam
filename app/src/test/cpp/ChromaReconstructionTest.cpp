#include "PhysicalLumaDenoise.h"
#include "PhysicalNoisePropagation.h"
#include <fstream>
#include "PhysicalResidualNoise.h"
#include "vulkan/shaders/ResidualChroma.glsl"
#include <cassert>
#include <cstdio>
#include <random>
using namespace bncam;
using namespace bncam::physical;

// Optional output for test_chroma_reconstruction.py. Reuse the production
// covariance builder including pair correlations and off-diagonal terms.
int main(int argc,char** argv){
    FILE* file=argc>1?std::fopen(argv[1],"wb"):nullptr;
    assert(argc==1||file);
    auto emit=[&](const void* p,size_t bytes){
        if(file){size_t written=std::fwrite(p,1,bytes,file);assert(written==bytes);}
    };
    constexpr float wb[]={1.34f,1.f,2.1f};
    std::array<float,9> a{1.3f,-.25f,-.05f,-.07f,1.14f,-.07f,.01f,-.3f,1.29f};
    for(int k=0;k<9;k++)a[k]*=wb[k%3];
    // When given the mode 4 samples, reconstruct the actual aggregate
    // missing-site covariance for this stationary field.
    ReconstructionField measured;
    if(argc==3){
        std::ifstream input(argv[2],std::ios::binary|std::ios::ate);
        assert(input&&input.tellg()>0&&size_t(input.tellg())%32==0);
        std::vector<float> samples(size_t(input.tellg())/sizeof(float));
        input.seekg(0);
        input.read(reinterpret_cast<char*>(samples.data()),samples.size()*sizeof(float));
        measured.collect(samples);
        assert(input&&measured.mean.count>0);
    }
    for(int i=0;i<4;i++){
        auto kernel=i<2?fixedKernels(0,i==1):nullptr;
        DemosaicMap d{1,1};
        d.add({.00015/wb[0]+.000016,.000166,.000166,.00015/wb[2]+.000016},
              kernel,i==0?Route::Bilinear:i==1?Route::Malvar2004:Route::AmazeInspired,.9,i==3?.5:-1.);
        if(measured.mean.count){
            kernel=nullptr;
            auto& t=d.tiles[0];
            t.fixed=false;
            t.rgb=protectedCovariance(t.input[0],.5*(t.input[1]+t.input[2]),t.input[3],measured.mean);
        }
        Maps maps;
        maps.build(d,kernel,a);
        auto tile=maps.tiles.front();
        tile.spatial={.45f,.45f,.45f,kernel?1.f:0.f};
        auto old=tile;
        for(int l=0;l<3;l++){
            int side=4<<l;
            for(auto v:{tile.low[l],tile.band[l]}){
                assert(v[1]>0&&v[2]>0&&v[1]*v[2]>=v[3]*v[3]);
            }
            if(!kernel){
                const auto& v=d.tiles[0].input;
                const double expected=(4*v[0]*Y[0]*Y[0]+(v[1]+v[2])*Y[1]*Y[1]
                                      +4*v[3]*Y[2]*Y[2])/(side*side);
                assert(std::abs(tile.low[l][0]-expected)<1e-6*expected);
                assert(std::abs(tile.band[l][0]-expected*(1.-18./64+100./1024))<1e-6*expected);
            }
            if(!kernel)for(int c=0;c<4;c++){
                old.low[l][c]=(c==0?tile.luma[0]:tile.chroma[c])/(side*side);
                old.band[l][c]=old.low[l][c]*(1.f-18.f/64+100.f/1024);
                if(c!=3)assert(tile.low[l][c]>old.low[l][c]);
            }
        }
        emit(&old,sizeof(old));emit(&tile,sizeof(tile));
        if(measured.mean.count){std::fclose(file);return 0;}
    }
    assert(residual::surfaceSupport(0,21,0,0,1,0)>.99f);
    assert(residual::surfaceSupport(0,80,0,0,1,0)==0.f);
    assert(residual::surfaceSupport(0,50,50,0,1,0)==0.f);
    assert(residual::surfaceSupport(0,21,0,0,1,1)==0.f);
    // Substantial blue WB and a nontrivial CCM must not colour luma noise.
    const auto prior=spectra2::makeState("CFA","TEST","OK",.522,
            spectra2::diagonalCovariance(.0003,.0001,.0002));
    const auto domain=chroma::inColorDomain(chroma::fromNoiseState(prior,true),prior,a,1.f);
    assert(domain.colorDomain);
    auto project=[&](chroma::Pixel p){return chroma::opponent(chroma::transformPixel(a,p));};
    const chroma::Pixel raw{.16f,.12f,.09f},filtered{.14f,.10f,.07f};
    const auto p=project(raw),before=project({.15f,.11f,.08f});
    const auto q=project(chroma::compose(domain,raw,filtered,{.01f,.004f,-.003f}));
    assert(std::abs(p[2]-before[2])>.005f);
    assert(std::abs(q[0]-before[0])<1e-6f);
    assert(std::abs(q[1]-p[1]-.004f)<1e-6f&&std::abs(q[2]-p[2]+.003f)<1e-6f);
    auto jac=chroma::lumaJacobian(domain,.6);
    auto propagated=spectra2::propagateLinear(prior,jac,"TEST","Y_ONLY");
    std::array<double,9> matrix{};
    std::copy(a.begin(),a.end(),matrix.begin());
    auto beforeCov=spectra2::multiply(matrix,prior.covariance);
    auto afterCov=spectra2::multiply(matrix,propagated.covariance);
    for(Vec axis:{Vec{1,-1,0},Vec{0,-1,1}})
        assert(std::abs(physical::project(beforeCov,axis,axis)-physical::project(afterCov,axis,axis))<1e-9);
    assert(residual::localChromaTrust(.522f,1.f,24.f,24.f)>.8f);
    assert(residual::localChromaTrust(.522f,4.f,24.f,24.f)==.522f);
    assert(residual::localChromaTrust(.522f,1.f,4.f,4.f)==.522f);
    assert(residual::localChromaTrust(0.f,1.f,24.f,24.f)==0.f);
    constexpr int w=259,h=197;
    DemosaicMap d{1,1};
    auto kernel=fixedKernels(0,false);
    d.add({.00036,.00016,.00016,.00081},kernel,Route::Bilinear,.9);
    Maps maps;
    maps.build(d,kernel,{1,0,0,0,1,0,0,0,1});
    auto& t=maps.tiles.front();
    t.spatial={.45f,.45f,.45f,1.f};
    chroma::Model model{t.chroma[0],t.chroma[1],t.chroma[2],t.chroma[3]};
    model.adaptiveSpatialNoise=model.protectCoherentDetail=true;
    assert(model.residualLevels(w,h,&maps).dispatches()==3);
    std::mt19937 rng(515);
    std::normal_distribution<float> z;
    std::vector<chroma::Pixel> src(w*h),out(w*h);
    auto read=[&](int x,int y){return src[std::clamp(y,0,h-1)*w+std::clamp(x,0,w-1)];};
    auto shape=[](int,int){return 1.f;};
    View view{&maps,w,h};
    for(int j=0;j<w*h;j++)src[j]=chroma::rgb({.15f+.003f*z(rng),
        .014f*z(rng)+(j%w>=127?.08f:0.f),.018f*z(rng)});
    Pyramid py{w,h,view,false,true,[&](int x,int y){return chroma::opponent(read(x,y));},{}};
    py.build();
    double input=0,output=0;
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        auto c=chroma::filter(x,y,model,read,shape,x>=2&&y>=2&&x<w-2&&y<h-2,view);
        auto p=py.source(x,y),fine=chroma::opponent(c.pixel);
        for(int j=0;j<3;j++)fine[j]-=p[j];
        float guard;
        auto noise=t.chroma;
        noise[0]=t.luma[(x&1)+2*(y&1)];
        auto lift=py.liftBand(x,y,p,noise,guard,fine,{0.f,c.redGain,c.blueGain});
        auto delta=chroma::rgb({0.f,lift[1],lift[2]});
        auto& dst=out[y*w+x];
        for(int j=0;j<3;j++)dst[j]=c.pixel[j]+delta[j];
        auto q=chroma::opponent(dst);
        assert(chroma::finite(q)&&std::abs(q[0]-p[0])<1e-6f);
        float target=x>=127?.08f:0.f;
        input+=std::pow(p[1]-target,2)+p[2]*p[2];
        output+=std::pow(q[1]-target,2)+q[2]*q[2];
    }
    assert(output<.4*input);
    emit(&t,sizeof(t));
    for(auto& image:{&src,&out})emit(image->data(),image->size()*sizeof(chroma::Pixel));
    if(file)std::fclose(file);
}
