#include "SoftHighlightTone.h"
#include "PhotographicProfile.h"
#include "vulkan/shaders/RawBaselineColor.glsl"
#include <cassert>
#include <cstdio>

using namespace bncam;
using highlight::Rgb;

static Rgb render(Rgb input,const photo::Plan& plan,float reserve=0) {
    auto base=tone::softHighlightTone(input,reserve);
    float y=highlight::luma(base);
    float gain=baseline::rawSceneColorGain(base.r,base.g,base.b,y,0,
            baseline::rawSceneSaturation(input.r,input.g,input.b),reserve);
    Rgb c=base;
    for(int k=0;k<3;k++) c[k]=y+(c[k]-y)*gain;
    c=tone::softHighlightGamut(c,base);
    photo::photoRawTone(plan,c.r,c.g,c.b);
    photo::linear(plan,c.r,c.g,c.b,0,0,true);
    assert(highlight::finiteRgb(c));
    for(int k=0;k<3;k++) assert(c[k]>=0 && c[k]<=1);
    return c;
}

static constexpr Rgb wall[]={{.042f,.067f,.277f},{.045f,.074f,.317f},{.046f,.082f,.361f},
    {.048f,.091f,.411f},{.051f,.101f,.466f},{.054f,.112f,.522f},{.056f,.124f,.585f},
    {.059f,.137f,.653f},{.062f,.152f,.728f},{.068f,.169f,.817f}};

// Frozen pre-change default-RAW operator for the positive blue-wall ramp.
// Include the original profile gain and the previous 0.85 gamut knee.
static Rgb previous(Rgb c,const photo::Plan& plan) {
    float offset=(c.r-6.25f*c.r*c.r)*highlight::smoothstep(.44f,.60f,c.b);
    for(int i=0;i<3;i++) c[i]-=offset;
    float y=highlight::luma(c);
    float gain=(tone::rawShoulder(c.b,0)-y)/(c.b-y);
    gain*=baseline::rawColorGain(y+(c.r-y)*gain,y+(c.g-y)*gain,y+(c.b-y)*gain,y,0);
    float ratio=std::max((c.b-y)*gain/(1-y),(y-c.r)*gain/y);
    if(ratio>.85f) gain*=(.85f+.15f*(ratio-.85f)/(ratio-.70f))/ratio;
    for(int i=0;i<3;i++) c[i]=y+(c[i]-y)*gain;
    photo::linear(plan,c.r,c.g,c.b,0,0);
    return c;
}

int main() {
    std::setbuf(stdout,nullptr);
    for(float setting : {0.f,.42f,.5f,1.f,1.15f}) {
        float controls[13]{}; controls[12]=setting;
        auto plan=photo::make(controls);
        float oldPeak=0,peak=0,oldDrop=0,drop=0,lastBlue=0;
        for(int i=0;i<=900;i++) {
            int n=std::min(8,i/100);
            Rgb c;
            for(int k=0;k<3;k++) c[k]=wall[n][k]+(wall[n+1][k]-wall[n][k])*(i-100*n)*.01f;
            auto was=previous(c,plan), now=render(c,plan);
            oldPeak=std::max(oldPeak,was.r); peak=std::max(peak,now.r);
            oldDrop=std::max(oldDrop,oldPeak-was.r); drop=std::max(drop,peak-now.r);
            assert(now.b>lastBlue && now.b>4*now.r);
            lastBlue=now.b;
        }
        std::printf("Tone %.2f, max red decline %.7f -> %.7f, final blue %.5f\n",setting,oldDrop,drop,lastBlue);
        assert(oldDrop>.01f && drop<1.e-5f && lastBlue>.65f);
        for(Rgb color : {Rgb{1,1,1},Rgb{.08f,.18f,1},Rgb{.47f,.09f,1},Rgb{1,.11f,.06f},
                Rgb{.12f,1,.06f},Rgb{.03f,1,1},Rgb{1,.06f,1},Rgb{1,.85f,.63f}}) {
            for(float reserve : {0.f,1.f}) {
                Rgb last{}, maximum{};
                for(int i=0;i<=4096;i++) {
                    float t=i/1024.f;
                    Rgb raw{color.r*t,color.g*t,color.b*t};
                    Rgb c=render(raw,plan,reserve);
                    assert(highlight::luma(c)>=highlight::luma(last)-2.e-6f);
                    if(color.g==1 && color.r==1 && color.b==1) {
                        assert(c.r==c.g && c.g==c.b);
                        assert(i==0 || c.r>last.r);
                    }
                    for(int k=0;k<3;k++) {
                        assert(std::abs(c[k]-last[k])<.006f);
                        maximum[k]=std::max(maximum[k],c[k]);
                        assert(c[k]>=maximum[k]-2.e-6f);
                    }
                    if(t>0 && t<=.6f && setting==0 && color.g<.2f) {
                        auto sceneTone=tone::softHighlightTone(raw,reserve);
                        for(int k=0;k<3;++k) assert(std::abs(sceneTone[k]-raw[k])<1.e-6f);
                    }
                    last=c;
                }
            }
        }
        for(Rgb c : {Rgb{-.001f,.4f,.9f},Rgb{-.87f,.95f,-.2f},Rgb{3,2,-.4f},
                Rgb{.000001f,0,.000002f},Rgb{1.e-13f,1.e-12f,-1.e-12f},Rgb{1.5f,1.50001f,1.5f}}) {
            auto out=render(c,plan);
            assert(std::abs((c.r-c.g)*(out.b-out.g)-(c.b-c.g)*(out.r-out.g))<5.e-6f);
        }
        Rgb last{};
        for(int i=-1000;i<=1000;i++) {
            float t=i*.0001f;
            auto c=render({1.2f+t,.08f,1.2f-t},plan);
            assert((c.r-c.b)*t>=0);
            if(i>-1000) for(int k=0;k<3;k++) assert(std::abs(c[k]-last[k])<.001f);
            last=c;
        }
    }
    for(float amount : {-1.f,1.f}) {
        float controls[13]{};
        controls[6]=controls[7]=controls[9]=amount;
        controls[12]=1.f;
        auto plan=photo::make(controls);
        for(int i=0;i<=512;i++) {
            float t=i/128.f;
            render({-.1f*t,.3f*t,t},plan);
            render({t,.55f*t,.22f*t},plan);
        }
    }
    return 0;
}
