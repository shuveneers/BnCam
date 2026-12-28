#pragma once
#include "RawDomain.h"
#include "vulkan/shaders/RawStatistics.h"
#include <algorithm>
#include <cmath>
#include <sstream>

// Descriptive statistics on original master codes. The counterfactual
// rectification bias is not a black reference or a correction target.
inline std::string rawSignedStats(const uint16_t* pixels,const RawDomainInfo& info,int left,int top) {
    using namespace bncam::statistics;
    auto view=makeRawNormalizedSampleView(pixels,info);
    int nx=std::min(info.width/2,64),ny=std::min(info.height/2,48);
    if(!view.valid||!nx||!ny)return ";rawSignedDomainSource=invalid";
    int negative[4]{},count[4]{},bad=0;
    double sum=0,bias=0,byChannel[4]{},rows[48]{},cols[64]{};
    float low=INFINITY,high=-INFINITY;
    for(int j=0;j<ny;j++)for(int i=0;i<nx;i++){
        unsigned h=spatialHash(i+1,j+1);
        int x=cellAxis(i,nx,info.width,h), y=cellAxis(j,ny,info.height,h>>16);
        int origin=info.sensorCfaPattern^(info.cfaOffsetX&1)^((info.cfaOffsetY&1)<<1);
        for(int k=0;k<4;k++){
            float v=view.sample(x+(k&1),y+(k>>1));
            if(!std::isfinite(v)){++bad;continue;}
            int ch=origin^k;
            count[ch]++; negative[ch]+=v<0;
            low=std::min(low,v);high=std::max(high,v);
            sum+=v;rows[j]+=v;cols[i]+=v;
            if(v<0){bias-=v;byChannel[ch]-=v;}
        }
    }
    const int n=4*nx*ny-bad;
    std::ostringstream s;
    s<<";rawSignedDomainEnabled=true;rawSignedDomainSource=master_jittered_pre_defect"
     <<";rawSignedInvalidValueCount="<<bad<<";rawSignedSamples="<<n
     <<";rawSignedClampStage=post_green_lsc;rawSignedClampReason=bounded_scene_neural_auto_demosaic"
     <<";rawBlackSubtractionCount=1;rawBlackFractionalPrecisionPreserved=true"
     <<";rawBlackAuthority="<<info.chosenBlackLevelSource
     <<";rawResidualCorrectionApplied=false;rawResidualCorrectionReason=no_independent_black_reference"
     <<";rawResidualPedestalConfidence=unavailable"
     <<";rawWorkingWidth="<<info.width<<";rawWorkingHeight="<<info.height
     <<";rawWorkingLeft="<<left<<";rawWorkingTop="<<top
     <<";rawWorkingWhite="<<info.effectiveWhiteLevelInMasterUnits;
    auto levels = [&](const char* name,const std::array<float,4>& v) {
        s << ";" << name << "=" << v[0] << "," << v[1] << "," << v[2] << "," << v[3];
    };
    levels("rawBlackNativeLevels",info.nativeBlackLevels);
    levels("rawBlackPayloadLevels",info.payloadBlackLevels);
    levels("rawBlackDevelopedLevels",info.effectiveBlackLevelPatternInMasterUnits);
    s<<";rawBlackOrder=sensor_mosaic;rawPublicationWhite="<<info.payloadWhiteLevel;
    if(!n)return s.str();
    s<<";rawSignedDomainMinimum="<<low<<";rawSignedDomainMaximum="<<high
     <<";rawSignedMeanBeforeClamp="<<sum/n<<";rawSignedMeanAfterClamp="<<(sum+bias)/n
     <<";rawSignedEstimatedClampBias="<<bias/n
     <<";rawSceneRowBandMeanSpan="<<(*std::max_element(rows,rows+ny)-*std::min_element(rows,rows+ny))/(4*nx)
     <<";rawSceneColumnBandMeanSpan="<<(*std::max_element(cols,cols+nx)-*std::min_element(cols,cols+nx))/(4*ny);
    const char* names[]={"R","Gr","Gb","B"};
    for(int k=0;k<4;k++)if(count[k]){
        s<<";rawSignedNegativeFraction"<<names[k]<<"="<<double(negative[k])/count[k]
         <<";rawSignedClampBias"<<names[k]<<"="<<byChannel[k]/count[k];
    }
    return s.str();
}
