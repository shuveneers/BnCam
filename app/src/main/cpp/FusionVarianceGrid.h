#pragma once
#include "RawCfaLevelMapping.h"
#include "vulkan/shaders/RawStatistics.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace bncam {
// One staggered sample per 32x32 block, including partial edge blocks.
// Mirrored by raw_multiframe_fusion.comp. Coordinates are anchor crop pixels.
inline unsigned fusionCoord(unsigned block,unsigned extent){
    return statistics::momentAxis(block,extent);
}

// Five std430 vec4s. Sensor variances and differences are normalized to
// anchor exposure. Only contributions surviving the actual pixel gate enter.
struct FusionSample {
    float reference=0,weight=0,squared=0,accepted=0;
    float anchorVariance=0,independent=0,amplitude=0,correlation=0;
    float alignment=0,motion=0,visibility=0,trust=0;
    float delta=0,delta2=0,predicted=0,outputModel=0;

    float jpegFactor=1,jpegModel=0,padding[2]{};
    FusionSample forJpeg()const{
        FusionSample s=*this;
        if(!(jpegFactor>=0&&jpegFactor<1&&jpegModel>0&&weight>reference))return s;
        const float f=jpegFactor,a=reference;
        s.weight=a+f*(weight-a);
        s.squared=a*a+f*f*(squared-a*a);
        s.independent=a*a*anchorVariance+f*f*(independent-a*a*anchorVariance);
        float base=a*std::sqrt(anchorVariance);
        s.amplitude=base+f*(amplitude-base);
        s.correlation*=f;s.alignment*=f;s.motion*=f;s.visibility*=f;
        s.trust*=f;s.delta*=f;s.delta2*=f;s.predicted*=f;
        s.outputModel=jpegModel;
        s.jpegFactor=1;
        if(f==0)s.accepted=0;
        return s;
    }

    void start(float w,float v){
        *this=FusionSample{};
        reference=weight=w;squared=w*w;
        anchorVariance=outputModel=v;independent=w*w*v;amplitude=w*std::sqrt(v);
    }
    void add(float w,float v,float difference,float fb,float moving,float visible,float rho){
        if(!(w>0 && v>=0 && std::isfinite(w) && std::isfinite(v)))return;
        weight+=w;squared+=w*w;accepted++;
        independent+=w*w*v;amplitude+=w*std::sqrt(v);correlation+=w*rho;
        alignment+=w*fb;motion+=w*moving;visibility+=w*visible;
        // Match the existing observer's static criterion. No observation
        // without motion evidence. A rejected frame contributes no confidence.
        if(visible>=.72f&&fb>=.20f&&moving>0&&anchorVariance+v>0){
            float q=w*fb*moving*visible*std::exp(-.5f*difference*difference/(anchorVariance+v));
            trust+=q;delta+=q*difference;delta2+=q*difference*difference;predicted+=q*v;
        }
    }
    double effective()const{return squared>0?double(weight)*weight/squared:1.;}
    double variance()const{
        if(!accepted)return anchorVariance;
        // Common correlation proxy from the existing static observer. The
        // equicorrelated model remains PSD for heterogeneous frame variances.
        double rho=weight>reference?std::clamp(double(correlation)/(weight-reference),0.,1.):0.;
        return ((1-rho)*independent+rho*double(amplitude)*amplitude)/(double(weight)*weight);
    }
};
static_assert(sizeof(FusionSample)==20*sizeof(float));

struct TemporalNoiseMap {
    struct Tile {
        double support=0,alignment=0,motion=0,visibility=0,trust=0;
        double first=0,second=0,predicted=0,effective=0;
        unsigned samples=0;
        double residualVariance()const{
            return trust>0?std::max(0.,second/trust-std::pow(first/trust,2)):0.;
        }
        double confidence()const{return support>0?std::clamp(trust/support,0.,1.):0.;}
    };
    std::array<Tile,192> tiles{};
    bool available=false;
    void observe(int k,const FusionSample& s){
        auto& t=tiles[k];
        t.support+=s.weight-s.reference;
        t.alignment+=s.alignment;t.motion+=s.motion;t.visibility+=s.visibility;
        t.trust+=s.trust;t.first+=s.delta;t.second+=s.delta2;t.predicted+=s.predicted;
        t.effective+=s.effective();++t.samples;
        available|=s.trust>0;
    }
};

