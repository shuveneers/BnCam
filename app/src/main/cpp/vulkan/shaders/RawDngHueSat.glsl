// ---- Phase 2 calibrated DNG ProfileHueSatMap --------------------------------
// The upstream matrix is already the paired DNG ForwardMatrix characterization represented in
// linear sRGB. These fixed matrices only bridge that PCS representation to/from linear RIMM.
vec3 hsmLinearSrgbToRimm(vec3 rgb) {
    return vec3(
        0.529364575 * rgb.r + 0.330145317 * rgb.g + 0.140532947 * rgb.b,
        0.098381997 * rgb.r + 0.873443911 * rgb.g + 0.028163017 * rgb.b,
        0.016878012 * rgb.r + 0.117656626 * rgb.g + 0.865257607 * rgb.b);
}
vec3 hsmRimmToLinearSrgb(vec3 rgb) {
    return vec3(
         2.034043804 * rgb.r - 0.727518881 * rgb.g - 0.306684004 * rgb.b,
        -0.228832038 * rgb.r + 1.231781960 * rgb.g - 0.002926809 * rgb.b,
        -0.008560528 * rgb.r - 0.153305031 * rgb.g + 1.162105494 * rgb.b);
}
float hsmSrgbEncode(float x) {
    x = clamp(x, 0.0, 1.0);
    return x <= 0.0031308 ? 12.92 * x : 1.055 * pow(x, 1.0 / 2.4) - 0.055;
}
float hsmSrgbDecode(float x) {
    x = clamp(x, 0.0, 1.0);
    return x <= 0.04045 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4);
}
vec3 hsmRgbToHsv(vec3 rgb) {
    float mx = max(rgb.r, max(rgb.g, rgb.b));
    float mn = min(rgb.r, min(rgb.g, rgb.b));
    float d = mx - mn;
    float h = 0.0;
    if (d > 1.0e-12) {
        if (mx == rgb.r) h = 60.0 * mod((rgb.g - rgb.b) / d, 6.0);
        else if (mx == rgb.g) h = 60.0 * (((rgb.b - rgb.r) / d) + 2.0);
        else h = 60.0 * (((rgb.r - rgb.g) / d) + 4.0);
    }
    h = mod(h + 360.0, 360.0);
    float sat = mx > 1.0e-12 ? d / mx : 0.0;
    return vec3(h, clamp(sat, 0.0, 1.0), max(0.0, mx));
}
vec3 hsmHsvToRgb(vec3 hsv) {
    float h = mod(hsv.x + 360.0, 360.0);
    float sat = clamp(hsv.y, 0.0, 1.0);
    float val = max(0.0, hsv.z);
    float c = val * sat;
    float x = c * (1.0 - abs(mod(h / 60.0, 2.0) - 1.0));
    float m = val - c;
    vec3 rgb;
    if (h < 60.0) rgb = vec3(c, x, 0.0);
    else if (h < 120.0) rgb = vec3(x, c, 0.0);
    else if (h < 180.0) rgb = vec3(0.0, c, x);
    else if (h < 240.0) rgb = vec3(0.0, x, c);
    else if (h < 300.0) rgb = vec3(x, 0.0, c);
    else rgb = vec3(c, 0.0, x);
    return rgb + vec3(m);
}
bool hsmProfileEnabled() { return hueSatProfile[0] > 0.5; }
uint hsmH() { return uint(max(1.0, floor(hueSatProfile[1] + 0.5))); }
uint hsmS() { return uint(max(2.0, floor(hueSatProfile[2] + 0.5))); }
uint hsmV() { return uint(max(1.0, floor(hueSatProfile[3] + 0.5))); }
uint hsmEncoding() { return uint(clamp(floor(hueSatProfile[4] + 0.5), 0.0, 1.0)); }
uint hsmEntryCount() { return uint(max(1.0, floor(hueSatProfile[8] + 0.5))); }
uint hsmCellIndex(uint h, uint sat, uint val) { return (val * hsmH() + h) * hsmS() + sat; }
vec3 hsmTableEntry(uint cell) {
    uint base1 = 16u + cell * 3u;
    vec3 a = vec3(hueSatProfile[base1], hueSatProfile[base1 + 1u], hueSatProfile[base1 + 2u]);
    if (hueSatProfile[7] <= 0.5) return a;
    uint base2 = 16u + hsmEntryCount() * 3u + cell * 3u;
    vec3 b = vec3(hueSatProfile[base2], hueSatProfile[base2 + 1u], hueSatProfile[base2 + 2u]);
    float w1 = clamp(hueSatProfile[5], 0.0, 1.0);
    float w2 = clamp(hueSatProfile[6], 0.0, 1.0);
    float sumW = max(1.0e-8, w1 + w2);
    return (w1 * a + w2 * b) / sumW;
}
vec3 hsmLerp(vec3 a, vec3 b, float t) { return a + (b - a) * clamp(t, 0.0, 1.0); }
vec3 hsmSample(float hueDegrees, float saturation, float linearValue) {
    uint H = hsmH(); uint S = hsmS(); uint V = hsmV();
    float hueCoord = (mod(hueDegrees + 360.0, 360.0) / 360.0) * float(H);
    float hueFloor = floor(hueCoord);
    uint h0 = uint(hueFloor) % H; uint h1 = (h0 + 1u) % H; float hf = hueCoord - hueFloor;
    float satCoord = clamp(saturation, 0.0, 1.0) * float(S - 1u);
    uint s0 = uint(floor(satCoord)); uint s1 = min(s0 + 1u, S - 1u); float sf = satCoord - float(s0);
    float lookupV = clamp(linearValue, 0.0, 1.0);
    if (V > 1u && hsmEncoding() == 1u) lookupV = hsmSrgbEncode(lookupV);
    float valCoord = V > 1u ? lookupV * float(V - 1u) : 0.0;
    uint v0 = uint(floor(valCoord)); uint v1 = min(v0 + 1u, V - 1u); float vf = valCoord - float(v0);
    vec3 c000 = hsmLerp(hsmTableEntry(hsmCellIndex(h0,s0,v0)), hsmTableEntry(hsmCellIndex(h1,s0,v0)), hf);
    vec3 c010 = hsmLerp(hsmTableEntry(hsmCellIndex(h0,s1,v0)), hsmTableEntry(hsmCellIndex(h1,s1,v0)), hf);
    vec3 c001 = hsmLerp(hsmTableEntry(hsmCellIndex(h0,s0,v1)), hsmTableEntry(hsmCellIndex(h1,s0,v1)), hf);
    vec3 c011 = hsmLerp(hsmTableEntry(hsmCellIndex(h0,s1,v1)), hsmTableEntry(hsmCellIndex(h1,s1,v1)), hf);
    return hsmLerp(hsmLerp(c000,c010,sf), hsmLerp(c001,c011,sf), vf);
}
vec3 applyCalibratedDngHueSatMap(vec3 pairedLinearSrgb, out bool applied) {
    applied = false;
    if (!hsmProfileEnabled()) return pairedLinearSrgb;
    // HSM HSV coordinates are [0,1]. Preserve BnCam scene-linear headroom by factoring out a
    // common RIMM scale, applying the calibrated map to the normalized chromaticity/value ratio,
    // then restoring that scale before the final gamut-protection stage.
    // linear sRGB is only the paired PCS transport representation. Preserve signed
    // components until the wider RIMM conversion; clamping in sRGB would discard valid
    // profile gamut before the calibrated HSM sees it.
    vec3 rimm = max(hsmLinearSrgbToRimm(pairedLinearSrgb), vec3(0.0));
    float headroom = max(1.0, max(rimm.r, max(rimm.g, rimm.b)));
    vec3 hsv = hsmRgbToHsv(rimm / headroom);
    vec3 delta = hsmSample(hsv.x, hsv.y, hsv.z);
    hsv.x = mod(hsv.x + delta.x + 360.0, 360.0);
    hsv.y = clamp(hsv.y * max(0.0, delta.y), 0.0, 1.0);
    bool encodedValue = hsmV() > 1u && hsmEncoding() == 1u;
    float valueDomain = encodedValue ? hsmSrgbEncode(hsv.z) : max(0.0, hsv.z);
    valueDomain = min(1.0, valueDomain * max(0.0, delta.z));
    hsv.z = encodedValue ? hsmSrgbDecode(valueDomain) : valueDomain;
    vec3 correctedRimm = hsmHsvToRgb(hsv) * headroom;
    applied = true;
    return hsmRimmToLinearSrgb(correctedRimm);
}

