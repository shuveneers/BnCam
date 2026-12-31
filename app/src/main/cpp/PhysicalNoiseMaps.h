#pragma once
#include <mutex>
#include <memory>
#include "RawCfaLevelMapping.h"
#include "SpectraNoisePropagation.h"

namespace bncam::physical {
using Cfa = std::array<double,4>;
using Vec = std::array<double,3>;
using Cov = spectra2::Covariance3;
using Route = spectra2::DemosaicModel;
using Record = std::array<float,4>;

// Sensor crop in unrotated mosaic order. R, Gr, Gb, B stay distinct even
// when the crop has exchanged the even and odd green rows.
struct RawTile {
    Cfa sensor{}, visible{}; // normalized sensor variance, then after LSC
    double confidence=0;
    bool calibrated=false;
};
struct RawMap {
    int width,height,pattern,cols,rows;
    std::vector<RawTile> tiles;
};
inline bool validVariance(double v) {
    return std::isfinite(v) && v>=0 && v<=std::numeric_limits<float>::max();
}

inline Vec tap(int pattern,int phase,int x,int y,bool mhc) {
    int plane=raw::canonicalPlaneAtMosaicSite(pattern,phase&1,phase>>1);
    int ax=std::abs(x),ay=std::abs(y);
    bool c=ax+ay==0,a=ax+ay==1,d=ax==1&&ay==1,t=(ax==2&&ay==0)||(ay==2&&ax==0);
    if(plane==0||plane==3) {
        double g=a?.25:mhc?(c?.5:t?-.125:0):0;
        double o=d?.25:mhc?(c?.75:t?-.1875:0):0;
        return plane==0?Vec{double(c),g,o}:Vec{o,g,double(c)};
    }
    auto interpolate=[&](int along,int across) {
        if(along==1&&across==0)return .5;
        if(!mhc)return 0.;
        return c?.625:d|| (along==2&&across==0)?-.125:
                (across==2&&along==0)?.0625:0.;
    };
    double h=interpolate(ax,ay),v=interpolate(ay,ax);
    return plane==1?Vec{h,double(c),v}:Vec{v,double(c),h};
}

// Each coefficient is the outer product of two taps addressing the SAME
// photosite. Negative lags use the transposed block at the other phase.
struct Overlap {
    std::array<Cov,4> byPlane{};
    Cov apply(const Cfa& variance) const {
        Cov out;
        for(int p=0;p<4;p++)for(int k=0;k<9;k++)
            out.values[k]+=byPlane[p].values[k]*variance[p];
        return out;
    }
};
inline Overlap overlap(int pattern,int phase,int dx,int dy,bool mhc) {
    Overlap out;
    int other=phase^(dx&1)^((dy&1)<<1);
    for(int y=-2;y<=2;y++)for(int x=-2;x<=2;x++) {
        Vec a=tap(pattern,phase,x,y,mhc),b=tap(pattern,other,x-dx,y-dy,mhc);
        auto& m=out.byPlane[raw::canonicalPlaneAtMosaicSite(pattern,(phase&1)+x,(phase>>1)+y)];
        for(int i=0;i<3;i++)for(int j=0;j<3;j++)m.at(i,j)+=a[i]*b[j];
    }
    return out;
}
inline double project(const Cov& c,const Vec& a,const Vec& b) {
    double v=0;
    for(int i=0;i<3;i++)for(int j=0;j<3;j++)v+=a[i]*c.at(i,j)*b[j];
    return v;
}
constexpr Vec Y{.2126,.7152,.0722};
constexpr int dx[4]={1,0,1,1},dy[4]={0,1,1,-1};
// Sum each CFA impulse over a block and its transposed synthesis filter.
// H maps the full image to a coarse node or a Laplacian coefficient. For
// dyadic cells >=4 all phases of the interpolator are mirror-equivalent.
inline Overlap pyramidEnergy(int pattern,bool mhc,int side,bool detail) {
    Overlap out;
    // At an even child, interpolation weights of the two parent cells are
    // 1/4 and 3/4. Both are 2x2 means of children.
    auto weight=[&](int i) {
        return i< -2*side||i>=2*side?0.:i<0?.125:.375;
    };
    int begin=detail?-2*side:0,end=detail?2*side:side;
    for(int y=begin-2;y<end+2;y++)for(int x=begin-2;x<end+2;x++){
        Vec a{};
        for(int j=y-2;j<=y+2;j++)for(int i=x-2;i<=x+2;i++){
            double w=(i>=0&&i<side&&j>=0&&j<side?1.:0.)-(detail?weight(i)*weight(j):0.);
            if(w==0.)continue;
            Vec v=tap(pattern,(i&1)+2*(j&1),x-i,y-j,mhc);
            for(int c=0;c<3;c++)a[c]+=w*v[c]/(side*side);
        }
        auto& m=out.byPlane[raw::canonicalPlaneAtMosaicSite(pattern,x,y)];
        for(int i=0;i<3;i++)for(int j=0;j<3;j++)m.at(i,j)+=a[i]*a[j];
    }
    return out;
}
struct Kernels {
    Overlap octave[3],detail[3],highPass[4];
    Cov expectedHighPass(const Cfa& variance,int stride)const{
        // Compact observations start at (2,2). An even stride samples
        // just phase zero. An odd stride visits all four phases.
        if(!(stride&1))return highPass[0].apply(variance);
        Cov c{};
        for(auto& h:highPass){
            auto v=h.apply(variance);
            for(int i=0;i<9;i++)c.values[i]+=.25*v.values[i];
        }
        return c;
    }
    Overlap center[4],lag[4][3][4]; // phase, distance 1/2/4, direction
    Overlap box[2]; // phase-aligned 2x2 and 4x4 means for residual chroma
    Overlap pair; // mean off-diagonal covariance in the 5x5 support
    Kernels(int pattern,bool mhc) {
        for(int level=0;level<3;level++){
            octave[level]=pyramidEnergy(pattern,mhc,4<<level,false);
            detail[level]=pyramidEnergy(pattern,mhc,4<<level,true);
        }
        // Sum taps before squaring to include every within-box covariance.
        for(int level=0;level<2;level++){
            int side=2<<level;
            for(int y=-2;y<side+2;y++)for(int x=-2;x<side+2;x++){
                Vec mean{};
                for(int j=0;j<side;j++)for(int i=0;i<side;i++){
                    auto a=tap(pattern,(i&1)+2*(j&1),x-i,y-j,mhc);
                    for(int c=0;c<3;c++)mean[c]+=a[c]/(side*side);
                }
                auto& v=box[level].byPlane[raw::canonicalPlaneAtMosaicSite(pattern,x,y)];
                for(int i=0;i<3;i++)for(int j=0;j<3;j++)v.at(i,j)+=mean[i]*mean[j];
            }
        }
        for(int p=0;p<4;p++) {
            center[p]=overlap(pattern,p,0,0,mhc);
            // Compose the observer cross with the reconstruction impulses
            // before squaring. Shared sensels include negative MHC lobes.
            for(int y=-3;y<=3;y++)for(int x=-3;x<=3;x++){
                Vec a=tap(pattern,p,x,y,mhc);
                for(int d:{-1,1}){
                    auto h=tap(pattern,p^1,x-d,y,mhc),v=tap(pattern,p^2,x,y-d,mhc);
                    for(int i=0;i<3;i++)a[i]-=.25*(h[i]+v[i]);
                }
                auto& m=highPass[p].byPlane[raw::canonicalPlaneAtMosaicSite(pattern,(p&1)+x,(p>>1)+y)];
                for(int i=0;i<3;i++)for(int j=0;j<3;j++)m.at(i,j)+=a[i]*a[j];
            }
            for(int r=0;r<3;r++)for(int d=0;d<4;d++)
                lag[p][r][d]=overlap(pattern,p,dx[d]*(1<<r),dy[d]*(1<<r),mhc);
            for(int j=-4;j<=4;j++)for(int i=-4;i<=4;i++)if(i||j) {
                auto k=overlap(pattern,p,i,j,mhc);
                double w=(5-std::abs(i))*(5-std::abs(j))/(4.*25*24);
                for(int c=0;c<4;c++)for(int n=0;n<9;n++)
                    pair.byPlane[c].values[n]+=w*k.byPlane[c].values[n];
            }
        }
    }
};
// Generate once per actual reconstruction and CFA, not per shutter.
inline const Kernels* fixedKernels(int pattern,bool mhc){
    static std::array<std::once_flag,8> ready;
    static std::array<std::unique_ptr<const Kernels>,8> cache;
    int k=raw::sanitizeCfaPattern(pattern)+4*int(mhc);
    std::call_once(ready[k],[&]{cache[k]=std::make_unique<const Kernels>(pattern,mhc);});
    return cache[k].get();
}

struct DemosaicTile {
    Cov rgb{},pair{};
    Cfa input{};
    double confidence=0;
    bool fixed=false;
};
struct DemosaicMap {
    int cols=0,rows=0;
    std::vector<DemosaicTile> tiles;
    Cov mean{};
    void add(const Cfa& v,const Kernels* kernels,Route route,double confidence,
             double malvarWeight=-1) {
        DemosaicTile t;
        t.input=v;
        if(!std::all_of(v.begin(),v.end(),validVariance)||!(confidence>0&&confidence<=1)){
            tiles.push_back({});
            return;
        }
        t.confidence=confidence;
        if(kernels) {
            t.fixed=true;
            for(const auto& center:kernels->center) {
                auto c=center.apply(v);
                for(int i=0;i<9;i++)t.rgb.values[i]+=.25*c.values[i];
            }
            t.pair=kernels->pair.apply(v);
        } else {
            // Calibrated energy proxy only. Hybrid candidates see the same RAW:
            // blend the amplitudes BEFORE the congruence, retaining cross terms.
            auto a=spectra2::demosaicNoiseTransferMatrix(route);
            if(malvarWeight>=0) {
                auto m=spectra2::demosaicNoiseTransferMatrix(Route::Malvar2004);
                auto b=spectra2::demosaicNoiseTransferMatrix(Route::AmazeInspired);
                for(int k=0;k<9;k++)a[k]=malvarWeight*m[k]+(1-malvarWeight)*b[k];
            }
            t.rgb=spectra2::multiply(a,spectra2::diagonalCovariance(v[0],.5*(v[1]+v[2]),v[3]));
        }
        for(int k=0;k<9;k++)mean.values[k]+=t.rgb.values[k]/(cols*rows);
        tiles.push_back(t);
    }
};

// Binding 5, std430 vec4 records. Camera Y, then WB/CCM opponent covariance.
// Interpolate absolute covariance blocks (convex, hence PSD), never sigma.
struct PackedTile {
    Record chroma{}; // Y, RG, BG, Cov(RG,BG), all in analysis domain
    Record info{};   // pair correlations after whitening, luma/chroma trust
    Record luma{};   // camera Y by mosaic phase
    Record residual[4][2]{}; // phase, radius, H/V/D+/D-
    Record box{-1,-1,-1,-1}; // RG/BG variance of each box, -1 if unavailable
    Record low[3]{},band[3]{}; // camera Y, CCM R-G, B-G, RG/BG covariance
    Record spatial{}; // independent high-pass consistency by axis, fixed-kernel flag
};
static_assert(sizeof(PackedTile)==19*sizeof(Record));
struct Maps {
    int cols=0,rows=0;
    std::vector<PackedTile> tiles;
    float peakRG=0,peakBG=0;
    void build(const DemosaicMap& field,const Kernels* kernels,const std::array<float,9>& a) {
        cols=field.cols;rows=field.rows;tiles.resize(field.tiles.size());peakRG=peakBG=0;
        Vec y{},r{},b{};
        for(int i=0;i<3;i++) {
            y[i]=Y[0]*a[i]+Y[1]*a[i+3]+Y[2]*a[i+6];
            r[i]=a[i]-a[i+3]; b[i]=a[i+6]-a[i+3];
        }
        for(size_t k=0;k<tiles.size();k++) {
            const auto& t=field.tiles[k];
            auto& out=tiles[k];out={};
            double vr=project(t.rgb,r,r),vb=project(t.rgb,b,b),cross=project(t.rgb,r,b);
            double vy=project(t.rgb,y,y);
            if(validVariance(vr)&&validVariance(vb)&&validVariance(vy)&&std::isfinite(cross)) {
                double bound=std::sqrt(vr*vb);
                out.chroma={float(vy),float(vr),float(vb),float(std::clamp(cross,-bound,bound))};
                out.info[3]=float(t.confidence);
                peakRG=std::max(peakRG,float(vr));
                peakBG=std::max(peakBG,float(vb));
                if(t.fixed){
                    for(int level=0;level<2;level++){
                        Cov avg=kernels->box[level].apply(t.input);
                        double red=project(avg,r,r),blue=project(avg,b,b);
                        if(validVariance(red)&&validVariance(blue)){
                            out.box[2*level]=float(red);out.box[2*level+1]=float(blue);
                        }
                    }
                }
                // Exchangeable projection of the 25x25 covariance. Exact mean
                // variance for uniform weights, PSD approximation for edge weights.
                if(t.fixed&&vr>0) {
                    Vec innovation=b;
                    for(int i=0;i<3;i++)innovation[i]-=cross/vr*r[i];
                    auto rho=[&](const Vec& w) {
                        double u=project(t.rgb,w,w);
                        return u>0?float(std::clamp(project(t.pair,w,w)/u,-1./24,1.)):0.f;
                    };
                    out.info[0]=rho(r);out.info[1]=rho(innovation);
                }
            }
            for(int level=0;level<3;level++){
                auto axes=[&](const Cov& c,double scale){
                    double l=scale*project(c,Y,Y),u=scale*project(c,r,r),v=scale*project(c,b,b);
                    double cross=scale*project(c,r,b);
                    if(!validVariance(l)||!validVariance(u)||!validVariance(v)||!std::isfinite(cross))
                        return Record{};
                    double bound=std::sqrt(u*v);
                    return Record{float(l),float(u),float(v),float(std::clamp(cross,-bound,bound))};
                };
                if(t.fixed){
                    out.low[level]=axes(kernels->octave[level].apply(t.input),1.);
                    out.band[level]=axes(kernels->detail[level].apply(t.input),1.);
                }else{
                    // Unit-DC demosaic cannot turn correlated pixels into new CFA samples.
                    // An s*s footprint contains s*s/4 independent red and blue measurements,
                    // and two green planes with half weight each. Approximate the adaptive
                    // kernel at DC for both camera luma and colour differences.
                    const int side=4<<level;
                    const double invArea=1./(side*side);
                    const auto dc=spectra2::diagonalCovariance(4*t.input[0],
                            t.input[1]+t.input[2],4*t.input[3]);
                    constexpr double detailEnergy=1.-18./64.+100./1024.;
                    out.low[level]=axes(dc,invArea);
                    out.band[level]=axes(dc,detailEnergy*invArea);
                }
            }
            out.spatial[3]=t.fixed?1.f:0.f;
            out.info[2]=float(t.confidence);
            for(int p=0;p<4;p++) {
                Cov center=t.fixed?kernels->center[p].apply(t.input):t.rgb;
                double v=project(center,Y,Y);
                if(!validVariance(v)){out.info[2]=0;continue;}
                out.luma[p]=float(v);
                for(int band=0;band<2;band++)for(int dir=0;dir<4;dir++) {
                    double noise=1.5*v;
                    if(t.fixed) {
                        int q=p^(band?0:((dx[dir]&1)|((dy[dir]&1)<<1)));
                        auto lag=[&](int phase,int distance) {
                            return project(kernels->lag[phase][distance][dir].apply(t.input),Y,Y);
                        };
                        // Both neighbours have phase q. The left-to-centre
                        // covariance starts at q, the centre-to-right at p.
                        noise=v+.5*project(kernels->center[q].apply(t.input),Y,Y)
                            -lag(q,band)-lag(p,band)+.5*lag(q,band+1);
                    }
                    if(validVariance(noise))out.residual[p][band][dir]=float(noise);
                }
            }
        }
    }
    template<class Get> Record sample(int x,int y,int w,int h,Get get) const {
        float gx=std::clamp((std::clamp(x,0,w-1)+.5f)*cols/w-.5f,0.f,float(cols-1));
        float gy=std::clamp((std::clamp(y,0,h-1)+.5f)*rows/h-.5f,0.f,float(rows-1));
        Record out{};
        for(int j=0;j<2;j++)for(int i=0;i<2;i++){
            const auto& t=tiles[std::min(int(gy)+j,rows-1)*cols+std::min(int(gx)+i,cols-1)];
            float weight=(i?gx-int(gx):1-(gx-int(gx)))*(j?gy-int(gy):1-(gy-int(gy)));
            auto v=get(t);
            for(int a=0;a<4;a++)out[a]+=weight*v[a];
        }
        return out;
    }
};
struct View {
    const Maps* maps=nullptr;
    int width=0,height=0;
    template<class Get> Record at(int x,int y,Get get)const{
        return maps->sample(x,y,width,height,get);
    }
    Record chroma(int x,int y)const{return at(x,y,[](auto& t){return t.chroma;});}
    Record info(int x,int y)const{return at(x,y,[](auto& t){return t.info;});}
};
} // namespace bncam::physical
