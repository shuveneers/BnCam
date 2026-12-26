#pragma once
#include "SpectraNoisePropagation.h"
#include <iomanip>
#include <sstream>

namespace bncam::physical {
// Sparse statistics of the actual two missing-component kernels. The
// fractional tile ID is exactly representable even at tile 191 (15 bits).
struct ReconstructionWeights {
    double malvar = 0, amaze = 0, energy = 0;
    unsigned count = 0;
    void observe(unsigned code) {
        malvar += (code & 31u) / 31.;
        amaze += ((code >> 5) & 31u) / 31.;
        energy += .25 + ((code >> 10) & 15u) / 60.;
        ++count;
    }
};

struct ReconstructionField {
    ReconstructionWeights mean{};
    std::array<ReconstructionWeights,192> tiles{};
    void collect(const std::vector<float>& data) {
        for (size_t i=0; i+7<data.size(); i+=8) {
            float key = data[i+4];
            if (!(key >= 0 && key < 192)) continue;
            unsigned tile = unsigned(key);
            unsigned code = unsigned((key - tile) * 32768.f + .5f);
            if (code >= 16384u) continue;
            mean.observe(code);
            tiles[tile].observe(code);
        }
    }
};

// Frozen-weight estimate for stationary independent input planes. Use tap
// products at the SAME sensel for MHC: measured/corrected terms scale by q,
// shared correction/correction terms by q^2. The directional interpolant
// shares all positive taps. Only its zero-sum imbalance adds new energy.
inline spectra2::Covariance3 protectedCovariance(double r, double g, double b,
                                                 const ReconstructionWeights& weights) {
    using namespace spectra2;
    double n = std::max(1u, weights.count);
    double a = std::clamp(weights.amaze/n, 0., 1.);
    double q = std::clamp(weights.malvar / std::max(1.e-9, n-weights.amaze), 0., 1.);
    // Half of missing components are axial pairs with constant energy 1/2.
    double pair = std::clamp(2.*weights.energy/n - .5, .25, .5);
    double e = .25 + (pair-.25)*(1.-q)*(1.-q);
    double qq = q*q;
    Covariance3 c = diagonalCovariance(
            (.5+.25*e)*r + qq*(.24609375*g+.17578125*b),
            (.5+.5*e)*g + qq*.078125*(r+b),
            (.5+.25*e)*b + qq*(.24609375*g+.17578125*r));
    c.at(0,1)=c.at(1,0)=q*(.125*r+.3125*g)+qq*.1171875*b;
    c.at(1,2)=c.at(2,1)=q*(.125*b+.3125*g)+qq*.1171875*r;
    c.at(0,2)=c.at(2,0)=q*.1875*(r+b)+qq*.2109375*g;
    if (a > 0) {
        // AMaZE's nonlinear guide has no fixed Jacobian. A convex covariance
        // envelope bounds the shared-input blend (Jensen), without inventing
        // independent frames or perfect correlation across colour planes.
        auto proxy = multiply(demosaicNoiseTransferMatrix(DemosaicModel::AmazeInspired),
                              diagonalCovariance(r,g,b));
        for (int i=0;i<9;++i) c.values[i] += a*(proxy.values[i]-c.values[i]);
    }
    return c;
}

inline spectra2::NoiseState propagateProtected(const spectra2::NoiseState& input,
        const spectra2::NoiseState& prior, const ReconstructionField& field) {
    if (!field.mean.count || !(prior.confidence > 0)) return prior;
    const auto& c = input.covariance;
    for (int i=0;i<3;i++) for (int j=0;j<3;j++)
        if (!std::isfinite(c.at(i,j)) || (i==j ? c.at(i,j)<0 : c.at(i,j)!=0)) return prior;
    // Average covariances after evaluating the local kernel. Squaring a
    // frame-wide weight would underestimate energy across dissimilar tiles.
    spectra2::Covariance3 result{};
    unsigned count = 0;
    for (const auto& tile : field.tiles) {
        if (!tile.count) continue;
        auto local = protectedCovariance(c.at(0,0),c.at(1,1),c.at(2,2),tile);
        for (int k=0;k<9;++k) result.values[k] += local.values[k]*tile.count;
        count += tile.count;
    }
    if (count) {
        for (auto& coefficient : result.values) coefficient /= count;
    } else {
        result = protectedCovariance(c.at(0,0),c.at(1,1),c.at(2,2),field.mean);
    }
    return spectra2::makeState("POST_DEMOSAIC_RGB","CFA_ADAPTIVE_SHARED_TAPS","APPROXIMATE",
            prior.confidence,result);
}

// Diagnostic prediction only; never a filter input. Kernel energy roots are NOT a colour transform:
// covariance requires products of coefficients at the SAME CFA sample.
// Exact phase-averaged interior covariance for independent, locally stationary
// CFA noise. Spatial covariance/borders and adaptive demosaicers remain estimates.
inline spectra2::NoiseState propagateFixedDemosaic(
        const spectra2::NoiseState& input, spectra2::DemosaicModel model,
        const spectra2::NoiseState& fallback) {
    using namespace spectra2;
    if(model!=DemosaicModel::Malvar2004 && model!=DemosaicModel::Bilinear) return fallback;
    for(int r=0;r<3;++r) for(int c=0;c<3;++c) {
        double v=input.covariance.at(r,c);
        if(!std::isfinite(v) || (r==c ? v<=0 : v!=0)) return fallback;
    }
    const double r=input.covariance.at(0,0),g=input.covariance.at(1,1),b=input.covariance.at(2,2);
    Covariance3 cov=diagonalCovariance(.5625*r,.625*g,.5625*b);
    if(model==DemosaicModel::Malvar2004) {
        cov.at(0,0)+=.24609375*g+.17578125*b;
        cov.at(1,1)+=.078125*(r+b);
        cov.at(2,2)+=.24609375*g+.17578125*r;
        cov.at(0,1)=cov.at(1,0)=.125*r+.3125*g+.1171875*b;
        cov.at(1,2)=cov.at(2,1)=.1171875*r+.3125*g+.125*b;
        cov.at(0,2)=cov.at(2,0)=.1875*(r+b)+.2109375*g;
    }
    // Preserve the existing uncertainty discount; exact kernel overlap does not
    // make a spatially averaged, scene-independent noise model perfectly certain.
    return makeState("POST_DEMOSAIC_RGB", "PHYSICAL_FIXED_KERNEL_OVERLAP",
                     "PROPAGATED", fallback.confidence, cov);
}

// Deliberately separate from chroma::Model / luma::Model and Vulkan requests.
// Preserves provenance and corrected prediction without authorizing pixel changes.
struct NoisePrediction {
    spectra2::NoiseState state{};
    double sourceConfidence = 0;
    bool valid = false;
};
inline NoisePrediction predictNoiseOnly(const spectra2::NoiseState& input,
        spectra2::DemosaicModel model, const spectra2::NoiseState& legacy,
        bool physicalAvailable) {
    NoisePrediction prediction{};
    prediction.sourceConfidence = legacy.confidence;
    if(!physicalAvailable || !std::isfinite(legacy.confidence) ||
       legacy.confidence<=0 || legacy.confidence>1) return prediction;
    if(model!=spectra2::DemosaicModel::Malvar2004 &&
       model!=spectra2::DemosaicModel::Bilinear) return prediction;
    // No synthetic trust or repaired covariance is substituted for invalid evidence.
    for(int r=0;r<3;++r) for(int c=0;c<3;++c) {
        const double v=input.covariance.at(r,c);
        if(!std::isfinite(v) || (r==c ? v<=0 : v!=0)) return prediction;
    }
    const auto state=propagateFixedDemosaic(input,model,legacy);
    if(!std::isfinite(state.varianceY) || !std::isfinite(state.varianceRG) ||
       !std::isfinite(state.varianceBG) || !std::isfinite(state.covarianceRgBg) ||
       state.varianceY<=0 || state.varianceRG<=0 || state.varianceBG<=0 ||
       std::abs(state.covarianceRgBg)>std::sqrt(state.varianceRG)*std::sqrt(state.varianceBG))
        return prediction;
    prediction.state=state;
    prediction.valid=true;
    return prediction;
}
inline std::string formatNoisePredictionOnly(const spectra2::NoiseState& input,
        spectra2::DemosaicModel model, const spectra2::NoiseState& legacy,
        bool physicalAvailable, bool eligible) {
    if(!eligible) return {};
    const auto p=predictNoiseOnly(input,model,legacy,physicalAvailable);
    std::ostringstream out;
    out << std::setprecision(17)
        << "; physicalNoisePredictionOnly={appliedToPixels=false;filterBaseline=8aee2d2"
        << ";valid=" << (p.valid?"true":"false")
        << ";sourceConfidence=" << p.sourceConfidence
        << ";modelConfidence=" << p.state.confidence
        << ";method=" << (p.valid?p.state.method:"UNAVAILABLE_OR_UNSUPPORTED_EVIDENCE")
        << ";varianceY=" << p.state.varianceY << ";varianceRG=" << p.state.varianceRG
        << ";varianceBG=" << p.state.varianceBG << ";covarianceRgBg=" << p.state.covarianceRgBg << "}";
    return out.str();
}
}
