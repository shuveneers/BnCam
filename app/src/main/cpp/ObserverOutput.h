#pragma once

namespace bncam::observer {
// Exchange complete allocation handles, never sample values. The previous publication
// storage becomes scratch for the next command after this generation is invalidated.
template<class Owner>
constexpr void publishAnchor(Owner& canonical, Owner& published) {
    Owner scratch = published;
    published = canonical;
    canonical = scratch;
}

template<class Stats>
void singleImage(Stats& s) {
    s.framesUsedForDng = s.framesMerged = 1;
    s.anchorOnly = true;
    s.mergeOutputCreated = s.mergeAttempted = false;
    s.supportAccepted = 0;
    s.fusionGrid = {};
    s.spectraFusionVarianceScale = 1.0;
    s.spectraFusionVarianceP10 = s.spectraFusionVarianceP50 = s.spectraFusionVarianceP90 = 1.0;
    s.spectraEffectiveFrameCount = 1.0;
    s.spectraEffectiveFrameCountP10 = s.spectraEffectiveFrameCountP50 = s.spectraEffectiveFrameCountP90 = 1.0;
}
}
