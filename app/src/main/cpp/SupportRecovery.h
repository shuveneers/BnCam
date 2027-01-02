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
    const int x0=std::max({0,-dx,x-radius}),y0=std::max({0,-dy,y-radius});
    const int x1=std::min({r.f.w,r.f.w-dx,x+radius}),y1=std::min({r.f.h,r.f.h-dy,y+radius});
    // Every output cell belongs to all four surrounding windows. A negative
    // vote vetoes the entire overlap, even at a corner with tiny blend weight.
    // In the long exposure only compare what both sensors could measure.
    const float limit=Shadow?1.f/r.f.p[10]:1.f;
    float pressure=0,sa=0,ss=0,aa=0,bb=0,ab=0,absError=0;
    float colourBias[4]={};
    int n=0;
    if constexpr(!Shadow) {
        bool clipped=false;
        for(int yy=y0;yy<y1 && !clipped;yy+=2) for(int xx=x0;xx<x1;xx+=2) {
            float a[4];
            r.anchor(xx,yy,a);
            if(Samples::peak(a)>.94f) { clipped=true; break; }
        }
        if(!clipped) return 0;
    }
    for(int yy=y0;yy<y1;yy+=2) for(int xx=x0;xx<x1;xx+=2) {
        float a[4],s[4];
        r.anchor(xx,yy,a);
        r.support<Packed>(xx+dx,yy+dy,s);
        float residual=0;
        for(int i=0;i<4;i++) {
            a[i]=std::clamp(a[i],0.f,limit);
            s[i]=std::clamp(s[i],0.f,limit);
            residual=std::max(residual,std::abs(a[i]-s[i]));
        }
        const float u=Samples::mean(a),v=Samples::mean(s),delta=std::abs(v-u);
        const float peak=Samples::peak(a);
        if constexpr(Shadow) {
            // Isolated read noise is rejected per cell. Veto a neighbourhood
            // for a large excursion or sustained colour/luminance disagreement.
            pressure=std::max({pressure,delta/(.018f+.25f*u),residual/(.035f+.40f*peak)});
            if(peak>.10f) continue;
            for(int i=0;i<4;i++) colourBias[i]+=s[i]-a[i];
        } else {
            pressure=std::max({pressure,delta/(.024f+.09f*u),residual/(.06f+.12f*peak)});
            if(peak>.94f) continue;
        }
        sa+=u;ss+=v;aa+=u*u;bb+=v*v;ab+=u*v;absError+=delta;
        ++n;
    }
    if constexpr(Shadow) {
        if(n<12) return pressure>=1.f?-1.f:0.f;
        for(float bias:colourBias)
            pressure=std::max(pressure,std::abs(bias)/(.009f*n+.07f*sa));
    }
    if(pressure>=1.f) return -1.f;
    const float stable=gate((1.f-pressure)/.30f);
    if constexpr(!Shadow) {
        // A fully clipped window has no local registration evidence.
        return stable*(n<6 ? gate((.10f-fit)/.055f) :
            gate((.21f-absError/(.03f*n+sa))/.12f));
    }
    // Mean agreement alone accepts flat fields and shifted textures. Require
    // correlated local structure, a measurable signal and low temporal bias.
    const float va=std::max(0.f,aa-sa*sa/n),vs=std::max(0.f,bb-ss*ss/n);
    const float corr=(ab-sa*ss/n)/std::sqrt(std::max(1e-16f,va*vs));
    const float texture=gate((std::min(va,vs)/n-.00000064f)/.000002f);
    return stable*texture*gate((corr-.52f)/.36f)
        *gate((.16f-absError/(.009f*n+sa))/.09f)
        *gate((.085f-std::abs(ss-sa)/(.010f*n+sa))/.055f);
}

