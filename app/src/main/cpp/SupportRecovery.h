#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <thread>
#include <array>

// One immutable Bayer anchor and a single destination for both support exposures.
namespace bncam::support {
struct Field {
    const uint16_t* base;
    const uint8_t* src;
    int w,h,left,top,stride,step;
    const float* p;
};

inline float gate(float x) {
    x=std::clamp(x,0.f,1.f);
    return x*x*(3.f-2.f*x);
}

struct Samples {
    const Field& f;
    float black[4],range[4],inv[4],offset[4],gain[4];
    explicit Samples(const Field& field):f(field) {
        for(int i=0;i<4;i++) {
            // Every search offset and tile origin is even. Apply crop phase once.
            int phase=i^((f.left&1)+2*(f.top&1));
            black[i]=f.p[phase];
            range[i]=f.p[8]-black[i];
            inv[i]=1.f/range[i];
            offset[i]=f.p[4+phase];
            gain[i]=1.f/((f.p[9]-offset[i])*f.p[10]);
        }
    }
    void anchor(int x,int y,float* a) const {
        auto row=f.base+y*f.w+x;
        a[0]=(row[0]-black[0])*inv[0]; a[1]=(row[1]-black[1])*inv[1];
        row+=f.w;
        a[2]=(row[0]-black[2])*inv[2]; a[3]=(row[1]-black[3])*inv[3];
    }
    template<bool Packed> void support(int x,int y,float* s) const {
        int u=x+f.left;
        auto row=f.src+size_t(y+f.top)*f.stride;
        for(int i=0;i<4;i+=2) {
            unsigned c0,c1;
            if constexpr(Packed) {
                auto group=row+(u/4)*5;
                const int k=u%4;
                c0=(group[k]<<2)|((group[4]>>(2*k))&3);
                // Odd crop origins can straddle two packed groups.
                c1=k==3 ? (group[5]<<2)|(group[9]&3) :
                           (group[k+1]<<2)|((group[4]>>(2*k+2))&3);
            } else {
                auto site=row+u*2;
                c0=site[0]+256u*site[1]; c1=site[2]+256u*site[3];
            }
            s[i]=(float(c0)-offset[i])*gain[i];
            s[i+1]=(float(c1)-offset[i+1])*gain[i+1];
            if(i==0) row+=f.stride;
        }
    }
    static float mean(const float* a) { return .25f*(a[0]+a[1]+a[2]+a[3]); }
    static float peak(const float* a) { return std::max(std::max(a[0],a[1]),std::max(a[2],a[3])); }

