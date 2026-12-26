// Shared by the CPU demosaicer and GLSL 450. Inputs are scene-linear, before WB.
#ifndef BNCAM_CFA_RECONSTRUCTION
#define BNCAM_CFA_RECONSTRUCTION
#ifdef __cplusplus
#include <algorithm>
#include <cmath>
namespace bncam::cfa {
using std::abs;
using std::max;
using std::min;
using std::sqrt;
#define CFA_FN inline
#else
#define CFA_FN
#endif

struct CfaPatch {
    float c, l, r, u, d, ll, rr, uu, dd, nw, ne, sw, se;
};
struct CfaResult {
    float value, malvar, amaze, directionEnergy;
};

CFA_FN float cfaRamp(float lo, float hi, float x) {
    float t = min(1.0f, max(0.0f, (x - lo) / (hi - lo)));
    return t * t * (3.0f - 2.0f * t);
}

// kind 0 = green at R/B, 1 = opposite diagonal, 2/3 = horizontal/vertical at G.
// Paired taps always straddle the missing phase. A noisy pair is not an edge.
CFA_FN CfaResult cfaResolve(CfaPatch p, int kind, float m, float a, float pm, float pa,
                            float centerVariance, float shot, float readVariance) {
    bool axial = kind >= 2;
    float l = kind == 1 ? p.nw : (kind == 3 ? p.u : p.l);
    float r = kind == 1 ? p.se : (kind == 3 ? p.d : p.r);
    float u = kind == 1 ? p.ne : (axial ? l : p.u);
    float d = kind == 1 ? p.sw : (axial ? r : p.d);
    float first = 0.5f * (l + r), second = 0.5f * (u + d);
    float mean = 0.5f * (first + second);
    float variance = readVariance + shot * max(0.0f, mean);
    float gx = abs(r - l), gy = abs(d - u);
    float floor2 = 4.0f * variance + 1.0e-12f;
    float w = (gy * gy + floor2) / (gx * gx + gy * gy + 2.0f * floor2);
    float base = second + w * (first - second);
    float split = abs(first - second);
    float orientation = abs(2.0f * w - 1.0f);
    float width = w * gx + (1.0f - w) * gy + (1.0f - orientation) * split;
    float energy = axial ? 0.5f : 0.5f * (w * w + (1.0f - w) * (1.0f - w));

    // The pair mean is shared by the MHC candidate and its support. Only
    // the difference of those tap weights contributes to residual variance.
    float crossEnergy = kind == 0 ? 0.3125f : (kind == 1 ? 0.703125f : 0.4921875f);
    float residualVariance = centerVariance * crossEnergy +
            variance * (axial ? 0.0f : max(0.0f, energy - 0.25f));
    float sigma = sqrt(residualVariance + 0.25f * variance + 1.0e-12f);
    float farX = p.rr - p.ll, farY = p.dd - p.uu;
    float dx = kind == 1 ? 0.5f * (farX + farY) : (kind == 3 ? farY : farX);
    float dy = kind == 1 ? 0.5f * (farY - farX) : (axial ? dx : farY);
    // Signed agreement on the same axis protects real detail, even with no
    // luminance contrast. A strong transition in the donor alone is suspect.
    float aligned = max(0.0f, (r - l) * dx + (d - u) * dy);
    float agreement = min(1.0f, 2.0f * aligned /
            (gx * gx + gy * gy + dx * dx + dy * dy + floor2));
    float curvature = abs(2.0f * p.c - p.ll - p.rr) + abs(2.0f * p.c - p.uu - p.dd);
    float donor = max(curvature, abs(dx) + abs(dy));
    float mismatch = (1.0f - agreement) * cfaRamp(2.0f * sigma, 6.0f * sigma + width, donor);
    float texture = max(max(gx, gy), split);
    float flatGate = 1.0f - cfaRamp(2.0f * sigma, 5.0f * sigma, max(texture, donor * 0.5f));
    float disagreement = abs(m - a) * cfaRamp(0.0f, 0.1f, min(pm, pa));
    float tolerance = 0.5f * width + (0.08f + 0.20f * agreement) * texture;
    // A one-pixel stroke may have NO samples of the missing primary
    // on its crest. Require a second plane on that crest and agreement
    // of both flanks with the donor's two-pixel cross section.
    float row = min(abs(p.l-p.c),abs(p.r-p.c));
    float col = min(abs(p.u-p.c),abs(p.d-p.c));
    float vertical = col + abs(p.l-p.ll) + abs(p.r-p.rr);
    float horizontal = row + abs(p.u-p.uu) + abs(p.d-p.dd);
    float contrast = max(abs(p.c-0.5f*(p.u+p.d)),abs(p.c-0.5f*(p.l+p.r)));
    float stroke = cfaRamp(4.0f*sigma, 9.0f*sigma, contrast) *
            (1.0f-cfaRamp(4.0f*sigma+0.12f*contrast, 8.0f*sigma+0.45f*contrast,
                          min(vertical,horizontal)));
    float hi = max(max(l,r),max(u,d)), lo = min(min(l,r),min(u,d));
    float span = hi-lo;
    float oppositeCost = 0.5f * (abs(l - r) * w + abs(u - d) * (1.0f - w));
    float risk[2];
    for (int i = 0; i < 2; ++i) {
        float v = i == 0 ? m : a;
        float z = i == 0 ? sigma : sqrt(sigma * sigma + 0.5f * variance);
        // Opposite signs of the two one-pixel steps, repeated on a two-pixel
        // same-colour baseline. Require disagreement or unsupported transfer too.
        float phase = w * max(0.0f, abs(v - first) - 0.5f * gx) +
                      (1.0f - w) * max(0.0f, abs(v - second) - 0.5f * gy);
        float excursion = abs(v - base) - tolerance;
        float outside = cfaRamp(1.5f * z, 4.0f * z + 0.12f * width, excursion);
        float inconsistent = max(mismatch, cfaRamp(2.0f * z, 5.0f * z + width, disagreement));
        float zipper = inconsistent * cfaRamp(z, 3.5f * z + oppositeCost, phase);
        // Gate only the correction term in sensor-noise dominated regions.
        float noise = (variance + centerVariance > 0.0f ? flatGate : 0.0f) * (1.0f - cfaRamp(z, 3.0f * z, abs(v - mean)));
        float supported = stroke * (1.0f-cfaRamp(3.0f*z+0.15f*contrast,
                                                    6.0f*z+0.55f*contrast,abs(v-p.c)));
        // A colour-difference estimate may lie anywhere between the flank
        // and the measured crest at a stroke endpoint.
        if (i == 1) {
            float beyond = abs(v-0.5f*(p.c+base)) - 0.5f*abs(p.c-base);
            supported = max(supported,stroke*(1.0f-cfaRamp(2.0f*z,5.0f*z+0.1f*contrast,beyond)));
        }
        // At corners, a single quiet diagonal may belong to the other
        // side. Keep in-range candidates when both directions disagree.
        float junction = cfaRamp(2.0f*z, 5.0f*z+0.25f*span, split) *
                (1.0f-cfaRamp(z, 3.0f*z, max(v-hi,lo-v)));
        float continuity = cfaRamp(3.0f*z, 7.0f*z, span) *
                (1.0f-cfaRamp(3.0f*z,6.0f*z+0.12f*span,abs(v-p.c)+row+col));
        risk[i] = max(max(outside, zipper)*(1.0f-max(continuity,max(supported,junction))),
                      noise*(i == 0 ? 0.85f : 0.65f));
    }
    float rm = 1.0f - risk[0], ra = 1.0f - risk[1];
    float wm = pm * rm, wa = pa * ra;
    // Unreliable candidates lose authority twice: selection and correction.
    // The unsupported remainder goes to the coherent same-plane pair(s).
    float denom = max(1.0e-8f, wm + wa);
    CfaResult result;
    result.malvar = (wm / denom) * rm;
    result.amaze = (wa / denom) * ra;
    result.directionEnergy = energy;
    result.value = base + result.malvar * (m - base) + result.amaze * (a - base);
    return result;
}

#undef CFA_FN
#ifdef __cplusplus
}
#endif
#endif
