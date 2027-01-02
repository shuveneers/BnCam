// Shared by the CPU and resident RAW display pass, after the look curve.
#ifdef __cplusplus
namespace bncam::baseline {
using std::max;
using std::min;
#define RAW_INLINE inline
#else
#define RAW_INLINE
#endif
RAW_INLINE float rawRamp(float a,float b,float x) {
    float t=min(1.0f,max(0.0f,(x-a)/(b-a)));
    return t*t*(3.0f-2.0f*t);
}
// Do not interpret shoulder-compressed primaries as low-saturation
// midtones eligible for the existing adaptive baseline lift.
RAW_INLINE float rawSceneSaturation(float r,float g,float b) {
    float hi=max(r,max(g,b));
    return (hi-min(r,min(g,b)))/max(hi,0.0001f);
}
RAW_INLINE float rawSceneColorGain(float r,float g,float b,float y,float sigma,float sceneSat,
#ifdef __cplusplus
    float reserve=0.0f
#else
    float reserve
#endif
) {
    float hi=max(r,max(g,b)), lo=min(r,min(g,b));
    float spread=hi-lo;
    float sat=max(sceneSat,spread/max(hi,0.0001f));
    float lower=(y-lo)/max(y,0.0001f);
    float edge=max((hi-y)/max(1.0f-y,0.0001f),lower);
    // One chromatic evidence gate in the display's linear domain. Suppress
    // extra expansion near the noise floor, never the existing colour.
    // Estimate evidence before the shoulder's opponent contraction. Using
    // the contracted spread here can reverse bright ramps at high noise.
    float confidence=rawRamp(.002f+1.6f*sigma,.005f+4.5f*sigma,sat*hi);
    // When the HDR shoulder is very flat, roll off earlier to keep
    // individual channels rising along with the luminance ramp.
    float light=rawRamp(.005f,.055f,y)*(1.0f-rawRamp(.66f,.95f,y));
    light*=1.0f-.82f*reserve*rawRamp(.38f,.88f,hi);
    // The stronger constraint wins. Multiplying correlated saturation and
    // gamut terms used to suppress reliable warm midtones twice.
    // A shrinking lower margin increases perceptual sensitivity to a
    // fixed opponent step. Taper earlier there, independent of hue.
    float pressure=sat+.17f*(lower-.5f*sat);
    float available=1.0f-rawRamp(.29f,.98f,max(edge,pressure));
    // Deep colours can have high relative saturation while still
    // leaving room on both sides of the luminance axis.
    float depth=rawRamp(.70f,.91f,sat)*(1.0f-rawRamp(.57f,.98f,edge));
    return 1.0f+confidence*light*(.38f*available+.078f*depth);
}
RAW_INLINE float rawColorGain(float r,float g,float b,float y,float sigma) {
    return rawSceneColorGain(r,g,b,y,sigma,0.0f,0.0f);
}
#undef RAW_INLINE
#ifdef __cplusplus
}
#endif
