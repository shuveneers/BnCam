#include "SoftHighlightTone.h"
#include "PhysicalAwbEstimator.h"
#include "PhotographicProfile.h"
#include "vulkan/shaders/RawBaselineColor.glsl"
#include "Unrestricted.h"
#include "Confidence.h"
using namespace bncam;
using namespace bncam::tone;
using highlight::Rgb;
#if defined(_WIN32)
#define LAB extern "C" __declspec(dllexport)
#else
#define LAB extern "C"
#endif
#include "SrgbByteLut.h"
LAB void srgb(float* dst){
    const auto& lut=color::srgbByteLut();std::copy(lut.begin(),lut.end(),dst);
}
#include "FastLocalLaplacianPolicy.h"
LAB void local(const float* x,float* dst){
    auto p=resolveFastLocalLaplacianPlan({x[0],x[1],x[2],x[3],x[4],x[5],x[6],x[7],x[8]>0,x[9]>0,x[10]>0});
    dst[0]=p.enabled?p.strength:0;dst[1]=0;dst[2]=p.maxLiftEv;dst[3]=p.maxCompressEv;
    dst[4]=p.edgeStopEv;dst[5]=p.refinement;dst[6]=p.physicalNoiseSigmaY;
}
LAB void plan(const float* p,float* dest){
    auto v=photo::make(p);std::copy(v.begin(),v.end(),dest);
}
LAB void reserve(int n,const float* p,float* dst){
    for(int i=0;i<n;++i,p+=3) dst[i]=rawSceneReserve(p[0],p[1],p[2]);
}
LAB void resolve_awb(int n,const float* pixels,const float* prior,int owner,float* dst){
    std::vector<awb::LinearOpponentSample> samples;
    for(int i=0;i<n;++i,pixels+=3)
        samples.push_back({rawY(pixels[0],pixels[1],pixels[2]),pixels[0]-pixels[1],
            pixels[2]-pixels[1],0,int(192LL*i/n)});
    std::array<double,3> gains{prior[0],prior[1],prior[2]};
    auto e=awb::resolve(samples,gains,0.001);
    dst[0]=e.dataAuthority;dst[1]=e.confidence;
    awb::applyOwner(e,awb::Owner(owner),gains);
    dst[2]=e.dataAuthority;
    for (int j=0;j<3;j++){dst[3+j]=e.finalGainsRgb[j];dst[6+j]=e.dataGainsRgb[j];}
}
// Matches the neutral-look IspCore order. Only lab switches may bypass a stage.
LAB void render(int n,const float* src,const float* controls,float sigma,float res,int flags,float* out){
    auto p=photo::make(controls);
    for(int i=0;i<n;++i,src+=3,out+=22){
        Rgb a{src[0],src[1],src[2]};
        float y=rawY(a.r,a.g,a.b);
        float sat=baseline::rawSceneSaturation(a.r,a.g,a.b);
        out[0]=baseline::rawSceneColorGain(a.r,a.g,a.b,y,sigma,sat,res);
        out[1]=out[0];
        out[2]=sat;
        float cone=out[3]=y>1e-12f?rawConeGain(a.r,a.g,a.b,y):0;
        out[4]=y>1e-12f?rawOpponentGain(y,rawShoulder(y,res),y+cone*(rawPeak(a.r,a.g,a.b,y)-y),res,cone*(std::max({a.r,a.g,a.b})-std::min({a.r,a.g,a.b}))):0;
        Rgb t=(flags&1)?a:softHighlightTone(a,res);
        float l=rawY(t.r,t.g,t.b);
        auto fn=baseline::rawSceneColorGain;
        float gain=out[5]=(flags&8)?1:fn(t.r,t.g,t.b,l,sigma,sat,res);
        Rgb c{};
        for(int j=0;j<3;j++) {out[6+j]=t[j];out[9+j]=c[j]=l+(t[j]-l)*gain;}
        auto d=(flags&16)?c:softHighlightGamut(c,t);
        out[21]=l>0&&l<1?rawOutputGain(c.r,c.g,c.b,l,rawOccupancy(t.r,t.g,t.b,l)):0;
        for(int j=0;j<3;j++) out[12+j]=d[j];
        photo::photoRawTone(p,d.r,d.g,d.b);
        for(int j=0;j<3;j++) out[15+j]=d[j];
        photo::linear(p,d.r,d.g,d.b,0,0,true);
        for(int j=0;j<3;j++) out[18+j]=d[j];
    }
}
#include <Tone5E.h>
#include "Color5E.h"
LAB void render5e(int n,const float* src,const float* controls,float sigma,float res,int flags,float* out){
    auto p=photo::make(controls);
    for(int i=0;i<n;++i,src+=3,out+=22){
        Rgb a{src[0],src[1],src[2]};
        float y=frozen::rawY(a.r,a.g,a.b);
        float sat=previous::rawSceneSaturation(a.r,a.g,a.b);
        out[0]=previous::rawSceneColorGain(a.r,a.g,a.b,y,sigma,sat);
        out[1]=unrestricted::rawSceneColorGain(a.r,a.g,a.b,y,sigma,sat);
        out[2]=sat;
        float cone=out[3]=y>1e-12f?frozen::rawConeGain(a.r,a.g,a.b,y):0;
        out[4]=y>1e-12f?frozen::rawOpponentGain(y,frozen::rawShoulder(y,res),y+cone*(frozen::rawPeak(a.r,a.g,a.b,y)-y),res):0;
        Rgb t=(flags&1)?a:frozen::softHighlightTone(a,res);
        float l=frozen::rawY(t.r,t.g,t.b);
        auto fn=(flags&2)?unrestricted::rawSceneColorGain:(flags&4)?confident::rawSceneColorGain:previous::rawSceneColorGain;
        float gain=out[5]=(flags&8)?1:fn(t.r,t.g,t.b,l,sigma,sat);
        Rgb c{};
        for(int j=0;j<3;j++) {out[6+j]=t[j];out[9+j]=c[j]=l+(t[j]-l)*gain;}
        auto d=(flags&16)?c:frozen::softHighlightGamut(c,t);
        out[21]=l>0&&l<1?frozen::rawOutputGain(c.r,c.g,c.b,l,frozen::rawOccupancy(t.r,t.g,t.b,l)):0;
        for(int j=0;j<3;j++) out[12+j]=d[j];
        photo::photoRawTone(p,d.r,d.g,d.b);
        for(int j=0;j<3;j++) out[15+j]=d[j];
        photo::linear(p,d.r,d.g,d.b,0,0,true);
        for(int j=0;j<3;j++) out[18+j]=d[j];
    }
}
#include "RawCameraColorProfileResolver.h"
#include "RawCameraDngForwardTransform.h"
#include "RawCameraAdaptiveColorAuthority.h"
#include "RawCameraHueSatMapColorDomain.h"
LAB void profile(int count,const float* profiles,const float* direct,const float* wb,int exact,int sensor,float* out){
    using namespace bncam::color;
    RawCameraProfileRegistrySnapshot registry{};
    for(int i=0;i<count;++i){
        RawCameraNativeHueSatProfile p;
        p.profileId=std::to_string(sensor==-4?0:i);
        p.bindingKey=p.profileId+"|fixture";
        p.sourcePriority=300;
        p.calibrationIlluminant1=int(*profiles++);
        p.calibrationIlluminant2=int(*profiles++);
        for(auto m : {&p.colorMatrix1,&p.colorMatrix2,&p.cameraCalibration1,&p.cameraCalibration2,
                      &p.forwardMatrix1,&p.forwardMatrix2,&p.discoveryEffectiveCcm}){
            std::copy_n(profiles,9,m->begin());profiles+=9;
        }
        std::copy_n(profiles,3,p.analogBalance.begin());profiles+=3;
        p.hasCameraCalibration1=p.hasForwardMatrix1=true;
        p.hasCameraCalibration2=p.hasColorMatrix2=p.hasForwardMatrix2=p.calibrationIlluminant2!=0;
        registry.profiles.push_back(p);
    }
    RawCameraColorProfileResolveRequest q{};
    q.bindingKey=sensor==-2?"":sensor==-3?"0|stale":std::to_string(sensor==-4?0:sensor)+"|fixture";
    std::copy_n(direct,9,q.currentEffectiveCcm.begin());
    std::copy_n(wb,3,q.currentWbRgb.begin());
    auto res=resolveRawCameraColorProfile(registry,q);
    out[0]=res.ready;out[1]=res.profileIndex<count?float(res.profileIndex):-1;
    out[2]=res.hueSatWeightFirst;out[3]=res.wbFitLogRmse;out[4]=res.sceneCctKelvin;
    if(!res.ready)return;
    auto d=resolveRawCameraDngForwardTransform({&registry.profiles[res.profileIndex],
        res.hueSatWeightFirst,res.hueSatWeightSecond,q.currentWbRgb});
    out[5]=d.ready;
    if(!d.ready)return;
    auto auth=resolveRawAdaptiveColorAuthority({exact!=0,true,false,q.currentEffectiveCcm,
        d.postWbToLinearSrgb,res.wbFitLogRmse});
    out[6]=auth.profileWeight;out[7]=auth.exactToProfileNeutralScale;
    std::copy_n(d.postWbToLinearSrgb.begin(),9,out+8);
    std::copy_n(auth.effectivePostWbMatrix.begin(),9,out+17);
    std::copy_n(d.cameraToXyzD50.begin(),9,out+26);
}
LAB void bradford(const float* from,const float* to,float* dst){
    auto m=color::rawCameraBradfordAdaptation({from[0],from[1],from[2]},{to[0],to[1],to[2]});
    std::copy_n(m.begin(),9,dst);
}

