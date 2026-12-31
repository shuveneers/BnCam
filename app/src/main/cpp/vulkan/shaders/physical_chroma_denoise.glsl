// Common POST_DEMOSAIC_LINEAR_RGB -> POST_BASELINE_CHROMA_RGB.
// Fused immediately before AWB, reading only immutable binding 1. No demosaic
// or Spectra mode is inspected. See PhysicalChromaDenoise.h for the CPU oracle.
bool physicalChromaFinite(vec3 p) { return !any(isnan(p)) && !any(isinf(p)); }
float physicalNoisePressure(float v,float signal) {
    if(!(v>0.0)||isnan(v)||isinf(v)||isnan(signal)||isinf(signal)) return 0.0;
    float q=v/(v+0.0004);
    return (q*q/(q*q+(1.0-q)*(1.0-q)))*(v/(v+0.01*signal*signal));
}
// std430 PackedTile in PhysicalNoiseMaps.h. The legacy scalar path is
// used only by the synthetic native parity harness.
bool mappedNoise(){return (pc.residualStride&8u)!=0u;}
vec4 noiseRecord(ivec2 p,uint slot) {
    uint cols=uint(pc.padding1), rows=uint(pc.padding2);
    if(cols==0u || rows==0u) return vec4(1);
    p=clamp(p,ivec2(0),ivec2(pc.frameWidth,pc.frameHeight)-1);
    vec2 grid=clamp((vec2(p)+0.5)*vec2(cols,rows)/vec2(pc.frameWidth,pc.frameHeight)-0.5,
                    vec2(0),vec2(cols,rows)-1.0);
    uvec2 t=uvec2(grid),u=min(t+1u,uvec2(cols,rows)-1u);vec2 f=fract(grid);
    uint stride=mappedNoise()?19u:1u;
    vec4 a=cloudCorrectionMap[(t.y*cols+t.x)*stride+slot];
    vec4 b=cloudCorrectionMap[(t.y*cols+u.x)*stride+slot];
    vec4 c=cloudCorrectionMap[(u.y*cols+t.x)*stride+slot];
    vec4 d=cloudCorrectionMap[(u.y*cols+u.x)*stride+slot];
    return mix(mix(a,b,f.x),mix(c,d,f.x),f.y);
}
vec4 chromaNoise(ivec2 p){
    vec4 m=noiseRecord(p,0u);
    return mappedNoise()?m:pc.cfaEvidence0*m.x;
}
uint noisePhase(ivec2 p){return uint((p.x&1)+2*(p.y&1));}
float cameraVariance(ivec2 p){
    return mappedNoise()?noiseRecord(p,2u)[noisePhase(p)]:pc.padding0*noiseRecord(p,0u).x;
}
vec3 physicalChromaRead(ivec2 p) {
    p=clamp(p,ivec2(0),ivec2(pc.frameWidth,pc.frameHeight)-1);
    uint i=(uint(p.y)*pc.frameWidth+uint(p.x))*3u;
    return vec3(outputRgb[i],outputRgb[i+1u],outputRgb[i+2u]);
}
// Exact linear WB/CCM analysis; same production colour transform still runs once.
mat3 physicalChromaTransform() {
    if(pc.padding3<0.5)return mat3(1);
    return mat3(vec3(pc.ccm0,pc.ccm3,pc.ccm6)*pc.wbR,
                vec3(pc.ccm1,pc.ccm4,pc.ccm7)*pc.wbG,
                vec3(pc.ccm2,pc.ccm5,pc.ccm8)*pc.wbB);
}
#include "ResidualDetail.glsl"
// Specialize away every extra register/read on existing non-detail routes.
layout(constant_id=0) const bool bncamCoherentDetail=false;
// CPU oracle: coherentDetail in PhysicalChromaDenoise.h. The radius is
// two even for diagonal stencils, so every index is in [0,399].
int chromaIndex(ivec2 xy) {
    ivec2 local=xy-ivec2(gl_WorkGroupID.xy)*16+2;
    return local.x+20*local.y;
}
vec4 physicalDetailSample(ivec2 xy,vec3 centre,float sr,float sb,float rho,float tail,float ySigma) {
    int index=chromaIndex(xy);
    vec3 q=tileOpponent[index].xyz;
    float u=(q.y-centre.y)/sr,v=((q.z-centre.z)/sb-rho*u)/tail;
    float relativeY=tileNoise[index].x/(ySigma*ySigma);
    return vec4(u,v,(q.x-centre.x)/ySigma,relativeY);
}
vec2 physicalChromaCoherence(ivec2 xy,vec3 centre,vec4 model,float s,float sr,float sb,float rho,float tail) {
    vec2 protection=vec2(0);float lumaProtection=0.0,ySigma=sqrt(model.x*s);
    const ivec2 along[4]=ivec2[4](ivec2(0,1),ivec2(1,0),ivec2(1,1),ivec2(-1,1));
    const ivec2 across[4]=ivec2[4](ivec2(1,0),ivec2(0,1),ivec2(-1,1),ivec2(1,1));
    for(int axis=0;axis<4;++axis) {
        int halfWidth=axis<2?2:1,count=2*halfWidth+1;
        float critical=axis<2?264.99796:11998.5;
        for(int radius=1;radius<=(axis<2?2:1);++radius) {
            vec3 mean=vec3(0),scatter=vec3(0);int samples=0;
            vec2 phaseMean=vec2(0),phaseScatter=vec2(0);ivec2 phaseCount=ivec2(0);
            for(int k=-halfWidth;k<=halfWidth;++k) {
                ivec2 c=xy+k*along[axis],a=c-radius*across[axis],b=c+radius*across[axis];
                vec4 pc0=physicalDetailSample(c,centre,sr,sb,rho,tail,ySigma);
                vec4 pa=physicalDetailSample(a,centre,sr,sb,rho,tail,ySigma);
                vec4 pb=physicalDetailSample(b,centre,sr,sb,rho,tail,ySigma);
                float n=pc0.w+.25*(pa.w+pb.w);
                vec3 d=pc0.xyz-.5*(pa.xyz+pb.xyz),r=d/sqrt(n);
                ++samples;vec3 delta=r-mean;mean+=delta/float(samples);scatter+=delta*(r-mean);
                if(axis<2) {
                    int phase=(k+2)&1;int countY=++phaseCount[phase];
                    float deltaY=d.z-phaseMean[phase];phaseMean[phase]+=deltaY/float(countY);
                    phaseScatter[phase]+=deltaY*(d.z-phaseMean[phase]);
                }
            }
            vec3 signal=mean*mean,meanVariance=max(vec3(0),scatter)/float(count*(count-1));
            vec3 evidence=vec3(0);
            for(int channel=0;channel<3;++channel) {
                evidence[channel]=signal[channel]>1e-10?max(0.0,(signal[channel]-critical*meanVariance[channel])/
                    (signal[channel]+critical*meanVariance[channel])):0.0;
            }
            protection=max(protection,evidence.xy);lumaProtection=max(lumaProtection,evidence.z);
            if(axis<2)for(int phase=0;phase<2;++phase) {
                int n=phaseCount[phase];
                float signalY=phaseMean[phase]*phaseMean[phase],noiseY=max(0.0,phaseScatter[phase])/float(n*(n-1));
                float threshold=n==3?11998.5:58361000.0;
                float e=signalY>1e-10?max(0.0,(signalY-threshold*noiseY)/(signalY+threshold*noiseY)):0.0;
                lumaProtection=max(lumaProtection,e);
            }
        }
    }
    return protection*(1.0-lumaProtection);
}
vec3 physicalChromaDenoise(ivec2 xy,vec3 inputRgb,out vec2 authority,out vec2 gainEstimate,out vec2 innovation,out vec2 structureEvidence) {
    structureEvidence=vec2(0);
    innovation=vec2(0);
    authority=vec2(0);gainEstimate=vec2(0);
    if(!(pc.cfaEvidence1.w>0.0) || !physicalChromaFinite(inputRgb) ||
       xy.x>=int(pc.frameWidth)||xy.y>=int(pc.frameHeight))return inputRgb;
    vec4 m=tileNoise[chromaIndex(xy)];
    vec4 info=mappedNoise()?noiseRecord(xy,1u):vec4(0,0,1,1);
    if(any(isnan(m))||any(isinf(m))||any(lessThanEqual(m.xyz,vec3(0)))||
       abs(m.w)>1.00001*sqrt(m.y*m.z)||!(info.w>0.0))return inputRgb;
    mat3 transform=physicalChromaTransform();
    vec3 p=tileOpponent[chromaIndex(xy)].xyz;
    float s=1.0;
    if(!(s>0.0)||isnan(s)||isinf(s))return inputRgb;
    float sr=sqrt(m.y*s),sb=sqrt(m.z*s);
    float rho=clamp(m.w/sqrt(m.y*m.z),-0.99999,0.99999),tail=sqrt(1.0-rho*rho);
    vec2 mean=vec2(0);vec3 moment=vec3(0);float weight=0.0,weight2=0.0;
    vec2 first=vec2(0),second=vec2(0),amplitude=vec2(0);
    bool interior=all(greaterThanEqual(xy,ivec2(2))) &&
                 all(lessThan(xy,ivec2(pc.frameWidth,pc.frameHeight)-2));
    bool protect=bncamCoherentDetail && (pc.residualStride&2u)!=0u && interior;
    for(int dy=-2;dy<=2;++dy) for(int dx=-2;dx<=2;++dx) {
        ivec2 pos=xy+ivec2(dx,dy);
        int index=chromaIndex(pos);
        vec3 q=tileOpponent[index].xyz;
        if(!physicalChromaFinite(q)){if(protect)return inputRgb;continue;}
        vec4 local=tileNoise[index];
        if(!(local.x>0.0))return inputRgb;
        float yd=q.x-p.x;
        float w=exp(-yd*yd/(4.0*(m.x+local.x)));
        float u=(q.y-p.y)/sr,v=((q.z-p.z)/sb-rho*u)/tail;
        mean+=w*vec2(u,v);moment+=w*vec3(u*u,v*v,u*v);weight+=w;weight2+=w*w;
        float ur=local.y/(sr*sr);
        float ub=(local.z/(sb*sb)-2.0*rho*local.w/(sr*sb)+rho*rho*ur)/(tail*tail);
        vec2 n=max(vec2(0),vec2(ur,ub));
        first+=w*n;second+=w*w*n;amplitude+=w*sqrt(n);
    }
    if(!(weight>1.001))return inputRgb;
    mean/=weight;
    vec3 cov=(moment/weight-vec3(mean.x*mean.x,mean.y*mean.y,mean.x*mean.y))*
        (weight*weight/max(1e-6,weight*weight-weight2));
    float a=max(0.0,cov.x),d=max(0.0,cov.y),b=cov.z;
    if((pc.residualStride&1u)!=0u) {
        vec2 pair=interior?info.xy:vec2(0);
        vec2 meanNumerator=second+pair*(amplitude*amplitude-second);
        vec2 expected=(weight*first-meanNumerator)/(weight*weight-weight2);
        if(any(lessThanEqual(expected,vec2(0)))||any(isnan(expected))||any(isinf(expected)))return inputRgb;
        a/=expected.x;d/=expected.y;b/=sqrt(expected.x*expected.y);
    }
    float gap=sqrt((a-d)*(a-d)+4.0*b*b);
    float lo=max(0.0,0.5*(a+d-gap)),hi=0.5*(a+d+gap);
    float sl=eigenRemoval(lo),sh=eigenRemoval(hi);
    if(mappedNoise()){
        sl=mappedEigenRemoval(lo);
        sh=mappedEigenRemoval(hi);
    }
    innovation=-vec2(sr*mean.x,sb*(rho*mean.x+tail*mean.y));
    vec2 delta=sl*mean;
    if(gap>1e-5)delta+=(sh-sl)/gap*vec2((a-lo)*mean.x+b*mean.y,b*mean.x+(d-lo)*mean.y);
    float conditional=sb*sb*tail*tail;
    float trust=mappedNoise()?localChromaTrust(info.w,hi,weight,weight2):info.w;
    float strength=chromaBudget(sr*sr,p.x,hi,mean.x,trust);
    float blue=chromaBudget(conditional,p.x,hi,mean.y,trust);
    vec2 factors=vec2(1);
    if(protect)factors-=physicalChromaCoherence(xy,p,m,s,sr,sb,rho,tail);
    // Keep detail protection distinct from model confidence and visibility.
    structureEvidence.x=1.0-min(factors.x,factors.y);
    structureEvidence.y=sh*min(factors.x,factors.y);
    if(mappedNoise()){
        // Covariance is expressed in whitened coordinates. Trust and the
        // visibility floor must bound even the high-pressure shadow branch.
        vec2 visible=vec2(m.y,conditional)/(vec2(m.y,conditional)+vec2(1e-7));
        factors*=visible*sqrt(clamp(trust,0.0,1.0));
    }
    delta*=factors;
    vec2 chromaDelta=vec2(strength*sr*delta.x,sb*(strength*rho*delta.x+blue*tail*delta.y));
    float gd=-0.2126*chromaDelta.x-0.0722*chromaDelta.y;
    vec3 correction=vec3(gd+chromaDelta.x,gd,gd+chromaDelta.y);
    vec3 result=inputRgb+inverse(transform)*correction;
    if(!physicalChromaFinite(result))return inputRgb;
    gainEstimate=vec2(strength,blue)*factors*sh;
    authority=vec2(0.5*(gainEstimate.x+gainEstimate.y),0);
    return result;
}
