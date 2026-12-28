// c++ -std=c++17 -shared -O2 RawSignedHost.cpp -o signed.dll
#include "../../main/cpp/vulkan/shaders/SignedRaw.h"
#include <cstdint>
#ifdef _WIN32
#define EXPORT extern "C" __declspec(dllexport)
#else
#define EXPORT extern "C"
#endif

EXPORT int reference(const uint16_t* src,int stride,int w,int h,int phase,int cfa,float white,
                     float* levels,const int* ids,int count,float* dst,int* stats) {
    using namespace bncam::signed_raw;
    float inv[4];
    for(int k=0;k<4;k++){
        if(!std::isfinite(levels[k])||levels[k]<0||!std::isfinite(white)||white-levels[k]<1)return 0;
        inv[k]=1.f/(white-levels[k]);
    }
    auto site=[&](int x,int y){return phase^(x&1)^((y&1)<<1);};
    auto read=[&](int x,int y){
        int k=site(x,y);
        float code=src[y*stride+x];
        return code==white?1.f:signedMeasurement(code,levels[k],inv[k]);
    };
    auto mapped=[&](int x,int y){return std::binary_search(ids,ids+count,y*w+x);};
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        int k=site(x,y),ch=k^cfa,kind;
        float center=read(x,y);
        dst[y*w+x]=correctSite(read,mapped,x,y,w,h,center,inv[k],
                        levels[4+ch],levels[8+ch],mapped(x,y),kind);
        if(!std::isfinite(dst[y*w+x])||varianceAt(center,levels[4+ch],levels[8+ch])<0)return 0;
        stats[0]+=kind==3;stats[1]+=kind==1;
        stats[2]+=kind==4 && mapped(x,y);
        stats[4]+=kind==2||(kind==4&&!mapped(x,y));
        stats[5]+=kind==3 && center>=1;stats[6]+=center>=1;
    }
    return 1;
}

// Exact independent per-site and cell counts, including row padding in stride only.
EXPORT void dense(const uint16_t* p,int stride,int w,int h,int cfa,int* counts){
    for(int y=0;y+1<h;y+=2)for(int x=0;x+1<w;x+=2){
        int n=0;
        for(int k=0;k<4;k++){
            int sat=p[(y+k/2)*stride+x+k%2]>=1023;
            n+=sat;counts[k^cfa]+=sat;
        }
        counts[4]+=n==4;counts[5]+=n>0&&n<4;
    }
}
