// Scalar CPU/Vulkan kernel. The local map is slowly varying relative to
// this stencil. Use the centre variance, avoiding 120 map reads per pixel.
// With no measured spatial covariance, bound positive neighbour correlation
// by treating each pair as ONE supporting observation, never five IID votes.
#ifdef __cplusplus
using std::max;
using std::min;
using std::abs;
using std::clamp;
using std::sqrt;
inline
#endif
float lumaRamp(float x) {
    x=clamp(x,0.f,1.f);
    return x*x*(3.f-2.f*x);
}
struct DirectionResult { float weight, support, agreement, structure; };
#ifdef __cplusplus
inline
#endif
DirectionResult lumaDirection(float left,float right,float r,float power,
        float noise,float previous,float previousSupport) {
    DirectionResult result;
    // Both sides must support the central polarity. Subtract the covariance
    // allowance for partially shared samples before interpreting the product.
    float paired=max(0.f,min(left*right,min(left*r,right*r))-.25f*noise);
    float support=paired/(paired+noise);
    // A very repeatable narrow ridge can be sub-sigma. Scatter includes
    // all five rows and is independent of the overall DC illumination.
    float mean=(2.f*(left+right)+r)*.2f;
    float scatter=max(0.f,power-mean*mean);
    float ridge=mean*mean/(mean*mean+32.f*scatter+.05f*noise);
    support=max(support,ridge*ridge);
    float agreement=min(previousSupport,support)*lumaRamp(previous*r/noise);
    float signal=max(0.f,power-noise);
    float fraction=noise/(noise+signal);
    float edge=lumaRamp((r*r/noise-4.f)/12.f);
    float structure=max(support,edge*max(support,1.f-fraction));
    structure+=agreement*(1.f-structure);
    result.weight=fraction*(1.f-structure)*(1.f-edge);
    result.support=support;
    result.agreement=agreement;
    result.structure=structure;
    return result;
}

// Recover local contrast only where two scales corroborate real structure.
// The 24 neighbours exclude the centre so an isolated spike cannot qualify.
// A plane, a single hard step and alternating one-pixel lines lack the
// combination of scatter, two-sided headroom and cross-scale evidence.
#ifdef __cplusplus
inline
#endif
float textureResidual(float sum,float squares,float sx,float sy,float v,
        float center,float low,float high,float agreement,float structure) {
    float mean=sum/24.f;
    float plane=(sx*sx+sy*sy)/50.f;
    float power=max(0.f,squares-sum*mean-plane)/21.f;
    float floorY=max(v,1.e-8f);
    float resolved=lumaRamp((power-1.6f*floorY)/(3.6f*floorY));
    float repeatable=lumaRamp((agreement+.36f*structure-.055f)/.22f);
    float span=high-low;
    float light=max(center,.004f);
    float edge=1.f-lumaRamp((span/light-.85f)/1.15f);
    float trust=resolved*repeatable*edge*lumaRamp((center-.006f)/.025f);
    // Keep detail inside the measured neighbourhood, even at the crest
    // of a leaf against the sky. Limit the relative luma change as well.
    float cap=min(.085f*light,.012f);
    return trust*clamp(-.32f*mean,max(-cap,.45f*low),min(cap,.45f*high));
}
