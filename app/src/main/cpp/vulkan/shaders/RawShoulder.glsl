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
#ifndef __cplusplus
vec3 rawDisplayTone(vec3 rgb, float reserve) {
    if (any(isnan(rgb)) || any(isinf(rgb))) return vec3(0.0);
    float y = dot(rgb, vec3(0.2126,0.7152,0.0722));
    if (y <= 1e-8) return vec3(0.0);
    float lo = min(rgb.r,min(rgb.g,rgb.b));
    if (lo < 0.0) rgb = max(vec3(0.0), vec3(y)+(rgb-vec3(y))*(y/(y-lo)));
    float peak = max(rgb.r,max(rgb.g,rgb.b));
    if (peak <= 0.44) return rgb;
    lo = min(rgb.r,min(rgb.g,rgb.b));
    float offset = (lo < 0.08 ? lo-6.25*lo*lo : 0.04)*smoothstep(0.44,0.60,peak);
    rgb -= offset;
    peak -= offset;
    if (peak <= 0.60) return rgb;
    y = dot(rgb,vec3(0.2126,0.7152,0.0722));
    float target = rawShoulder(y,reserve);
    // Map both endpoints of the opponent vector. A single chroma gain
    // preserves hue without promoting a bright primary to display white.
    float span = peak-y;
    float gain = target/max(y,1e-8);
    float secant = (rawShoulder(peak,reserve)-target)/max(span,1e-6);
    gain = mix(gain,min(gain,secant),smoothstep(0.0,0.015,span));
    return vec3(target)+(rgb-vec3(y))*gain;
}
#endif
