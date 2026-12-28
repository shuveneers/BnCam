#pragma once
#ifdef __ANDROID__
#include <chrono>
#endif
// Sparse, read-only Bayer measurements. No dependency on the renderer or fusion buffers.
// Region and patch offsets are shared with RawQualityEvidence.kt. Channel order R,Gr,Gb,B.
namespace bncam::candidate {
constexpr int Side=9, Cells=Side*Side, Global=8*6, Subject=4*3, Tiles=Global+Subject;
constexpr int Summary=80, Patch=Cells+1, Highlights=Summary+Tiles*Patch, Size=Highlights+12;
constexpr int LayoutSize=16, CalibrationSize=12;
inline float hi(float a,float b){return a>b?a:b;}
inline float lo(float a,float b){return a<b?a:b;}
inline float absf(float x){return x<0?-x:x;}
inline float unit(float x){return hi(0,lo(1,x));}
inline float sq(float x){return x*x;}
inline float root(float x){return __builtin_sqrtf(hi(0,x));}

struct Plane {
    const unsigned char* bytes;
    long long length;
    int width,height,row,pixel;
    bool packed;
    bool valid() const {
        if(!bytes || width<18 || height<18 || row<=0) return false;
        if(packed ? width%4!=0 : pixel<2 || pixel>16) return false;
        const long long live=packed ? width/4*5LL : (width-1LL)*pixel+2;
        return row>=live && (height-1LL)*row+live<=length;
    }
    int read(int x,int y) const {
        const auto* p=bytes+static_cast<long long>(y)*row;
        if(packed){
            p+=(x/4)*5;
            return (int(p[x&3])<<2) | ((p[4]>>(2*(x&3)))&3);
        }
        p+=x*pixel;
        return int(p[0]) | (int(p[1])<<8);
    }
};
struct Rect {
    int x,y,w,h;
    bool fits(int width,int height) const {
        return x>=0 && y>=0 && w>=18 && h>=18 && w<=width-x && h<=height-y;
    }
};
// Highlight coverage is independent of the contiguous detail patches.
// Partition the crop in whole 2x2 cells. Inclusion weights are the exact
// stratum areas, also for non-divisible dimensions and very small crops.
inline unsigned scatter(unsigned h){
    h^=h>>16; h*=0x7feb352du; h^=h>>15; h*=0x846ca68bu; return h^(h>>16);
}
inline void highlights(const Plane& p,Rect r,int white,int phase,int cfa,float* out){
    const int w=r.w/2,h=r.h/2, cols=w<128?w:128, rows=h<96?h:96;
    const float area=float(w)*h;
    float actual[4]={},near[4]={},full=0,partial=0,nearFull=0;
    int hits=0, refined=0,refinedClipped=0,occupied=0,blocks=0;
    float peak=0,largestWeight=0;
    int bounds[129];
    for(int i=0;i<=cols;i++)bounds[i]=int((long long)i*w/cols);
    // Keep cells from the same few sensor rows together for cache locality.
    int blockHits[16]={},blockCount[16]={};
    for(int j=0;j<rows;j++){
        int y0=j*h/rows,dy=(j+1)*h/rows-y0;
        for(int i=0;i<cols;i++){
            int x0=bounds[i],dx=bounds[i+1]-x0;
            unsigned seed=scatter(unsigned(j*128+i)+12345u);
            int x=r.x+2*(x0+int((seed&65535u)*dx>>16));
            int y=r.y+2*(y0+int((seed>>16)*dy>>16));
            int at=0, close=0, maximum=0;
            const int origin=phase^cfa^(x&1)^((y&1)<<1);
            float weight=float(dx*dy);
            largestWeight=hi(largestWeight,weight);
            for(int site=0;site<4;site++){
                int code=p.read(x+site%2,y+site/2);
                maximum=maximum<code?code:maximum;
                if(code>=white-1){near[origin^site]+=weight;close++;}
                if(code>=white){actual[origin^site]+=weight;at++;}
            }
            if(at)hits++;
            if(at==4)full+=weight;else if(at)partial+=weight;
            if(close==4)nearFull+=weight;
            blockHits[i/8]+=close;blockCount[i/8]+=4;
            // Refinement is a local presence test ONLY. The pilot has
            // already supplied this stratum's entire global contribution.
            if(maximum*10>=white*9 && refined<1024 && dx*dy>1 && at<4){
                for(int q=0;q<4;q++){
                    int xx=r.x+2*(x0+(dx*(1+2*(q&1)))/4);
                    int yy=r.y+2*(y0+(dy*(1+2*(q>>1)))/4);
                    for(int t=0;t<4;t++)refinedClipped+=p.read(xx+t%2,yy+t/2)>=white;
                    refined++;
                }
            }
        }
        if((j&7)==7||j==rows-1)for(int k=0;k<16;k++)if(blockCount[k]){
            peak=hi(peak,float(blockHits[k])/blockCount[k]);
            occupied+=blockHits[k]>0;blocks++;
            blockHits[k]=blockCount[k]=0;
        }
    }
    out[8]=nearFull/area;out[12]=peak;
    out[25]=out[26]=0;
    for(int k=0;k<4;k++){
        out[16+k]=near[k]/area;out[28+k]=actual[k]/area;
        out[25]+=out[16+k]*.25f;out[26]+=out[28+k]*.25f;
    }
    out[27]=full/area;
    float* a=out+Highlights;
    a[0]=4*cols*rows;a[1]=4*refined;a[2]=partial/area;
    a[3]=float(occupied)/blocks;a[4]=hits;a[5]=refinedClipped;
    a[6]=largestWeight/area; // maximum influence of a single pilot cell
    // Conservative binomial scale proxy, not a confidence interval.
    float prob=unit(out[26]);
    a[7]=largestWeight==1?0:root(prob*(1-prob)*a[6]+a[6]*a[6]);
    a[8]=blocks;a[9]=nearFull/area;
}

// Each tile contains four co-sited 9x9 sub-lattices. A near difference
// [-1,1] and a wide difference [-1,0,0,1] are smoothed over three
// parallel tracks. Expected variance of either is sum(v_i)/9. There is
// no cross-pixel covariance in Camera2 S/O; do not assume the variances
// of overlapping filter outputs are independent for the confidence test.
struct Detail {
    float raw=0, noise=0, fine=0, mid=0, alignment=0, total=0;
    float xFine=0,yFine=0,xMid=0,yMid=0;
    int count=0;
    void direction(const float* a,const float* v,int step,int across,bool horizontal){
        float near=0,far=0,vn=0,vf=0,absolute=0;
        for(int k=-1;k<=1;++k){
            const int i=k*across;
            const float d=a[i+step]-a[i];
            near+=d; far+=a[i+2*step]-a[i-step]; absolute+=absf(d);
            vn+=v[i]+v[i+step]; vf+=v[i-step]+v[i+2*step];
        }
        if(vn>=100 || vf>=100) return; // Saturated or isolated extrema.
        const float e=near*near/9, m=far*far/9;
        raw+=e; noise+=vn/9; ++count;
        // Gate only on the disjoint, wider filter. Gating on the near
        // difference itself preferentially keeps noisy sharp-looking samples.
        // Keep signed noise residuals until aggregation to avoid rectifier bias.
        if(far*far<=16*vf) return;
        const float f=e-vn/9, b=m-vf/9;
        fine+=f; mid+=b;
        alignment+=far>=0?near:-near; total+=absolute;
        if(horizontal){xFine+=f;xMid+=b;}else{yFine+=f;yMid+=b;}
    }
    void plane(float* a,float* v) {
        // Mark extreme isolated extrema and saturated sites before filtering.
        // Leave the original samples untouched for the distribution audit.
        for(int y=1;y<Side-1;y++) for(int x=1;x<Side-1;x++){
            int i=y*Side+x;
            const float ceiling=hi(hi(a[i-1],a[i+1]),hi(a[i-Side],a[i+Side]));
            const float floor=lo(lo(a[i-1],a[i+1]),lo(a[i-Side],a[i+Side]));
            const float gap=hi(a[i]-ceiling,floor-a[i]);
            if(gap>0 && gap*gap>36*v[i]+sq(ceiling-floor)) v[i]=100;
        }
        for(int y=1;y<Side-1;y++) for(int x=1;x<Side-1;x++){
            int i=y*Side+x;
            if(x<Side-2) direction(a+i,v+i,1,Side,true);
            if(y<Side-2) direction(a+i,v+i,Side,1,false);
        }
    }
};
// Diagonal Haar MAD, divided by the squared coefficient norm (4).
// Used only without a trusted model. Texture can inflate it, so reduce
// confidence and avoid converting a low signal into a blur judgement.
inline float fallbackVariance(const float* a){
    float d[16]; int n=0;
    for(int y=0;y<8;y+=2)for(int x=0;x<8;x+=2){
        int i=y*Side+x;
        float z=absf(a[i]+a[i+Side+1]-a[i+1]-a[i+Side]);
        int j=n++;while(j && z<d[j-1]){d[j]=d[j-1];--j;}d[j]=z;
    }
    return sq((d[7]+d[8])/(4*0.67449f));
}
struct Region {
    float weighted=0,w=0,square=0,coherent=0,signal=0,structure=0,edge=0;
    float highlights=0,shadowInfo=0,xFine=0,xMid=0,yFine=0,yMid=0;
    int tiles=0;
    void add(const Detail& d,float clipped,float info){
        tiles++; highlights+=clipped;shadowInfo+=info;
        xFine+=d.xFine; xMid+=d.xMid; yFine+=d.yFine; yMid+=d.yMid;
        if(d.mid<=0 || d.total<=0 || d.fine<=0) return;
        // For a linear ramp the near/wide energy ratio is 1/9.
        // A localized step approaches 1. Restrict its leverage to one tile.
        const float ratio=unit((d.fine/d.mid-1.f/9)*1.125f);
        const float coherence=unit(d.alignment/d.total);
        const float reliability=coherence*d.fine/(d.fine+d.noise+1e-12f);
        const float q=root(ratio)*coherence;
        weighted+=reliability*q; square+=reliability*q*q; w+=reliability;
        signal+=reliability*ratio;structure+=reliability*unit(d.mid/(d.mid+9*d.noise+1e-12f));
        coherent+=reliability*coherence;edge+=reliability*root(d.mid/hi(1,d.count));
    }
    void store(float* p,bool model) const {
        p[0]=tiles;
        if(!tiles) return;
        p[8]=highlights/tiles;p[9]=shadowInfo/tiles;
        p[10]=xMid>0?unit(xFine/xMid):-1; p[11]=yMid>0?unit(yFine/yMid):-1;
        if(w<=0) return;
        p[1]=weighted/w;
        p[2]=(model?1.f:0.6f)*w/(w+2); // two tiles of shrinkage against a single outlier
        p[3]=signal/w;p[4]=structure/w;p[5]=coherent/w;p[6]=edge/w;
        p[7]=root((square/w-p[1]*p[1])/hi(w,1));
    }
};
inline int origin(int extent,int index,int count,int seed){
    // Stratified jitter prevents regular detail lining up with a fixed sampling lattice.
    const int span=extent-18;
    const int phase=2+((seed*37+index*17)%13);
    return int((16LL*index+phase)*span/(16*count));
}
// layout: width,height,row,pixel,packed,cfa,phase relative to active origin,
// native white, visible rect, optional focus rect. Black levels in sensor
// mosaic order, followed by canonical shot/read pairs in unit-linear RAW.
inline bool analyze(const unsigned char* bytes,long long length,const int* l,
                    const float* cal,float* out) {
    Plane p{bytes,length,l[0],l[1],l[2],l[3],l[4]!=0};
    const int cfa=l[5], phase=l[6], white=l[7];
    Rect image{l[8],l[9],l[10],l[11]},roi{l[12],l[13],l[14],l[15]};
    if(!p.valid() || !image.fits(p.width,p.height) || cfa<0 || cfa>3 || phase<0 || phase>3 ||
        white<2 || white>65535 || (p.packed && white!=1023)) return false;
    bool model=true;
    for(int i=0;i<4;i++){
        if(!(cal[i]>=0 && cal[i]<white-1)) return false;
        float s=cal[4+2*i],o=cal[5+2*i];
        if(!(s>=0 && o>=0 && s+o>0 && s+o<1)) model=false;
    }
    for(int i=0;i<Size;++i)out[i]=0;
    const bool hasRoi=roi.fits(p.width,p.height) && roi.x>=image.x && roi.y>=image.y &&
        roi.x+roi.w<=image.x+image.w && roi.y+roi.h<=image.y+image.h;
    int hist[512]={},black=0,low=0,zero=0,usable=0;
    float mean=0,info=0,raw=0,noise=0,corrected=0,fx=0,fy=0,mx=0,my=0;
    int filters=0,detailHits=0;
    Region regions[4]; // global, central, remainder, explicit region
    for(int t=0;t<Global+(hasRoi?Subject:0);t++){
        const bool local=t>=Global;
        const int n=local?t-Global:t,cols=local?4:8,rows=local?3:6;
        Rect r=local?roi:image;
        const int u=n%cols,v=n/cols;
        const int ox=r.x+origin(r.w,u,cols,3*v+1), oy=r.y+origin(r.h,v,rows,5*u+4);
        float a[4][Cells],var[4][Cells],quant[4];
        float* patch=out+Summary+t*Patch;
        int tileSat=0;
        for(int j=0;j<Cells;j++){
            int clipped=0;
            for(int site=0;site<4;site++){
                const int x=ox+2*(j%Side)+(site&1),y=oy+2*(j/Side)+(site>>1);
                const int mosaic=((x&1)|((y&1)<<1))^phase;
                const int ch=mosaic^cfa;
                const int code=p.read(x,y);
                const float range=white-cal[mosaic];
                // Keep signed differences for structural filters and empirical
                // noise. Photometry, motion and shot noise require bounded signal.
                a[ch][j]=(code-cal[mosaic])/range;
                const float value=unit(a[ch][j]);
                quant[ch]=1.f/(12*range*range);
                const bool sat=code>=white-1;
                clipped+=sat;
                detailHits+=code>=white;
                var[ch][j]=sat?100.f:0.f;
                if(!local){
                    ++hist[int(value*511+0.5f)];
                    mean+=value;
                    black+=code<=cal[mosaic]; zero+=code==0;
                    usable+=!sat && code>cal[mosaic];
                }
            }
            tileSat+=clipped;
            patch[j]=(unit(a[1][j])+unit(a[2][j]))*0.5f;
        }
        float tileInfo=0,greenVariance=0;
        Detail d;
        for(int ch=0;ch<4;ch++){
            const float empirical=model?0:fallbackVariance(a[ch]);
            for(int j=0;j<Cells;j++){
                const float value=unit(a[ch][j]);
                const float variance=hi(quant[ch],model?cal[4+ch*2]*value+cal[5+ch*2]:empirical);
                // Half response at SNR 3. No fixed midtone target.
                tileInfo+=sq(value)/(sq(value)+9*variance);
                if(!local) low+=sq(value)<9*variance;
                if(ch==1 || ch==2) greenVariance+=variance;
                if(var[ch][j]==0) var[ch][j]=variance;
            }
        }
        // Conservative bound for possibly correlated green channels.
        patch[Cells]=greenVariance/(2*Cells);
        for(int ch=0;ch<4;ch++)d.plane(a[ch],var[ch]);
        tileInfo/=4*Cells;
        const float clip=tileSat/(4.f*Cells);
        if(local){regions[3].add(d,clip,tileInfo);continue;}
        regions[0].add(d,clip,tileInfo);
        regions[u>=2 && u<6 && v>=1 && v<5?1:2].add(d,clip,tileInfo);
        info+=tileInfo;
        raw+=d.raw;noise+=d.noise;corrected+=d.fine;filters+=d.count;
        fx+=d.xFine;fy+=d.yFine;mx+=d.xMid;my+=d.yMid;
    }
    constexpr float count=4*Cells*Global;
    out[0]=model;out[1]=mean/count;out[2]=usable/count;out[3]=Cells*Global;
    if(filters){out[4]=raw/filters;out[5]=noise/filters;out[6]=hi(0,corrected)/filters;}
    out[7]=noise/(noise+hi(0,corrected)+1e-12f);
    out[9]=black/count;out[10]=low/count;
    out[11]=zero/count;out[13]=info/Global;
    out[14]=mx>0?unit(fx/mx):-1;out[15]=my>0?unit(fy/my):-1;
#ifdef __ANDROID__
    auto startHighlight=std::chrono::steady_clock::now();
#endif
    highlights(p,image,white,phase,cfa,out);
    out[Highlights+11]=detailHits; // presence only, never pooled with the global estimate
#ifdef __ANDROID__
    out[Highlights+10]=std::chrono::duration<float,std::milli>(
            std::chrono::steady_clock::now()-startHighlight).count();
#endif
    int ranks[]={1,10,50,90,99},idx=0,sum=0;
    for(int i=0;i<512 && idx<5;i++){
        sum+=hist[i];
        while(idx<5 && sum*100>=ranks[idx]*count)out[20+idx++]=i/511.f;
    }
    for(int i=0;i<4;i++)regions[i].store(out+32+12*i,model);
    return true;
}
// Two small patches of green Bayer cells, no warping or alignment of output pixels.
// ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â±2 cells is a search bound, not an extrapolation for larger displacements.
inline void motion(const float* a,const float* b,float* result) {
    for(int group=0;group<2;++group){
        float votes[25]={}, total=0; int valid=0;
        const int n=group?Subject:Global;
        for(int t=0;t<n;t++){
            const int pos=Summary+((group?Global:0)+t)*Patch;
            const float *u=a+pos,*v=b+pos;
            float best=-1,second=-1;int match=0;
            for(int k=0;k<25;k++){
                float sx=0,sy=0,xx=0,xy=0,yy=0;
                for(int y=0;y<5;y++)for(int x=0;x<5;x++){
                    float l=u[(y+2)*Side+x+2], r=v[(y+k/5)*Side+x+k%5];
                    sx+=l;sy+=r;xx+=l*l;xy+=l*r;yy+=r*r;
                }
                xx-=sx*sx/25;yy-=sy*sy/25;xy-=sx*sy/25;
                // Require spatial signal above noise and reject clipping/flicker.
                if(xx<=25*4*u[Cells] || yy<=25*4*v[Cells] || sx>=24 || sy>=24 ||
                   absf(sx-sy)>.15f*hi(sx,sy))continue;
                const float corr=unit(xy/root(xx*yy));
                if(corr>best){second=best;best=corr;match=k;}else second=hi(second,corr);
            }
            if(best<0.7f || second<0 || best-second<.05f) continue;
            const float weight=best*unit((best-second)/.25f);
            votes[match]+=weight;total+=weight;valid++;
        }
        int mode=0;for(int i=1;i<25;i++)if(votes[i]>votes[mode])mode=i;
        float* r=result+4*group;
        r[0]=valid>=3?votes[mode]/(total+2):0;
        r[1]=r[0]>0?2*(mode%5-2):0;r[2]=r[0]>0?2*(mode/5-2):0;
        r[3]=valid;
    }
}
} // namespace bncam::candidate
