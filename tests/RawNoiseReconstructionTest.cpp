#include "CaptureNoiseRefinement.h"
#include "PhysicalLumaDenoise.h"
#include <random>
#include <cstdio>
#ifdef REFERENCE
#include "reference.inc"
#endif
using namespace bncam;
constexpr int N=192;
static float data[N][N],white[N][N];
int main(){
    std::mt19937 gen(37);
    std::normal_distribution<float> gaussian;
    auto shape=[](int,int){return 1.f;};
    auto pixel=[](int x,int y){
        float v=data[y][x];
        return chroma::Pixel{v,v,v};
    };
    bool pass=true;
    for(auto& row:white)for(float& v:row)v=gaussian(gen);
    for(int test=0;test<10;test++){
        float mean=test==4?.024f:.18f;
        float sigma=test>=5?.001f:.01f;
        for(int y=0;y<N;y++)for(int x=0;x<N;x++){
            float z=white[y][x];
            if(test==1)z*=1.2f;
            if(test==2)z=(z+.6f*(white[y][(x+1)%N]+white[(y+1)%N][x]))/sqrtf(1.72f);
            float d=sigma*z;
            if(test==3)d=0;
            if(test==5)d=.008f*sinf(1.7f*x);
            if(test==6)d=x==90?.06f:0;
            if(test==7)d=x>y*.7f?.2f:0;
            if(test==8)d=.012f*sinf(2.f*x)*cosf(1.6f*y);
            if(test==9)d=.002f*sinf(1.7f*x);
            data[y][x]=mean+d;
        }
        double ss=0,after=0,dc=0,projection=0,structure=0,old=0,oldStructure=0;
        int n=0;
        for(int y=5;y<N-5;y++)for(int x=5;x<N-5;x++){
            auto p=luma::filter(x,y,{sigma*sigma,.522f,true},pixel(x,y),pixel,shape);
            double a=data[y][x]-mean,b=p.pixel[0]-mean;
            pass &= std::isfinite(b);
            ss+=a*a; after+=b*b; projection+=a*b; dc+=b-a; structure+=p.structure; n++;
#ifdef REFERENCE
            auto q=reference::filter(x,y,{sigma*sigma,.522f,true},pixel(x,y),pixel,shape);
            old+=std::pow(q.pixel[0]-mean,2); oldStructure+=q.structure;
#endif
        }
        printf("%d rms %.7f old %.7f new %.7f structure %.4f -> %.4f DC %.8f modulation %.5f\n",
            test,sqrt(ss/n),sqrt(old/n),sqrt(after/n),oldStructure/n,structure/n,dc/n,ss?projection/ss:1);
        if(test<3||test==4)pass &= after<ss && structure/n<.28 && std::abs(dc/n)<.0001;
        if(test==3)pass &= after==0;
        if(test>=5&&test<=8)pass &= projection>.98*ss;
    }
    for(int test=0;test<4;test++){
        auto r=raw::refine(1024,768,1,0,.0001,.00001,1./(12*959*959),.52,[&](int x,int y){
            double signal=test==3?(x<512?.035:.60):.05+.035*(x/64);
            if(test==2)return .2+.1*((x/2+y/2)%2);
            return signal+(test?1.2:1.)*(std::poisson_distribution<int>(signal*10000)(gen)*.0001-signal+
                sqrt(.00001)*gaussian(gen));
        });
        printf("raw %s n=%d shot %.4f read %.4f trust %.4f\n",r.status,r.accepted,r.shot,r.read,r.confidence);
        if(test==1)pass &= r.shot>1 && r.read>1;
        if(test==2)pass &= r.confidence==0;
        if(test==3)pass &= std::string(r.status)=="shot_read" && r.shot>1 && r.read>1;
    }
    chroma::Model model{.0001f,.0002f,.001f,.00005f};
    model.colorDomain=true;
    model.transform[8]=2.66f; model.inverse[8]=1/2.66f;
    model.protectCoherentDetail=true;
    for(int edge=0;edge<2;edge++){
        double in=0,out=0,maxY=0;
        auto rgb=[&](int x,int y){return chroma::Pixel{.18f,.18f,
                (edge?(x<N/2?.03f:.83f):.18f+.03f*white[y][x])/2.66f};};
        for(int y=3;y<N-3;y++)for(int x=3;x<N-3;x++){
            auto a=chroma::opponent(chroma::transformPixel(model.transform,rgb(x,y)));
            auto b=chroma::opponent(chroma::transformPixel(model.transform,chroma::filter(x,y,model,rgb,shape).pixel));
            in+=a[2]*a[2];out+=b[2]*b[2];maxY=std::max(maxY,double(std::abs(a[0]-b[0])));
        }
        printf("blue edge=%d retention %.6f Yerr %.8f\n",edge,sqrt(out/in),maxY);
        pass &= maxY<1e-6 && (edge?out>.98*in:out<in);
    }
    puts(pass?"PASS":"FAIL");
    return !pass;
}
