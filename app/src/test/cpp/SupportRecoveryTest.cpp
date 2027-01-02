#undef NDEBUG
#include "SupportRecovery.h"
#include <cassert>
#include <cstdio>
#include <vector>
#include <random>
using namespace bncam::support;

// A sharp achromatic edge, a clipped red patch and a chromatic low-light
// texture. Simulate an anchor with poor shadow colour and a longer exposure
// with camera blur in a second dark patch.
static void colourAndDetail() {
    const int w=640,h=480;
    auto q=[](float v){return uint16_t(std::clamp(int(64+959*v+.5f),0,1023));};
    float p[11]={64,64,64,64,64,64,64,64,1023,1023,.25f};
    std::vector<uint16_t> a(w*h),s(w*h),l(w*h),both(w*h),reverse(w*h);
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        int i=y*w+x,c=2*(y%2)+x%2;
        float v=.112f+.045f*std::sin(.18f*x)+.04f*std::cos(.079f*y);
        float anchor=v,longer=v;
        if(x>=64 && x<320 && y>=32 && y<288) {
            v=c==0 ? 1.65f : c==3 ? .23f : .52f;
            anchor=longer=v;
        }
        if(y>=320 && x<320) {
            const float edge=(x/4)%2 ? .003f : -.003f;
            v=(c==0?.019f:c==3?.008f:.012f)+edge;
            anchor=.013f+edge*.60f;
            longer=v;
        }
        if(y>=320 && x>=320) {
            v=anchor=(x/4)%2?.036f:.020f;
            longer=.028f;
        }
        a[i]=q(anchor); s[i]=q(.25f*v); l[i]=q(3*longer);
    }
    const auto untouched=a;
    Field f{a.data(),(uint8_t*)s.data(),w,h,0,0,w*2,2,p};
    int stats[4]={};
    assert(recover(f,both.data(),stats));
    assert(stats[0]==0 && stats[1]==0);
    int red=160*w+160;
    auto ratio=[&](const auto& buf,int k){return double(buf[k]-64)/(buf[k+1]-64);};
    printf("R/G in highlights %.3f -> %.3f (target %.3f)\n",ratio(a,red),ratio(both,red),1.65/.52);
    assert(std::abs(ratio(both,red)-1.65/.52)<.06);
    auto shortOnly=both;
    p[10]=3;
    f.src=(uint8_t*)l.data();
    assert(recover(f,both.data(),stats,false));
    assert(both[red]==shortOnly[red]);
    int dark=400*w+128;
    printf("R/G in shadows %.3f -> %.3f (target %.3f)\n",ratio(a,dark),ratio(both,dark),.016/.009);
    assert(std::abs(ratio(both,dark)-.016/.009)<.15);
    printf("static shadow contrast %d -> %d codes\n",a[dark+4]-a[dark],both[dark+4]-both[dark]);
    assert(both[dark+4]-both[dark] > a[dark+4]-a[dark]);
    int blur=400*w+420;
    printf("sharp shadow edge %d -> %d codes with blurred support\n",a[blur]-a[blur-2],both[blur]-both[blur-2]);
    assert(both[blur]-both[blur-2]>=a[blur]-a[blur-2]-1);
    assert(recover(f,reverse.data(),stats));
    p[10]=.25f;
    f.src=(uint8_t*)s.data();
    assert(recover(f,reverse.data(),stats,false));
    assert(a==untouched && reverse==both);
    assert(!recover(f,a.data(),stats));
    assert(a==untouched);

    // Smooth bias (e.g. illumination change) must never be converted into
    // discrete steps at the old 32-pixel tile boundaries.
    p[10]=3;
    f.src=(uint8_t*)l.data();
    for(int y=320;y<h;y++)for(int x=0;x<w;x++){
        a[y*w+x]=q(.035f);
        l[y*w+x]=q(3.f*(.035f+.012f*x/w));
    }
    recover(f,both.data(),stats);
    assert(std::equal(a.begin()+320*w,a.end(),both.begin()+320*w));
    int jump=0;
    for(int x=32;x<w-32;x+=2) {
        int i=400*w+x;
        jump=std::max(jump,std::abs(int(both[i])-int(both[i-2])));
    }
    printf("max ramp step %d code(s)\n",jump);
    assert(jump<=1);
}