struct FusionVarianceGrid {
    struct Tile {
        double variance=0,model=0,reference=0,effective=0,rejected=0;
        double uncertainty=0,confidence=0;
        unsigned count=0;
    };
    struct Channel {
        unsigned count=0,modeled=0,anchorOnly=0;
        double effective=0,variance=0,model=0,rho=0;
        unsigned correlated=0;
    };
    Channel byChannel[4]{};
    unsigned budget=0,guide[4]{},guideClipped=0,guideLow=0,guidePasses=0;
    bool guideNoise=false;
    double statisticsMs=-1;
    // Diagnostics on the existing staggered lattice. Each site represents the
    // clipped area of its own block, never a padded edge or an extra frame.
    struct Region {
        double area=0, supported=0, contributors=0, kish=0, variance=0, model=0, confidence=0;
        unsigned n=0, modeled=0;
    };
    struct Point { double kish; unsigned area; };
    std::array<Region,192> regions{};
    std::vector<Point> distribution;
    std::vector<Tile> planes;
    std::string spatial(bool map=false) const {
        if(distribution.empty())return "";
        double total=0,supported=0,kish=0,variance=0,model=0,ge2=0,ge4=0,ge8=0,one=0;
        unsigned modeled=0;
        std::string fields;
        auto field=[&](std::string key,double n){fields+=";raw"+key+"="+std::to_string(n);};
        for(auto& r:regions){
            total+=r.area;supported+=r.supported;kish+=r.kish;
            variance+=r.variance;model+=r.model;modeled+=r.modeled;
        }
        auto points=distribution;
        std::sort(points.begin(),points.end(),[](auto a,auto b){return a.kish<b.kish;});
        for(auto p:points){
            if(p.kish<1.01)one+=p.area;
            if(p.kish>=2)ge2+=p.area;
            if(p.kish>=4)ge4+=p.area;
            if(p.kish>=8)ge8+=p.area;
        }
        field("FusionContributionCoverage",supported/total);
        field("AnchorOnlyCoverage",1-supported/total);
        field("EffectiveFrameCountMean",kish/total);
        field("EffectiveFrameCountMin",points.front().kish);
        field("EffectiveFrameCountMax",points.back().kish);
        for(int p:{10,25,50,75,90}){
            double area=0;
            for(auto q:points)if((area+=q.area)*100>=total*p){
                field("EffectiveFrameCountP"+std::to_string(p),q.kish);break;
            }
        }
        field("KishBelow1p01Fraction",one/total);
        field("KishAtLeast2Fraction",ge2/total);
        field("KishAtLeast4Fraction",ge4/total);
        field("KishAtLeast8Fraction",ge8/total);
        bool complete=budget==modeled;
        for(auto& ch:byChannel)complete&=ch.modeled>=2;
        if(complete && model>0 && variance>0){
            field("PhysicalVarianceScale",variance/model);
            field("PredictedVarianceReduction",model/variance);
            field("PredictedRmsNoiseReduction",std::sqrt(model/variance));
        }else fields+=";rawPhysicalVarianceScale=unavailable;rawPredictedRmsNoiseReduction=unavailable";
        field("SpatialValidFraction",double(points.size())/budget);
        if(map){
            fields+=";rawSpatialMap16x12=";
            for(auto& r:regions){
                if(!r.n){fields+="-|";continue;}
                fields+=std::to_string(r.n)+","+std::to_string(r.kish/r.area)+","+
                    std::to_string(r.supported/r.area)+","+std::to_string(r.contributors/r.area)+","+
                    (r.modeled==r.n&&r.n>=2?std::to_string(r.variance/r.model):"-")+","+
                    std::to_string(r.confidence/r.area)+"|";
            }
        }
        return fields;
    }
    TemporalNoiseMap temporal;
    double add(unsigned x,unsigned y,unsigned w,unsigned h,int pattern,
               const FusionSample& s,unsigned supports) {
        ++budget;
        if(!w||!h||x>=w||y>=h||pattern<0||pattern>3||
           !(s.reference>0&&s.weight>=s.reference&&s.squared>0))return 1;
        for(float value:{s.reference,s.weight,s.squared,s.accepted,s.anchorVariance,
                s.independent,s.amplitude,s.correlation,s.alignment,s.motion,s.visibility,
                s.trust,s.delta2,s.predicted,s.outputModel})
            if(!std::isfinite(value)||value<0)return 1;
        if(!std::isfinite(s.delta)||s.accepted>supports||s.accepted!=std::floor(s.accepted)||
           s.effective()<1.-1.e-5||s.effective()>1.+s.accepted+1.e-4)return 1;
        const auto area=std::min(32u,w-(x/32)*32)*std::min(32u,h-(y/32)*32);
        const auto k=std::uint64_t(y)*12/h*16+std::uint64_t(x)*16/w;
        auto& r=regions[k];
        r.n++;r.area+=area;r.kish+=area*s.effective();
        r.supported+=s.accepted>0?area:0;
        r.contributors+=area*(1.+s.accepted);
        r.confidence+=area*std::clamp(double(s.trust)/s.weight,0.,1.);
        distribution.push_back({s.effective(),area});
        auto& ch=byChannel[raw::canonicalPlaneAtMosaicSite(pattern,x,y)];
        ++ch.count;
        ch.effective+=s.effective();
        ch.anchorOnly+=s.accepted==0;
        if(s.weight>s.reference && s.motion>0){
            ch.rho+=std::clamp(double(s.correlation)/(s.weight-s.reference),0.,1.);
            ++ch.correlated;
        }
        double v=s.variance();
        if(!(v>=0&&std::isfinite(v)&&s.outputModel>0&&std::isfinite(s.outputModel)))return 1;
        ch.variance+=v; ch.model+=s.outputModel; ++ch.modeled;
        r.modeled++;r.variance+=area*v;r.model+=area*s.outputModel;
        if(planes.empty())planes.resize(768);
        temporal.observe(k,s);
        auto& t=planes[4*k+raw::canonicalPlaneAtMosaicSite(pattern,x,y)];
        double ref=s.reference/s.weight;
        double confidence=std::clamp(ref+s.trust/s.weight,0.,1.);
        t.variance+=v;t.model+=s.outputModel;t.reference+=ref;
        t.effective+=s.effective();t.rejected+=std::max(0.,double(supports)-s.accepted);
        t.uncertainty+=(1-confidence)*v;t.confidence+=confidence;t.count++;
        return v/s.outputModel;
    }
    // Linear variance ratio to the sensor model evaluated on the *output*
    // signal, not to the pre-HDR anchor. Preserve >1, zero and identity exactly.
    std::string encode()const{
        constexpr char hex[]="0123456789abcdef";
        std::string out;
        out.reserve(planes.size()*8);
        for(const auto& t:planes){
            float ratio=FusionVarianceGrid::ratio(t);
            if(!std::isfinite(ratio)||ratio<0)ratio=1.f;
            std::uint32_t bits;
            std::memcpy(&bits,&ratio,sizeof(bits));
            for(int j=28;j>=0;j-=4)out+=hex[(bits>>j)&15];
        }
        return out;
    }
    // Tile-major R/Gr/Gb/B, one linear variance ratio per channel. A
    // singleton cannot establish spatial support for a reduction.
    static float ratio(const Tile& t){
        if(t.model<=0)return 1.f;
        float r=float(t.variance/t.model);
        if(!std::isfinite(r)||r<0)return 1.f;
        return t.count>=2?r:std::max(1.f,r);
    }
    // Scalar consumers receive equal channel mass even when a partial
    // border has extra samples of one phase. Missing planes contribute
    // identity, never an inferred improvement from a different colour.
    double scalarScale()const{
        double scale=0;
        for(const auto& ch:byChannel){
            double r=ch.model>0 ? ch.variance/ch.model : 1.;
            if(ch.modeled<2 || ch.modeled!=ch.count)r=std::max(1.,r);
            scale+=r*.25;
        }
        return scale;
    }
    std::string coverage()const{
        std::string out=";rawStatisticsVersion=3;rawStatisticsDomain=anchor_linear;rawStatisticsSamplingStrategy=stagger32";
        auto field=[&](std::string key,auto value){out+=";"+key+"="+std::to_string(value);};
        unsigned valid=0,modeled=0,cells=0,minimum=budget,maximum=0;
        double neff=0,scale=0,rho=0;unsigned observed=0;
        const char* names[]={"R","Gr","Gb","B"};
        for(unsigned i=0;i<4;i++){
            const auto& a=byChannel[i];
            std::string k=names[i];
            if(guidePasses)field("alignmentGuideSamples"+k,guide[i]);
            if(!budget)continue;
            valid+=a.count;modeled+=a.modeled;
            minimum=std::min(minimum,a.count);maximum=std::max(maximum,a.count);
            field("rawStatisticsSampleCount"+k,a.count);
            field("rawStatisticsCoverage"+k,double(a.count)/budget);
            if(a.count){
                field("fusionEffectiveFrames"+k,a.effective/a.count);
                field("fusionAnchorOnlyFraction"+k,double(a.anchorOnly)/a.count);
                neff+=a.effective/a.count;
            }
            if(a.model>0){
                field("fusionVarianceScale"+k,a.variance/a.model);
                scale+=a.variance/a.model;
            }
            observed+=a.correlated;rho+=a.rho;
        }
        if(guidePasses){
            out+=";alignmentGuideType=site_NCC;alignmentGuideNoiseAware="+std::to_string(guideNoise);
            field("alignmentGuideValidSamples",guide[0]+guide[1]+guide[2]+guide[3]);
            field("alignmentGuideRejectedClipped",guideClipped);
            field("alignmentGuideRejectedLowConfidence",guideLow);
        }
        if(!budget)return out+";rawStatisticsFallbackReason=no_fused_support";
        for(auto& t:planes)cells+=t.count>=2;
        field("rawStatisticsSampleBudget",budget);
        field("rawStatisticsValidSamples",valid);
        field("rawStatisticsInvalidSamples",budget-valid);
        field("rawStatisticsCoverageBalanced",minimum&&maximum-minimum<=1);
        field("fusionGridChannelCount",4);
        field("fusionGridValidCellFraction",cells/768.);
        field("fusionGridConfidence",cells/768.*modeled/budget);
        if(minimum)field("fusionStatisticalEffectiveCount",neff/4);
        if(minimum>=2&&modeled==valid&&scale>0)field("fusionPhysicalVarianceReduction",4/scale);
        if(observed)field("fusionTemporalCorrelation",rho/observed);
        if(statisticsMs>=0)field("fusionStatisticsElapsedMs",statisticsMs);
        if(!minimum||modeled<budget)out+=";rawStatisticsFallbackReason=incomplete_channel_or_noise_model";
        return out;
    }
    std::string summary()const {
        double confidence=0,variance=0,reference=0,rejected=0,uncertainty=0,samples=0;
        for(auto& t:planes){
            confidence+=t.confidence;variance+=t.variance;reference+=t.reference;
            rejected+=t.rejected;uncertainty+=t.uncertainty;samples+=t.count;
        }
        if(!samples)return ";temporalAvailable=false;mergeMapAvailable=false";
        std::string out=";mergeMapAvailable=true;mergeConfidence="+std::to_string(confidence/samples)+
            ";mergeReference="+std::to_string(reference/samples)+";mergeRejected="+std::to_string(rejected/samples)+
            ";mergeVariance="+std::to_string(variance/samples)+";mergeUncertainty="+std::to_string(uncertainty/samples);
        if(!temporal.available)return out+";temporalAvailable=false";
        double power=0,trust=0,support=0,predicted=0;
        double alignment=0,motion=0,visibility=0;
        for(auto& t:temporal.tiles){
            alignment+=t.alignment;motion+=t.motion;visibility+=t.visibility;
            power+=t.trust*t.residualVariance();trust+=t.trust;support+=t.support;predicted+=t.predicted;
        }
        return out+";temporalAvailable=true;temporalResidualVariance="+std::to_string(power/trust)+
            ";temporalPredictedVariance="+std::to_string(predicted/trust)+
            ";temporalAlignment="+std::to_string(alignment/support)+
            ";temporalMotionConfidence="+std::to_string(motion/support)+
            ";temporalVisibilityProxy="+std::to_string(visibility/support)+
            ";temporalConfidence="+std::to_string(trust/support);
    }
};
}