    // Only shared, measurable signal votes in registration. Include dark
    // tiles when the longer frame has enough photons to confirm them.
    template<bool Packed> float error(int dx,int dy,int x0,int y0,int x1,int y1,int hop,int& n) const {
        float sum=0;
        n=0;
        const float floor=f.p[10]>1 ? .0015f : .006f;
        for(int y=y0;y<y1;y+=hop) for(int x=x0;x<x1;x+=hop) {
            int u=x+dx,v=y+dy;
            if(u<0 || v<0 || u>=f.w-1 || v>=f.h-1) continue;
            float a[4],s[4];
            anchor(x,y,a);
            float av=mean(a);
            if(av<floor || peak(a)>.94f) continue;
            support<Packed>(u,v,s);
            if(peak(s)*f.p[10]>.95f) continue;
            sum+=std::min(.6f,std::abs(av-mean(s))/(.009f+av));
            ++n;
        }
        return n?sum/n:1.f;
    }
};

// Nodes sit at overlapping window centres. No two adjacent output pixels
// switch their support source just because they straddle a tile boundary.
template<bool Packed,bool Shadow>
inline float confidence(const Samples& r,int dx,int dy,int x,int y,float fit) {
    constexpr int radius=Shadow?8:16;
    constexpr int hop=Shadow?4:6;
    int x0=std::max({0,-dx,x-radius}),y0=std::max({0,-dy,y-radius});
    int x1=std::min({r.f.w,r.f.w-dx,x+radius}),y1=std::min({r.f.h,r.f.h-dy,y+radius});
    if(x0>=x1 || y0>=y1) return 0;
    if constexpr(!Shadow) {
        int n;
        float cost=r.error<Packed>(dx,dy,x0,y0,x1,y1,hop,n);
        // Confidence in the inside of a clipped region is also gated by
        // per-site checks against the short exposure below.
        float interior=1.f-gate((fit-.045f)/.055f);
        return interior+gate(n/6.f)*(gate((.25f-cost)/.12f)-interior);
    }
    // A coherent brightness error across a neighbourhood is more likely
    // motion, flicker or parallax than independent read noise. Count both
    // directions at edges so dark and bright residuals cannot cancel.
    float absError=0,signedError=0,signal=0;
    int n=0;
    for(int yy=y0;yy<y1;yy+=hop) for(int xx=x0;xx<x1;xx+=hop) {
        float a[4],s[4];
        r.anchor(xx,yy,a);
        r.support<Packed>(xx+dx,yy+dy,s);
        float av=std::max(0.f,Samples::mean(a)),sv=std::max(0.f,Samples::mean(s));
        if(av>.19f && sv>.19f) continue;
        float delta=std::clamp(sv-av,-.08f,.08f);
        absError+=std::abs(delta);
        signedError+=delta;
        signal+=std::min(.12f,.5f*(av+sv));
        ++n;
    }
    if(!n) return 0;
    float contrast=absError/(.009f*n+signal);
    float bias=std::abs(signedError)/(.014f*n+signal);
    return gate(n/5.f)*gate((.26f-contrast)/.14f)*gate((.175f-bias)/.11f);
}

template<bool Packed,bool Shadow>
inline int repairRows(const Samples& r,uint16_t* out,int dx,int dy,float registration,int start,int end) {
    const auto& f=r.f;
    const int w=f.w,h=f.h;
    const float maxSupport=.975f/f.p[10];
    int changedCells=0;
    constexpr int pitch=Shadow?8:16;
    // Two rolling rows of confidence values, bounded even on a 32K sensor.
    std::array<float,32768/pitch+1> row0,row1;
    float* upper=row0.data();
    float* lower=row1.data();
    auto sampleRow=[&](float* row,int y) {
        for(int x=0;x<w+pitch;x+=pitch) {
            row[x/pitch]=confidence<Packed,Shadow>(r,dx,dy,x,y,registration);
            if(x>=w) break;
        }
    };
    sampleRow(upper,start);
    for(int by=start;by<end;by+=pitch) {
        sampleRow(lower,by+pitch);
        for(int bx=0;bx<w;bx+=pitch) {
            int k=bx/pitch;
            if(upper[k]+upper[k+1]+lower[k]+lower[k+1]<=.01f) continue;
            const int x0=std::max(bx,-dx),x1=std::min({bx+pitch,w,w-dx});
            const int y0=std::max(by,-dy),y1=std::min({by+pitch,h,h-dy});
            for(int y=y0;y<y1;y+=2) for(int x=x0;x<x1;x+=2) {
                float a[4],s[4];
                r.anchor(x,y,a);
                const float peak=Samples::peak(a);
                if(Shadow ? peak>=.14f : peak<=.70f) continue;
                r.support<Packed>(x+dx,y+dy,s);
                const float sp=Samples::peak(s);
                if(sp>=maxSupport || (Shadow ? sp<=.001f : sp<=.70f)) continue;
                float fx=float(x+1-bx)/pitch,fy=float(y+1-by)/pitch;
                float top=upper[k]+fx*(upper[k+1]-upper[k]);
                float bottom=lower[k]+fx*(lower[k+1]-lower[k]);
                float trust=top+fy*(bottom-top);
                const int border=std::min({x+dx,y+dy,w-2-x-dx,h-2-y-dy});
                trust*=gate((border+1)*.0625f);
                if constexpr(Shadow) {
                    const float av=Samples::mean(a),sv=Samples::mean(s);
                    // A noisy or black-clamped single colour site must not veto
                    // the entire cell. Check shared brightness and colour separately.
                    float residual=0;
                    for(int i=0;i<4;i++) residual=std::max(residual,std::abs(a[i]-s[i]));
                    trust*=gate((.14f-peak)/.09f)*gate((sv-.0006f)/.0035f)
                        *gate((.55f-std::abs(sv-av)/(.007f+std::max(av,0.f)))/.30f)
                        *gate((.64f-residual/(.015f+peak))/.34f);
                    if(trust<=.01f) continue;
                    // Keep a sharper anchor edge if a longer integration washed it
                    // out. Compare nearby CFA cell means, with a noise floor.
                    if(residual>.003f) {
                        float detail=0,aux=0,mismatch=0;
                        for(int j=0;j<4;j++) {
                            int xx=x+(j==0?-2:j==1?2:0),yy=y+(j==2?-2:j==3?2:0);
                            if(xx<0 || xx>=w || yy<0 || yy>=h || xx+dx<0 ||
                               xx+dx>=w || yy+dy<0 || yy+dy>=h) continue;
                            float aa[4],ss[4];
                            r.anchor(xx,yy,aa);
                            r.support<Packed>(xx+dx,yy+dy,ss);
                            if(Samples::peak(ss)>=maxSupport) continue;
                            const float da=av-Samples::mean(aa),ds=sv-Samples::mean(ss);
                            // Leaves crossing the sky can produce an equally
                            // strong but reversed edge in the support frame.
                            mismatch=std::max(mismatch,std::abs(da-ds));
                            if(std::abs(da)>detail) { detail=std::abs(da); aux=std::abs(ds); }
                        }
                        trust*=1.f-gate((.75f*detail-aux-.003f)/.005f);
                        trust*=1.f-gate((mismatch-.003f-.035f*peak)/(.006f+.06f*peak));
                    }
                } else {
                    float err=0;
                    for(int i=0;i<4;i++) {
                        if(a[i]>=.97f && s[i]<.92f) { err=1; break; }
                        err=std::max(err,std::abs(a[i]-std::min(1.f,s[i]))/(.045f+std::max(0.f,a[i])));
                    }
                    trust*=gate((.48f-err)/.31f)*gate((peak-.70f)/.24f);
                    // A small gap of bright sky between moving branches can
                    // agree at the centre but disagree on every adjacent edge.
                    // Compare in the anchor's clipped domain before remapping.
                    if(trust>.01f && x>=2 && x<w-2 && y>=2 && y<h-2 && border>=2) {
                        float mismatch=0;
                        for(int j=0;j<4;j++) {
                            int xx=x+(j==0?-2:j==1?2:0),yy=y+(j==2?-2:j==3?2:0);
                            float aa[4],ss[4];
                            r.anchor(xx,yy,aa);
                            r.support<Packed>(xx+dx,yy+dy,ss);
                            for(int i=0;i<4;i++)
                                mismatch=std::max(mismatch,std::abs(aa[i]-std::min(1.f,ss[i])));
                        }
                        trust*=1.f-gate((mismatch-.065f)/.14f);
                    }
                    if(trust<=.01f) continue;
                    // Reconstruct clipped channels from the short exposure. Use
                    // the cleaner anchor for intact channels, then compress all
                    // four by the same factor to retain measured colour ratios.
                    for(int i=0;i<4;i++) s[i]=a[i]+gate((a[i]-.86f)/.12f)*(s[i]-a[i]);
                    const float m=Samples::peak(s);
                    const float extra=std::max(0.f,m-.70f);
                    const float scale=(.70f+extra/(1.f+extra/.30f))/std::max(.70f,m);
                    // A 2x2 cell may straddle a hard luminance edge. Only scale
                    // intact sites with the peak when the same colour pattern is
                    // locally supported along both axes. Across an edge, roll off
                    // the endangered sites individually and leave midtones alone.
                    float coherent=1.f;
                    if(std::min(std::min(a[0],a[1]),std::min(a[2],a[3]))<.85f) {
                        if(x<2 || x>=w-2 || y<2 || y>=h-2) coherent=0;
                        else for(int j=0;j<4;j++) {
                            float near[4];
                            r.anchor(x+(j==0?-2:j==1?2:0),y+(j==2?-2:j==3?2:0),near);
                            float delta=0;
                            for(int i=0;i<4;i++) delta=std::max(delta,std::abs(a[i]-near[i]));
                            coherent=std::min(coherent,1.f-gate((delta-.08f)/.22f));
                        }
                    }
                    for(int i=0;i<4;i++) {
                        const float compressed=s[i]*scale;
                        const float excess=std::max(0.f,s[i]-.70f);
                        const float isolated=s[i]-excess+excess/(1.f+excess/.30f);
                        s[i]=isolated+coherent*(compressed-isolated);
                    }
                }
                if(trust<=.01f) continue;
                bool changed=false;
                for(int i=0;i<4;i++) {
                    int index=(y+i/2)*w+x+i%2;
                    float signal=a[i]+trust*(s[i]-a[i]);
                    uint16_t code=uint16_t(std::clamp(r.black[i]+signal*r.range[i]+.5f,0.f,f.p[8]));
                    changed|=code!=f.base[index];
                    out[index]=code;
                }
                changedCells+=changed;
            }
        }
        std::swap(upper,lower);
    }
    return changedCells;
}

template<bool Packed>
inline bool recoverLayout(const Field& f,uint16_t* out,int32_t* stats,bool initialize) {
    const int w=f.w,h=f.h;
    const Samples r(f);
    int dx=0,dy=0;
    float best=1;
    int hop=std::max(4,2*(std::min(w,h)/88));
    auto search=[&](int cx,int cy,int span,int stride) {
        for(int j=cy-span;j<=cy+span;j+=stride) for(int i=cx-span;i<=cx+span;i+=stride) {
            int n;
            float cost=r.error<Packed>(i,j,4,4,w-2,h-2,hop,n)+.0001f*(std::abs(i)+std::abs(j));
            if(n>=96 && cost<best) { best=cost; dx=i; dy=j; }
        }
    };
    search(0,0,32,8);
    search(dx,dy,8,4);
    search(dx,dy,4,2);
    // A handheld tele shot may move beyond the first window between shutter
    // and bracket. Extend only failed/boundary fits and verify on a different
    // sampling grid. Keep CFA phase and all local motion gates unchanged.
    if(std::min(w,h)>=384 && (best>.20f || std::max(std::abs(dx),std::abs(dy))>=40)) {
        const int ox=dx,oy=dy;
        const float initial=best;
        // Avoid locking to repetitive structures on the first lattice.
        const int baseHop=hop;
        hop=baseHop*2+2;
        best=1;
        search(0,0,96,8);
        hop=baseHop+2;
        best=1;
        search(dx,dy,8,2);
        if(dx!=ox || dy!=oy) {
            int n;
            const float validation=r.error<Packed>(dx,dy,6,6,w-2,h-2,baseHop,n);
            if(n<96 || validation>.18f || best>initial*.90f) {
                dx=ox; dy=oy; best=initial;
            } else best=std::max(best,validation);
        } else best=initial;
    }
    stats[0]=dx;stats[1]=dy;
    if(best>.20f) { stats[3]=-1; return false; }
    // Disjoint strips, bounded concurrency. Each worker reads the unmodified
    // anchor. On +1 the second pass never touches the first pass's range.
    const int workers=w*h>=2000000 ? 3 : 1;
    const int rows=((h+31)/32+workers-1)/workers*32;
    int counts[3]={};
    auto run=[&](int i) {
        int start=i*rows,end=std::min(h,start+rows);
        if(start>=end) return;
        if(initialize) std::memcpy(out+start*w,f.base+start*w,size_t(w)*(end-start)*2);
        counts[i]=f.p[10]>1 ? repairRows<Packed,true>(r,out,dx,dy,best,start,end)
                             : repairRows<Packed,false>(r,out,dx,dy,best,start,end);
    };
    std::thread jobs[2];
    for(int i=1;i<workers;i++) {
        try { jobs[i-1]=std::thread(run,i); }
        catch(...) { run(i); }
    }
    run(0);
    for(auto& job:jobs) if(job.joinable()) job.join();
    stats[2]=counts[0]+counts[1]+counts[2];
    stats[3]=stats[2]>0?1:0;
    return stats[2]>0;
}
inline bool recover(const Field& f,uint16_t* out,int32_t* stats,bool initialize=true) {
    std::fill_n(stats,4,0);
    if(f.w<128 || f.h<128 || f.w>32768 || f.h>32768 || (f.w&1) || (f.h&1) || !f.base || !f.src || !out ||
       out==f.base || !(f.p[10]>=.15f && f.p[10]<=3.5f) ||
       (f.p[10]>.75f && f.p[10]<1.30f)) return false;
    return f.step==0 ? recoverLayout<true>(f,out,stats,initialize)
                     : recoverLayout<false>(f,out,stats,initialize);
}
}