template<bool Packed,bool Shadow>
inline int repairRows(const Samples& r,uint16_t* out,int dx,int dy,float registration,int start,int end) {
    const auto& f=r.f;
    const int w=f.w,h=f.h;
    const float maxSupport=.975f/f.p[10];
    int changedCells=0;
    constexpr int pitch=Shadow?8:16;
    // Dilate motion before interpolation. A veto covers its entire window
    // and tapers outside it without a hard jump at the next tile boundary.
    const int cols=(w+pitch-1)/pitch+1;
    const int lastY=(h+pitch-1)/pitch*pitch;
    using Row=std::array<float,32768/pitch+1>;
    Row a0,a1,a2,row0,row1;
    float *prev=a0.data(),*cur=a1.data(),*next=a2.data();
    float *upper=row0.data(),*lower=row1.data();
    auto sampleRow=[&](float* row,int y) {
        y=std::clamp(y,0,lastY);
        for(int k=0;k<cols;k++) row[k]=confidence<Packed,Shadow>(r,dx,dy,k*pitch,y,registration);
    };
    auto filter=[&](float* row) {
        for(int k=0;k<cols;k++) {
            float value=cur[k];
            for(int j=std::max(0,k-1);j<=std::min(cols-1,k+1);j++)
                if(std::min({prev[j],cur[j],next[j]})<0) value=0;
            row[k]=value;
        }
    };
    sampleRow(prev,start-pitch);
    sampleRow(cur,start);
    sampleRow(next,start+pitch);
    filter(upper);
    for(int by=start;by<end;by+=pitch) {
        std::swap(prev,cur);
        std::swap(cur,next);
        sampleRow(next,by+2*pitch);
        filter(lower);
        for(int bx=0;bx<w;bx+=pitch) {
            int k=bx/pitch;
            if(upper[k]+upper[k+1]+lower[k]+lower[k+1]<=.01f) continue;
            const int x0=std::max(bx,-dx),x1=std::min({bx+pitch,w,w-dx});
            const int y0=std::max(by,-dy),y1=std::min({by+pitch,h,h-dy});
            for(int y=y0;y<y1;y+=2) for(int x=x0;x<x1;x+=2) {
                float a[4],s[4];
                r.anchor(x,y,a);
                const float peak=Samples::peak(a);
                if(Shadow ? peak>=.08f : peak<=.80f) continue;
                r.support<Packed>(x+dx,y+dy,s);
                const float sp=Samples::peak(s);
                if(sp>=maxSupport || (Shadow ? sp<=.001f : sp<=.76f)) continue;
                float fx=float(x+1-bx)/pitch,fy=float(y+1-by)/pitch;
                float top=upper[k]+fx*(upper[k+1]-upper[k]);
                float bottom=lower[k]+fx*(lower[k+1]-lower[k]);
                float trust=top+fy*(bottom-top);
                const int border=std::min({x+dx,y+dy,w-2-x-dx,h-2-y-dy});
                trust*=gate((border+1)*.0625f);
                if constexpr(Shadow) {
                    const float av=Samples::mean(a),sv=Samples::mean(s);
                    float residual=0;
                    for(int i=0;i<4;i++) residual=std::max(residual,std::abs(a[i]-s[i]));
                    trust*=gate((.08f-peak)/.05f)*gate((sv-.0015f)/.005f)
                        *gate((.0035f+.04f*av-std::abs(sv-av))/.002f)
                        *gate((.009f+.07f*peak-residual)/.003f);
                    if(trust<=.01f) continue;
                    // Keep a sharper anchor edge if a longer integration washed it
                    // out. Compare nearby CFA cell means, with a noise floor.
                    if(residual>.0015f) {
                        float lostDetail=0,mismatch=0;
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
                            lostDetail=std::max(lostDetail,.75f*std::abs(da)-std::abs(ds));
                        }
                        trust*=1.f-gate((lostDetail-.003f)/.005f);
                        trust*=1.f-gate((mismatch-.003f-.035f*peak)/(.006f+.06f*peak));
                    }
                    // Bound changes to brightness independently from colour.
                    // Even a perfect match retains anchor luminance detail.
                    for(int i=0;i<4;i++)
                        s[i]=a[i]+.90f*(s[i]-a[i])-.25f*(sv-av);
                } else {
                    float err=0;
                    for(int i=0;i<4;i++) {
                        if(a[i]>=.97f && s[i]<.92f) { err=1; break; }
                        err=std::max(err,std::abs(a[i]-std::min(1.f,s[i]))/(.045f+std::max(0.f,a[i])));
                    }
                    trust*=gate((.32f-err)/.20f);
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
                    for(int i=0;i<4;i++) s[i]=a[i]+gate((a[i]-.94f)/.05f)*(s[i]-a[i]);
                    const float m=Samples::peak(s);
                    // Phase 9 starts lowering source colour confidence at .94.
                    // Give a verified reconstruction headroom below it, otherwise
                    // JPEG desaturates the ratios just restored in the master.
                    constexpr float knee=.80f,room=.138f;
                    const float extra=std::max(0.f,m-knee);
                    const float scale=(knee+extra/(1.f+extra/room))/std::max(knee,m);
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
                        const float excess=std::max(0.f,s[i]-knee);
                        const float isolated=s[i]-excess+excess/(1.f+excess/room);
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
