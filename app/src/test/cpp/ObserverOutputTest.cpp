#include "../../main/cpp/ObserverOutput.h"

// No Android or standard-library dependencies. Exercise the exact publication operation
// on every possible RAW16 code including codes above nominal white and below black.
struct Owner { unsigned short* data; int generation; };
struct Stats {
    int framesUsedForDng = 2, framesMerged = 2, supportAccepted = 1;
    bool anchorOnly = false, mergeOutputCreated = true, mergeAttempted = true;
    int fusionGrid = 1;
    double spectraFusionVarianceScale = .5, spectraFusionVarianceP10, spectraFusionVarianceP50, spectraFusionVarianceP90;
    double spectraEffectiveFrameCount = 2, spectraEffectiveFrameCountP10, spectraEffectiveFrameCountP50, spectraEffectiveFrameCountP90;
};

extern "C" int observerTest() {
    static unsigned short raw[65536], scratch[65536];
    for (unsigned i=0; i<65536; ++i) {
        raw[i] = static_cast<unsigned short>(i);
        scratch[i] = static_cast<unsigned short>(65535-i);
    }
    Owner anchor{raw, 42}, output{scratch, 41};
    bncam::observer::publishAnchor(anchor, output);
    if (output.data != raw || output.generation != 42 || anchor.data != scratch) return 1;
    for (unsigned i=0; i<65536; ++i) if (output.data[i] != i) return 2;
    Stats stats;
    bncam::observer::singleImage(stats);
    if (stats.framesUsedForDng != 1 || stats.framesMerged != 1 || stats.supportAccepted ||
        stats.mergeAttempted || stats.mergeOutputCreated || !stats.anchorOnly) return 3;
    if (stats.spectraFusionVarianceScale != 1 || stats.spectraEffectiveFrameCount != 1 ||
        stats.fusionGrid || stats.spectraEffectiveFrameCountP10 != 1 || stats.spectraFusionVarianceP90 != 1) return 4;
    return 0;
}
int main() { return observerTest(); }
