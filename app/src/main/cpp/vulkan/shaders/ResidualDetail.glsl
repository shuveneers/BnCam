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
RD float mappedEigenRemoval(float energy) {
    float signal=max(0.f,energy-1.6f);
    return (1.f-residualRamp((energy-5.f)/7.f))/(1.f+signal);
}
// Prior confidence includes uncertainty about the demosaic route. Discount
// that uncertainty only when many neighbours support the noise hypothesis.
// Correlated taps get at most four independent votes. Zero trust stays zero.
RD float supportedNoiseTrust(float prior,float support,float flatScore){
    float p=min(1.f,max(0.f,prior));
    float votes=4.f*min(1.f,max(0.f,support))*min(1.f,max(0.f,flatScore));
    return p*(1.f+votes)/(1.f+p*votes);
}
RD float localChromaTrust(float prior,float eigen,float weight,float weight2){
    float effective=weight*weight/max(1.e-6f,weight2);
    float support=residualRamp((effective-8.f)/12.f)*residualRamp((weight-8.f)/10.f);
    float flatScore=1.f-residualRamp((eigen-1.25f)/1.5f);
    return supportedNoiseTrust(prior,support,flatScore);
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
// Estimate surface support without the central residual. One noisy pixel
// otherwise raises all four curvature powers and is mistaken for detail.
// A slope, repeatable ridge or very large outlier still vetoes the boost.
RD float lumaSurround(float sumSquares,float residual,float slope,float predicted,float support){
    float outer=max(0.f,sumSquares-residual*residual)*.25f;
    float energy=(outer+.5f*slope*slope)/predicted;
    float extreme=residualRamp((residual*residual/predicted-6.f)/8.f);
    float line=residualRamp((support-.10f)/.40f);
    return (1.f-residualRamp((energy-1.f)/1.8f))*(1.f-max(line,extreme));
}
// In a centred 5x5 window the value of a fitted plane at the centre
// is the neighbourhood mean. Its scatter is estimated on the other 24
// observations. A strong gradient, repeatable line or isolated high-SNR
// point keeps the directional estimate. No new tap or image pass is needed.
RD float surfaceSupport(float sum,float squares,float sx,float sy,float v,float line){
    float mean=sum/24.f;
    float slope=(sx*sx+sy*sy)/50.f;
    float scatter=max(0.f,squares-sum*mean-slope)/21.f;
    float contour=residualRamp((slope/v-10.f)/20.f);
    float excess=residualRamp((scatter/v-1.10f)/1.20f);
    float spot=residualRamp((mean*mean/v-6.25f)/6.f);
    return 1.f-max(max(contour,excess),max(spot,residualRamp((line-.16f)/.46f)));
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
    if(mapped)trust=supportedNoiseTrust(trust,1.f-veto,flatEvidence);
    return trust*amount*(1.f-veto);
}
// A coarse innovation is tested against its own analysis-filter variance.
// Shared support can produce agreement even with pure noise.
RD float octaveRemoval(float signal,float noise,float consistency,int level){
    float evidence=level==0?1.f:level==1?consistency:residualRamp((consistency-.75f)*4.f);
    return noise>0.f?evidence*noise/(noise+max(0.f,signal)):0.f;
}
// Pool both directional triples before taking the positive part. Overlap
// between parent and child can produce phase agreement even in flatScore fields.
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