#include "SpectraNoisePropagation.h"
LAB void covariance(const double* matrix,const double* input,double* output){
    spectra2::NoiseState state{};
    std::copy_n(input,9,state.covariance.values.begin());
    std::array<double,9> t{};
    std::copy_n(matrix,9,t.begin());
    auto v=spectra2::propagateColourMatrix(state,t);
    std::copy_n(v.covariance.values.begin(),9,output);
}

#include "RawCameraDngIlluminantCalibration.h"
LAB float weight(int first,int second,int kelvin){
    return color::rawCameraResolveDngDualWeight(first,second,float(kelvin)).weightFirst;
}
LAB void authority(const float* direct,const float* profile,float fit,int flags,float* output){
    color::RawAdaptiveColorAuthorityInput a{};
    a.exactFramePairAvailable=(flags&1)!=0;
    a.calibratedProfileMatrixAvailable=(flags&2)!=0;
    a.pairedHueSatMapActive=(flags&4)!=0;
    a.profileWbFitLogRmse=fit;
    std::copy_n(direct,9,a.exactFramePostWbMatrix.begin());
    std::copy_n(profile,9,a.calibratedProfilePostWbMatrix.begin());
    auto v=color::resolveRawAdaptiveColorAuthority(a);
    output[0]=v.profileWeight;
    std::copy_n(v.effectivePostWbMatrix.begin(),9,output+1);
}

#include "PreviewColorNoise.h"
LAB void projectPreview(const float* terms, const float* wb,const float* matrix,float* result) {
    std::array<float,6> s{};
    std::array<float,3> g{};
    std::array<float,9> m{};
    std::copy_n(terms,6,s.begin());
    std::copy_n(wb,3,g.begin());
    std::copy_n(matrix,9,m.begin());
    auto v=bncam::baseline::previewColorNoise(s,g,m);
    std::copy_n(v.begin(),2,result);
}
