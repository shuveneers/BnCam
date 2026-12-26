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
RAW_INLINE float rawSceneColorGain(float r,float g,float b,float y,float sigma,float sceneSat) {
    float hi=max(r,max(g,b)), lo=min(r,min(g,b));
    float spread=hi-lo;
    float sat=max(sceneSat,spread/max(hi,0.0001f));
    float edge=max((hi-y)/max(1.0f-y,0.0001f),(y-lo)/max(y,0.0001f));
    float light=rawRamp(0.008f,0.07f,y)*(1.0f-rawRamp(0.72f,0.98f,y));
    float confidence=rawRamp(0.001f+sigma,0.006f+3.0f*sigma,spread);
    float warmth=rawRamp(0.0f,0.35f,(r-g)/max(spread,0.0001f))*
                 rawRamp(0.0f,0.25f,(g-b)/max(spread,0.0001f));
    float weight=confidence*light*(1.0f-rawRamp(0.54f,0.96f,edge))*
                 (1.0f-rawRamp(0.42f,0.95f,sat))*(1.0f-0.42f*warmth);
    return 1.0f+weight*(0.28f*(1.0f-0.45f*sat)+0.14f*(1.0f-0.70f*sat));
}
RAW_INLINE float rawColorGain(float r,float g,float b,float y,float sigma) {
    return rawSceneColorGain(r,g,b,y,sigma,0.0f);
}
#undef RAW_INLINE
#ifdef __cplusplus
}
#endif