static void teleDrift() {
    const int w=800,h=600;
    std::vector<uint16_t> a(w*h),s(w*h,64),out(w*h);
    float p[11]={64,64,64,64,64,64,64,64,1023,1023,3};
    std::mt19937 gen(231);
    std::vector<float> grid(64*64);
    for(auto& v:grid)v=float(gen()%100)*.001f;
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        float f=.014f+grid[(y/18)*64+x/18];
        a[y*w+x]=uint16_t(64+959*f);
        if(x+62<w && y>=24)s[(y-24)*w+x+62]=uint16_t(64+2877*f);
    }
    Field input{a.data(),(uint8_t*)s.data(),w,h,0,0,w*2,2,p};
    int stats[4]={};
    // Quantization alone is too small to justify a transfer. Registration
    // must still succeed, then recover a real one-code signal at that shift.
    assert(!recover(input,out.data(),stats));
    assert(stats[0]==62 && stats[1]==-24 && stats[3]==0 && out==a);
    for(auto& v:s) if(v!=64) v+=3;
    assert(recover(input,out.data(),stats));
    fprintf(stderr,"tele drift %d %d, changed %d cells\n",stats[0],stats[1],stats[2]);
    assert(stats[0]==62 && stats[1]==-24);
    for(auto& v:s)v=uint16_t(64+(gen()%950));
    assert(!recover(input,out.data(),stats));
}

int main() {
    teleDrift();
    std::setbuf(stdout,nullptr);
    colourAndDetail();
    const int w=640,h=480;
    float p[11]={64,64,64,64,64,64,64,64,1023,1023,3};
    auto quant=[](float v){return (uint16_t)std::clamp(int(64+959*v+.5f),0,1023);};
    for(float ratio:{3.f,.25f}) {
        p[10]=ratio;
        std::vector<uint16_t> a(w*h),s(w*h),out(w*h);
        std::vector<float> truth(w*h);
        std::mt19937 gen(207);
        std::normal_distribution<float> noise(0,.0018f);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            float v=.08f+.16f*(.5f+.5f*std::sin(x*.037f+y*.009f))+.051f*std::cos(y*.127f);
            if(y>240)v=.023f+.006f*std::sin(.5f*x)+.002f*std::cos(.35f*y);
            if(x>200 && x<300 && y>100 && y<170)v=1.6f+.35f*std::cos(x*.25f);
            truth[y*w+x]=v;
            a[y*w+x]=quant(v+noise(gen));
            if(x+6<w && y>=4)s[(y-4)*w+x+6]=quant(v*ratio+noise(gen));
        }
        // Independently moving bright object in the long frame.
        for(int y=320;y<384;y++)for(int x=64;x<128;x++)s[y*w+x]=950;
        int stats[4]={};
        Field input{a.data(),(uint8_t*)s.data(),w,h,0,0,w*2,2,p};
        assert(recover(input,out.data(),stats));
        printf("scale %.2f shift %d,%d cells %d\n",ratio,stats[0],stats[1],stats[2]);
        assert(stats[0]==6 && stats[1]==-4);
        double before=0,after=0;
        int count=0,hi=0,lo=1023;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int i=y*w+x;
            assert(out[i]<=1023);
            if(x>=64 && x<112 && y>=332 && y<380)assert(out[i]==a[i]);
            if(truth[i]>.16f && truth[i]<.65f)assert(out[i]==a[i]);
            if(y>265 && x>180 && x<600){
                before+=std::pow((a[i]-64)/959.f-truth[i],2);
                after+=std::pow((out[i]-64)/959.f-truth[i],2);
                ++count;
            }
            if(x>210 && x<290 && y>116 && y<154){
                hi=std::max(hi,(int)out[i]);lo=std::min(lo,(int)out[i]);
            }
        }
        printf("shadow rms %.7f -> %.7f, highlight span %d..%d\n",
               sqrt(before/count),sqrt(after/count),lo,hi);
        if(ratio>1) assert(after<before*.7);
        else assert(hi-lo>10 && hi<1023);
        std::vector<uint8_t> packed(w*h/4*5);
        for(int i=0;i<w*h;i+=4)for(int j=0;j<4;j++) {
            packed[5*(i/4)+j]=s[i+j]>>2;
            packed[5*(i/4)+4]|=(s[i+j]&3)<<(2*j);
        }
        auto prior=out;
        input.src=packed.data(); input.step=0;input.stride=w/4*5;
        int more[4]={};
        assert(recover(input,out.data(),more) && prior==out);
        // Odd crop and row padding exercise the RAW10 group boundary as
        // well as top/bottom limits for registered pixel pairs.
        int stride=(w+4)/4*5+12;
        std::vector<uint8_t> padded(stride*(h+2));
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int u=x+3;
            auto group=&padded[stride*(y+1)+(u/4)*5];
            group[u%4]=s[y*w+x]>>2;
            group[4]|=(s[y*w+x]&3)<<(2*(u%4));
        }
        Field crop{a.data(),padded.data(),w,h,3,1,stride,0,p};
        assert(recover(crop,out.data(),more) && prior==out);
        std::fill(packed.begin(),packed.end(),255);
        assert(!recover(input,out.data(),more));
    }
}
