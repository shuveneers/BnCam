#pragma once
#include "SoftHighlightTone.h"
#include "RawCameraAdaptiveColorAuthority.h"

namespace bncam::color {
// A complete Camera2 solution is indivisible. Static DNG fallback remains available
// when no exact pair exists; it must not rescale/blend an available exact pair.
inline RawAdaptiveColorAuthorityPlan exactCamera2Authority(const std::array<float,9>& matrix) {
    RawAdaptiveColorAuthorityPlan out{};
    out.ready = true;
    out.exactFrameWeight = 1.0f;
    out.effectivePostWbMatrix = matrix;
    out.status = "EXACT_CAMERA2_PAIR_UNMODIFIED";
    return out;
}

inline highlight::GamutProtectionResult preserveSignedSceneColor(const highlight::Rgb& rgb) {
    highlight::GamutProtectionResult out{};
    out.rgb = highlight::finiteRgb(rgb) ? rgb : highlight::Rgb{};
    out.applied = !highlight::finiteRgb(rgb);
    out.excursion = std::min({rgb.r,rgb.g,rgb.b}) < -highlight::kCcmNegativeTolerance;
    out.preservedLuma = highlight::luma(out.rgb);
    return out;
}

// Standalone cone projection for diagnostics. softHighlightTone already
// includes this operation, so production callers pass it signed scene RGB.
inline highlight::Rgb mapSceneToKhronosInput(highlight::Rgb rgb) {
    if (!highlight::finiteRgb(rgb)) return {};
    const float y=tone::rawY(rgb.r,rgb.g,rgb.b);
    if (!(y>1.e-12f)) return {};
    const float gain=tone::rawConeGain(rgb.r,rgb.g,rgb.b,y);
    if (gain==1.f) return rgb;
    for (int k=0;k<3;++k) rgb[k]=y+(rgb[k]-y)*gain;
    return rgb;
}
} // namespace bncam::color
