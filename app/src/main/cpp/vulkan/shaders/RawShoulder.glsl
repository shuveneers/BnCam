// Compiled by both the CPU reference and the two Vulkan renderers.
// The integrated slope ramp joins the rational toe and tail with matching
// first derivatives. Spread a fixed code budget over a longer HDR interval.
#ifdef __cplusplus
inline
#endif
float rawShoulder(float x, float reserve) {
    if (x <= 0.60f) return x;
    if (x < 1.0f) return 1.0f - 0.16f / (x - 0.20f);
    float slope = 0.12f - 0.055f * reserve;
    float t = x - 1.0f;
    if (t < 0.10f) return 0.80f + t * (0.25f - 5.0f * (0.25f - slope) * t);
    float join = 0.80f + 0.05f * (0.25f + slope);
    float rise = slope * (t - 0.10f);
    if (rise <= 0.156f) return join + rise;
    float room = 1.0f - join - 0.156f;
    return 1.0f - room * room / (room + (rise - 0.156f));
}

// Shared scene policy for the 32x24 display grid and the live preview.
#ifdef __cplusplus
inline
#endif
float rawUnitRamp(float a, float b, float x) {
    if (!(x>a)) return 0.0f;
    if (x>=b) return 1.0f;
    float t=(x-a)/(b-a);
    return t*t*(3.0f-2.0f*t);
}
#ifdef __cplusplus
inline
#endif
float rawRampEvidence(float left, float y, float right) {
    if (!(y>0.25f)) return 0.0f;
    float a=(y-left)/y, b=(right-y)/y;
    if (!(a*b>0.0f)) return 0.0f;
    if (a<0.0f) { a=-a; b=-b; }
    return rawUnitRamp(.015f,.075f,a<b?a:b)*(1.0f-rawUnitRamp(.12f,.4f,a>b?a:b));
}
#ifdef __cplusplus
inline
#endif
float rawSceneReserve(float peak99, float chroma90, float support) {
    return rawUnitRamp(.85f,2.1f,peak99) *
        (.50f+.25f*rawUnitRamp(.35f,.85f,chroma90)+.25f*rawUnitRamp(2.f,36.f,support));
}

// Linear Rec.709 / sRGB D65. The CPU reference includes these same scalars.
#ifdef __cplusplus
using std::abs;
using std::max;
using std::min;
#define RAW_FN inline
#else
#define RAW_FN
#endif
RAW_FN float rawY(float r,float g,float b) {
    // Difference form gives exactly Y = G on the neutral axis.
    return g + 0.2126f*(r-g) + 0.0722f*(b-g);
}

// C1 upper envelope. Only round the intersection of two active constraints.
// The envelope bounds the true max from above and is exact outside the join.
RAW_FN float rawSmoothMax(float a,float b,float width) {
    float gap=max(0.0f,width-abs(a-b));
    return max(a,b)+0.25f*gap*gap/max(width,1.e-20f);
}

RAW_FN float rawPeak(float r,float g,float b,float y) {
    float span=max(r,max(g,b))-max(y,0.60f);
    float w=0.025f*max(0.0f,span);
    return rawSmoothMax(r,rawSmoothMax(g,b,w),w);
}

// ratio is requested chroma / feasible chroma. The rational knee matches
// both value and slope at onset, approaching the boundary from inside.
RAW_FN float rawChromaGain(float ratio,float knee) {
    if (ratio<=knee) return 1.0f;
    float room=1.0f-knee;
    float excess=ratio-knee;
    return (knee+room*excess/(room+excess))/ratio;
}

// The scene entrance constrains only the negative cone. It is homogeneous
// in exposure and imposes no upper bound, including after WB or FLLF.
RAW_FN float rawConeGain(float r,float g,float b,float y) {
    float w=0.01f*y;
    float lower=rawSmoothMax(-r,rawSmoothMax(-g,-b,w),w);
    return rawChromaGain(1.0f+lower/y,0.94f);
}

