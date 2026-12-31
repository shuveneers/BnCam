#pragma once
#include "SpectraNoisePropagation.h"
#include "PhysicalNoiseAuthority.h"
#include "PhysicalNoiseMaps.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>

#include "vulkan/shaders/ResidualDetail.glsl"
namespace bncam::chroma {
#if defined(BNCAM_ENABLE_GPU_BENCHMARKS) && BNCAM_ENABLE_GPU_BENCHMARKS
// Process/thread-local test harness only; absent from release builds and profiles.
enum class DiagnosticMode { Production, Baseline04, Bypass };
extern thread_local DiagnosticMode diagnosticMode;
#endif
// No Spectra/demosaic/ISO switch belongs in this contract. Covariance is already
// propagated through the selected reconstruction and actual RAW exposure gains.
struct ResidualLevels {
    int red=0,blue=0;
    int dispatches()const{return std::max(red,blue);}
};
struct Model {
    float y = 0, rg = 0, bg = 0, cross = 0;
    // Optional exact WB/CCM analysis domain. Identity is the synthetic/oracle default.
    std::array<float,9> transform{1,0,0,0,1,0,0,0,1};
    std::array<float,9> inverse{1,0,0,0,1,0,0,0,1};
    bool colorDomain = false;
    // Estimate visible residual pressure in linear opponent units.
    ResidualLevels residualLevels(int w,int h,const physical::Maps* field)const{
        if(!valid()||w<32||h<32||!field)return {};
        auto count=[&](float v){
            if(!std::isfinite(v))return 0;
            // Keep a full parent and both neighbours. One extra octave needs
            // four times the input variance for equal visible noise.
            int levels=0;
            for(int side : {4,8,16}) {
                if(w<4*side||h<4*side||v<side*side*1.25e-7f)break;
                ++levels;
            }
            return levels;
        };
        return {count(field->peakRG),count(field->peakBG)};
    }
    bool adaptiveSpatialNoise = false;
    bool protectCoherentDetail = false;
    bool valid() const {
        return std::isfinite(y) && std::isfinite(rg) && std::isfinite(bg) &&
               std::isfinite(cross) && y > 0 && rg > 0 && bg > 0 &&
               std::abs(cross) <= (std::sqrt(rg) * std::sqrt(bg)) * 1.00001f;
    }
};
inline Model fromNoiseState(const spectra2::NoiseState& n, bool physicalAvailable) {
    if (!physicalAvailable || !(n.confidence > 0)) return {};
    Model m{float(n.varianceY), float(n.varianceRG), float(n.varianceBG), float(n.covarianceRgBg)};
    return m.valid() ? m : Model{};
}
using Pixel = std::array<float, 3>;
inline Pixel transformPixel(const std::array<float,9>& t, Pixel p) {
    return {t[0]*p[0]+t[1]*p[1]+t[2]*p[2],t[3]*p[0]+t[4]*p[1]+t[5]*p[2],
            t[6]*p[0]+t[7]*p[1]+t[8]*p[2]};
}
inline Model inColorDomain(Model original, const spectra2::NoiseState& input,
                           const std::array<float,9>& t, float varianceScale) {
    if(!original.valid()) return original;
    spectra2::Covariance3 tm; for(int i=0;i<9;++i) tm.values[i]=t[i];
    const double det=spectra2::determinant(tm);
    if(!std::isfinite(det)||std::abs(det)<1e-6) return original;
    auto propagated=spectra2::propagateColourMatrix(input,tm.values,"CHROMA_ANALYSIS_WB_CCM");
    auto out=fromNoiseState(propagated,true);
    if(!out.valid()) return original;
    out.y*=varianceScale;out.rg*=varianceScale;out.bg*=varianceScale;out.cross*=varianceScale;
    if(!out.valid())return original;
    out.transform=t;out.colorDomain=true;
    out.inverse={float((t[4]*t[8]-t[5]*t[7])/det),float((t[2]*t[7]-t[1]*t[8])/det),float((t[1]*t[5]-t[2]*t[4])/det),
        float((t[5]*t[6]-t[3]*t[8])/det),float((t[0]*t[8]-t[2]*t[6])/det),float((t[2]*t[3]-t[0]*t[5])/det),
        float((t[3]*t[7]-t[4]*t[6])/det),float((t[1]*t[6]-t[0]*t[7])/det),float((t[0]*t[4]-t[1]*t[3])/det)};
    return out;
}
inline Pixel opponent(Pixel p) {
    return {0.2126f*p[0] + 0.7152f*p[1] + 0.0722f*p[2], p[0]-p[1], p[2]-p[1]};
}
inline Pixel rgb(Pixel p) {
    float g = p[0] - 0.2126f*p[1] - 0.0722f*p[2];
    return {g+p[1], g, g+p[2]};
}
inline bool finite(Pixel p) {
    return std::isfinite(p[0]) && std::isfinite(p[1]) && std::isfinite(p[2]);
}
// Preserve the original linear Y response of camera-space luma corrections.
// A common sensor offset is usually not neutral after the actual WB/CCM.
inline Pixel compose(const Model& model,Pixel postChroma,Pixel filtered,Pixel lift) {
    Pixel change{};
    for(int k=0;k<3;++k)change[k]=filtered[k]-postChroma[k]+lift[0];
    const float y=opponent(transformPixel(model.transform,change))[0];
    auto delta=transformPixel(model.inverse,rgb({y,lift[1],lift[2]}));
    for(int k=0;k<3;k++)delta[k]+=postChroma[k];
    return finite(delta)?delta:filtered;
}
// Frozen-weight covariance counterpart of compose(), in camera coordinates.
// The chroma attenuation is accounted for separately, after colour projection.
inline std::array<double,9> lumaJacobian(const Model& model,double gain) {
    const auto axis=transformPixel(model.inverse,{1.f,1.f,1.f});
    const double response=opponent(transformPixel(model.transform,{1.f,1.f,1.f}))[0];
    std::array<double,9> j{};
    for(int r=0;r<3;r++)for(int c=0;c<3;c++)
        j[3*r+c]=(r==c?1.:0.)+(gain-1.)*axis[r]*response*physical::Y[c];
    return j;
}
struct Result { Pixel pixel; float hf=0, lf=0; float redGain=0,blueGain=0; };
// Directional repeatability on the EXISTING 5x5 support. Five parallel
// residuals fit at axial spacings 1/2; three fit at diagonal spacing 1.
// Per whitened chroma component, mean^2/Var(mean) follows F(1,N-1)
// under iid Gaussian noise. Upper .001/12 quantiles bound twelve tests'
// nominal family false-alarm rate to 0.1% (Bonferroni). Spatially correlated
// demosaic noise is tested separately; that nominal iid bound is not claimed
// for reconstructed pixels. Protect each component separately so evidence
// in R-G cannot disable suppression of unrelated B-G noise.
inline std::array<float,2> coherentDetail(const std::array<std::array<float,2>,25>& patch,
                                         const std::array<float,25>& variance,
                                         const std::array<float,25>& luminance) {
    std::array<float,2> protection{};float lumaProtection=0;
    const int along[4]={5,1,6,4},across[4]={1,5,4,6};
    for(int axis=0;axis<4;++axis) {
        const int half=axis<2?2:1,count=2*half+1;
        const float critical=axis<2?264.99796f:11998.5f;
        for(int radius=1;radius<=(axis<2?2:1);++radius) {
            std::array<float,3> mean{},scatter{};
            int samples=0;
            for(int k=-half;k<=half;++k) {
                int c=12+k*along[axis],a=c-radius*across[axis],b=c+radius*across[axis];
                float n=variance[c]+.25f*(variance[a]+variance[b]);
                if(!(n>0)||!std::isfinite(n))return {};
                ++samples;
                for(int channel=0;channel<3;++channel) {
                    float d=channel<2?(patch[c][channel]-.5f*(patch[a][channel]+patch[b][channel]))/std::sqrt(n):
                            (luminance[c]-.5f*(luminance[a]+luminance[b]))/std::sqrt(n);
                    float delta=d-mean[channel];mean[channel]+=delta/samples;
                    scatter[channel]+=delta*(d-mean[channel]);
                }
            }
            std::array<float,3> evidence{};
            for(int channel=0;channel<3;++channel) {
                float signal=mean[channel]*mean[channel];
                float meanVariance=std::max(0.f,scatter[channel])/(count*(count-1));
                evidence[channel]=signal>1e-10f?std::max(0.f,(signal-critical*meanVariance)/(signal+critical*meanVariance)):0;
            }
            // Coherent demosaic false colour can follow an achromatic line.
            // Do not rescue chroma when the same stencil has coherent Y: that
            // ambiguity needs CFA evidence rather than a chroma-only guess.
            for(int channel=0;channel<2;++channel)
                protection[channel]=std::max(protection[channel],evidence[channel]);
            lumaProtection=std::max(lumaProtection,evidence[2]);
            if(axis<2)for(int phase=0;phase<2;++phase) {
                // Bayer reconstruction is 2x2-periodic. A luma feature can have
                // different residuals on alternating rows/columns; test each
                // parity too so that variation cannot hide coherent false colour.
                float meanY=0,scatterY=0;int n=0;
                for(int k=-2+phase;k<=2;k+=2) {
                    int c=12+k*along[axis],a=c-radius*across[axis],b=c+radius*across[axis];
                    float d=luminance[c]-.5f*(luminance[a]+luminance[b]);
                    float delta=d-meanY;meanY+=delta/++n;scatterY+=delta*(d-meanY);
                }
                float signal=meanY*meanY,noise=std::max(0.f,scatterY)/(n*(n-1));
                float threshold=n==3?11998.5f:58361000.f;
                float e=signal>1e-10f?std::max(0.f,(signal-threshold*noise)/(signal+threshold*noise)):0;
                lumaProtection=std::max(lumaProtection,e);
            }
        }
    }
    for(auto& value:protection)value*=1-lumaProtection;
    return protection;
}
// read(x,y) is immutable POST_DEMOSAIC_LINEAR_RGB; shape(x,y) is the existing
// local/mean physical sigma ratio (including LSC), or unity when unavailable.
template<class Read, class Shape>
Result filter(int x, int y, Model m, Read read, Shape shape, bool interior=true, physical::View field={}) {
    Pixel in = read(x,y);
    if (!m.valid() || !finite(in)) return {in};
    // A single estimator in the linearly transformed domain; return its correction
    // through the inverse transform so the established colour owner still runs once.
    auto analyse=[&](int xx,int yy) {auto p=read(xx,yy);return opponent(m.colorDomain?transformPixel(m.transform,p):p);};
    Pixel p=analyse(x,y);
    physical::Record info{0,0,1,1};
    float s=1;
    if(field.maps) {
        auto local=field.chroma(x,y);
        info=field.info(x,y);
        m.y=local[0];m.rg=local[1];m.bg=local[2];m.cross=local[3];
        if(!m.valid()||!(info[3]>0))return {in};
    } else {s=shape(x,y);s*=s;}
    if (!(s > 0) || !std::isfinite(s)) return {in};
    const float sr=std::sqrt(m.rg*s), sb=std::sqrt(m.bg*s);
    const float rho=std::clamp(m.cross/std::sqrt(m.rg*m.bg),-.99999f,.99999f);
    const float tail=std::sqrt(1-rho*rho);
    float sumR=0,sumB=0,rr=0,bb=0,rb=0,weight=0,weight2=0;
    Pixel first{},second{},amplitude{};
    std::array<std::array<float,2>,25> patch{};
    std::array<float,25> patchVariance{},patchY{};
    for(int dy=-2;dy<=2;++dy) for(int dx=-2;dx<=2;++dx) {
        auto q=analyse(x+dx,y+dy);
        if(!finite(q)) {if(m.protectCoherentDetail&&interior)return {in};continue;}
        float ns=field.maps?1.f:shape(x+dx,y+dy);
        auto local=field.maps?field.chroma(x+dx,y+dy):
            physical::Record{m.y*ns*ns,m.rg*ns*ns,m.bg*ns*ns,m.cross*ns*ns};
        if(!(ns>0)||!(local[0]>0))return {in};
        float dyv=q[0]-p[0],w=std::exp(-dyv*dyv/(4*(m.y*s+local[0])));
        float u=(q[1]-p[1])/sr,v=((q[2]-p[2])/sb-rho*u)/tail;
        if(m.protectCoherentDetail && interior) {
            int i=(dy+2)*5+dx+2;patch[i]={u,v};patchVariance[i]=local[0]/(m.y*s);
            patchY[i]=dyv/std::sqrt(m.y*s);
        }
        sumR+=w*u;sumB+=w*v;rr+=w*u*u;bb+=w*v*v;rb+=w*u*v;weight+=w;weight2+=w*w;
        // Neighbour covariance in the centre's whitened axes.
        float ur=local[1]/(sr*sr);
        float ub=(local[2]/(sb*sb)-2*rho*local[3]/(sr*sb)+rho*rho*ur)/(tail*tail);
        for(int j=0;j<2;j++) {
            float n=std::max(0.f,j?ub:ur);
            first[j]+=w*n;second[j]+=w*w*n;amplitude[j]+=w*std::sqrt(n);
        }
    }
    if(!(weight>1.001f))return {in};
    float mr=sumR/weight,mb=sumB/weight;
    float correction=weight*weight/std::max(1e-6f,weight*weight-weight2);
    float a=std::max(0.f,(rr/weight-mr*mr)*correction);
    float d=std::max(0.f,(bb/weight-mb*mb)*correction);
    float b=(rb/weight-mr*mb)*correction;
    if (m.adaptiveSpatialNoise) {
        float expected[2];
        for(int j=0;j<2;j++) {
            float rhoPair=interior?info[j]:0.f;
            float meanNumerator=second[j]+rhoPair*(amplitude[j]*amplitude[j]-second[j]);
            expected[j]=(weight*first[j]-meanNumerator)/(weight*weight-weight2);
            if(!(expected[j]>0)||!std::isfinite(expected[j]))return {in};
        }
        a/=expected[0];d/=expected[1];b/=std::sqrt(expected[0]*expected[1]);
    }
    float gap=std::sqrt((a-d)*(a-d)+4*b*b);
    float lo=std::max(0.f,.5f*(a+d-gap)),hi=.5f*(a+d+gap);
    float sl=field.maps?residual::mappedEigenRemoval(lo):residual::eigenRemoval(lo);
    float sh=field.maps?residual::mappedEigenRemoval(hi):residual::eigenRemoval(hi);
    float dr=sl*mr,db=sl*mb;
    if(gap>1e-5f){float k=(sh-sl)/gap;dr+=k*((a-lo)*mr+b*mb);db+=k*(b*mr+(d-lo)*mb);}
    float trust=field.maps?residual::localChromaTrust(info[3],hi,weight,weight2):1.f;
    float conditional=sb*sb*tail*tail;
    float authority=residual::chromaBudget(sr*sr,p[0],hi,mr,trust);
    float blue=residual::chromaBudget(conditional,p[0],hi,mb,trust);
    float redFactor=1.f,blueFactor=1.f;
    if(m.protectCoherentDetail && interior) {
        auto protection=coherentDetail(patch,patchVariance,patchY);
        redFactor=1-protection[0];blueFactor=1-protection[1];
    }
    if(field.maps){
        float confidence=std::sqrt(std::clamp(trust,0.f,1.f));
        redFactor*=confidence*m.rg/(m.rg+1.e-7f);
        blueFactor*=confidence*conditional/(conditional+1.e-7f);
    }
    dr*=redFactor;db*=blueFactor;
    float cr=p[1]+authority*sr*dr,cb=p[2]+sb*(authority*rho*dr+blue*tail*db);
    Pixel delta=rgb({0,cr-p[1],cb-p[2]});
    if(m.colorDomain)delta=transformPixel(m.inverse,delta);
    Pixel out{in[0]+delta[0],in[1]+delta[1],in[2]+delta[2]};
    return finite(out)?Result{out,authority,0,authority*redFactor*sh,blue*blueFactor*sh}:Result{in};
}
// Float32 acceptance on normalized linear RGB (including values up to 4).
// Eight float epsilons per unit magnitude; relative edge/HF tolerance 2e-5.
constexpr double kLumaTolerance = 8.0 * 1.1920928955078125e-7;
constexpr double kDetailRatioTolerance = 2e-5;
inline bool detailAccepted(double maxError, double magnitude, double edgeRatio, double hfRatio) {
    return std::isfinite(maxError) && std::isfinite(edgeRatio) && std::isfinite(hfRatio) &&
           maxError <= kLumaTolerance*std::max(1.0,magnitude) &&
           std::abs(edgeRatio-1) <= kDetailRatioTolerance &&
           std::abs(hfRatio-1) <= kDetailRatioTolerance;
}
} // namespace bncam::chroma
