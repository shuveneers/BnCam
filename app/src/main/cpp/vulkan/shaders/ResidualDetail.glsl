// Linear-light variance inputs. The caller supplies an independent estimate
// for each component. Shared by the CPU reference and the resident shaders.
#ifdef __cplusplus
namespace bncam::residual {
using std::max;
using std::min;
using std::abs;
using std::sqrt;
#define RD inline
#else
#define RD
#endif
RD float residualRamp(float x){
    x=min(1.f,max(0.f,x));
    return x*x*(3.f-2.f*x);
}
// Robust Wiener removal in the whitened eigenspace. Taper to zero before
// the four-sigma boundary so a weak colour cannot suddenly change state.
RD float eigenRemoval(float energy){
    return (1.f-residualRamp((energy-8.f)/8.f))/max(1.f,energy);
}
RD float chromaBudget(float variance,float y,float eigen,float innovation,float trust){
    float snr=variance/(variance+.01f*y*y);
    float flatEvidence=1.f-residualRamp((eigen-1.f)/3.f);
    float outlier=innovation*innovation;
    // Keep an absolute visibility floor. A near-zero posterior (e.g. a
    // successful merge) must not acquire authority from normalized noise.
    float visible=variance/(variance+1.e-6f);
    float budget=max(min(.90f,snr),.86f*visible*flatEvidence*trust);
    return budget/(1.f+outlier*outlier/256.f);
}
// Five overlapping curvature estimates share the centre. Use the observed
// second moment once, and reserve one vote for each side of the ridge.
RD float projectedResponse(float mean,float noise,bool mapped){
    if(!mapped)return mean;
    // The map path already has a separate texture guard at 4 px.
    return mean*residualRamp((mean*mean/noise-.4f)/1.2f);
}
RD float directionalWeight(float w,float power,float noise,float structure,bool mapped){
    if(!mapped)return w;
    float excess=residualRamp((power/noise-1.f)/2.f);
    return w+.65f*(1.f-excess)*(1.f-structure)*(1.f-w);
}
RD float detailBudget(int band,float variance,float center,float pressure,
                      float trust,float flatEvidence,float veto,bool coherentDetail,bool mapped){
    float prior=variance/(variance+.001f*center*center);
    float cap=band==0?.28f+.32f*pressure:.16f+.20f*pressure;
    if(coherentDetail)cap*=1.f+.20f*(1.f-veto);
    float visibility=variance/(variance+(mapped?1.e-8f:1.e-6f));
    float target=mapped?(band==0?.83f:.72f):(band==0?.46f:.35f);
    target=min(.94f,target+(1.f-target)*pressure);
    float amount=cap*prior;
    // Interpolate between two estimates of the same uncertainty instead
    // of multiplying two SNR gates into the shrinkage coefficient.
    amount+=flatEvidence*max(0.f,target*visibility-amount);
    return trust*amount*(1.f-veto);
}
// A coarse innovation is tested against its own analysis-filter variance.
// Shared support can produce agreement even with pure noise.
RD float octaveRemoval(float signal,float noise,float consistency,int level){
    float evidence=level==0?1.f:level==1?consistency:residualRamp((consistency-.75f)*4.f);
    return noise>0.f?evidence*noise/(noise+max(0.f,signal)):0.f;
}
// Pool both directional triples before taking the positive part. Overlap
// between parent and child can produce phase agreement even in flat fields.
RD float bandGain(float detail,float coarseResidual,float curvature,float n,
        float bandNoise,float confidence,float consistency,float fixedKernel,
        float texture,float protection,float support,int level){
    if(!(bandNoise>0.f))return 0.f;
    float agree=max(0.f,detail*coarseResidual-.25f*bandNoise);
    float persistence=agree/(agree+bandNoise);
    float signal=max(0.f,(detail*detail-bandNoise+2.f*(curvature-n))/3.f);
    float shrink=octaveRemoval(signal,bandNoise,consistency,level);
    float scale=level==0?1.f:level==1?.80f:.36f*fixedKernel;
    float geometry=max(protection,max(texture*texture,persistence*persistence));
    float diffuse=(1.f-residualRamp(signal/(2.f*bandNoise)))*(1.f-geometry);
    if(level==0)shrink+=diffuse*(1.f-shrink)*consistency;
    return confidence*scale*support*shrink*(1.f-geometry);
}
#ifdef __cplusplus
}
#endif
#undef RD