// Local slope of the unchanged Y curve for nearly achromatic highlights.
RAW_FN float rawShoulderSlope(float x,float reserve) {
    if (x<=0.60f) return 1.0f;
    if (x<1.0f) return 0.16f/((x-0.20f)*(x-0.20f));
    float slope=0.12f-0.055f*reserve;
    if (x<1.10f) return 0.25f-10.0f*(x-1.0f)*(0.25f-slope);
    float room=1.0f-(0.80f+0.05f*(0.25f+slope))-0.156f;
    float f=room/(room+max(0.0f,slope*(x-1.10f)-0.156f));
    return slope*f*f;
}
// Preserve C/L through the luminance map while the opponent ray fits.
// Negative excursions are dealt with by rawConeGain. For the upper face
// the geometric limit is (1-target)/(peak-y). Keep part of the old peak
// headroom for highlight gradients, then approach that limit with a C1 knee.
RAW_FN float rawOpponentGain(float y,float target,float peak,float reserve,float spread) {
    if (peak<=0.60f) return 1.0f;
    float desired=target/y;
    float span=max(0.0f,peak-y);
    float endpoint=rawShoulder(peak,reserve);
    // Give highly saturated colours more room only if the scene
    // has not reserved that headroom for highlight gradients.
    float primary=rawUnitRamp(.70f,.97f,spread/peak)*(1.0f-reserve);
    float cap=endpoint+(0.53f+0.16f*primary-0.16f*reserve)*(1.0f-endpoint);
    float ratio=span*desired/max(1.e-12f,cap-target);
    float color=desired*rawChromaGain(ratio,0.90f);
    // Keep near-white light and its residual noise on the luminance slope.
    // A narrow transition exaggerates small differences in pale highlights.
    // Above diffuse white, retain some scene chroma even when the
    // shoulder has very little slope. Keep the transition broad in Y
    // and attenuate it for colours with a distant minimum channel.
    float sat=spread/peak;
    float evidence=rawUnitRamp(0.24f,0.65f,sat);
    float pale=rawUnitRamp(.04f,.23f,sat)*(1.0f-rawUnitRamp(.23f,.47f,sat));
    evidence+=(1.0f-evidence)*pale*(.055f+.135f*rawUnitRamp(.70f,1.52f,y));
    if (evidence>=1.0f) return color;
    float secant=(endpoint-target)/max(span,1.e-7f);
    if (span<0.002f) {
        float slope=rawShoulderSlope(y+0.5f*span,reserve);
        secant=slope+(secant-slope)*rawUnitRamp(0.0005f,0.002f,span);
    }
    float grey=max(0.0f,min(desired,secant));
    return grey+(color-grey)*evidence;
}

// After creative controls, impose BOTH bounds with one scalar. An already
// rendered colour is the starting point, never re-knee its existing chroma.
RAW_FN float rawOccupancy(float r,float g,float b,float y) {
    float hi=(max(r,max(g,b))-y)/max(1.e-12f,1.0f-y);
    float lo=(y-min(r,min(g,b)))/max(1.e-12f,y);
    return rawSmoothMax(hi,lo,0.01f);
}
RAW_FN float rawOutputGain(float r,float g,float b,float y,float prior) {
    float ratio=rawOccupancy(r,g,b,y);
    return rawChromaGain(ratio,max(0.90f,min(1.0f,prior)));
}
#undef RAW_FN

#ifndef __cplusplus
float profileContrastCurve(float value, float signedControl) {
    float v = clamp(value, 0.0, 1.0);
    float factor = exp2(clamp(signedControl, -1.0, 1.0) * 0.75);
    if (abs(factor - 1.0) < 1.0e-4) return v;
    if (v < 0.5) return 0.5 * pow(max(0.0, 2.0 * v), factor);
    return 1.0 - 0.5 * pow(max(0.0, 2.0 * (1.0 - v)), factor);
}

vec3 rawProfileContrast(vec3 rgb, float contrast) {
    float contrastControl = clamp(contrast, -1.0, 1.0);
    if (abs(contrastControl) < 1.0e-4) return rgb;
    float y = max(0.0, dot(rgb, vec3(0.2126, 0.7152, 0.0722)));
    float mappedY = profileContrastCurve(y, contrastControl);
    float scale = y > 1.0e-6 ? mappedY / y : 1.0;
    return rgb * scale;
}

vec3 rawDisplayTone(vec3 rgb,float reserve) {
    if (any(isnan(rgb)) || any(isinf(rgb))) return vec3(0.0);
    float y=rawY(rgb.r,rgb.g,rgb.b);
    if (!(y>1.e-12)) return vec3(0.0);
    float cone=rawConeGain(rgb.r,rgb.g,rgb.b,y);
    float peak=y+cone*(rawPeak(rgb.r,rgb.g,rgb.b,y)-y);
    float target=rawShoulder(y,reserve);
    float gain=cone*rawOpponentGain(y,target,peak,reserve,cone*(max(rgb.r,max(rgb.g,rgb.b))-min(rgb.r,min(rgb.g,rgb.b))));
    return vec3(target)+(rgb-vec3(y))*gain;
}
vec3 rawOutputGamut(vec3 rgb,vec3 original) {
    if (any(isnan(rgb)) || any(isinf(rgb))) return vec3(0.0);
    float y=rawY(rgb.r,rgb.g,rgb.b);
    if (y<=0.0 || y>=1.0) return vec3(clamp(y,0.0,1.0));
    float prior=rawOccupancy(original.r,original.g,original.b,rawY(original.r,original.g,original.b));
    float gain=rawOutputGain(rgb.r,rgb.g,rgb.b,y,prior);
    return clamp(vec3(y)+(rgb-vec3(y))*gain,0.0,1.0);
}
#endif
