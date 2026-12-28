#include "RawDomain.h"
#include "vulkan/shaders/SignedRaw.h"
#include <atomic>
#include "RawCfaLevelMapping.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <iomanip>
#include <limits>
#include <sstream>
#include <vector>

#include <android/log.h>
#include <opencv2/imgcodecs.hpp>

#define RAW_DOMAIN_LOG_TAG "BnCam_RawDomain"
#define RAW_DOMAIN_LOGI(...) __android_log_print(ANDROID_LOG_INFO, RAW_DOMAIN_LOG_TAG, __VA_ARGS__)
#define RAW_DOMAIN_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, RAW_DOMAIN_LOG_TAG, __VA_ARGS__)

namespace {

RawChannelDistribution distribution(std::vector<float>& values) {
    RawChannelDistribution out{};
    if (values.empty()) return out;
    std::sort(values.begin(), values.end());
    const size_t n = values.size();
    const auto at = [&](double percentile) -> float {
        const size_t index = std::min(n - 1u, static_cast<size_t>(std::floor(percentile * static_cast<double>(n - 1u))));
        return values[index];
    };
    out.min = values.front();
    out.p0_1 = at(0.001);
    out.p1 = at(0.01);
    out.median = at(0.50);
    out.p99 = at(0.99);
    out.max = values.back();
    return out;
}

std::string array4(const std::array<float, 4>& values, int precision = 3) {
    std::ostringstream out;
    out << std::fixed << std::setprecision(precision)
        << values[0] << "," << values[1] << "," << values[2] << "," << values[3];
    return out.str();
}

std::string array9(const std::array<float, 9>& values) {
    std::ostringstream out;
    out << std::fixed << std::setprecision(5);
    for (size_t i = 0; i < values.size(); ++i) {
        if (i > 0) out << ",";
        out << values[i];
    }
    return out.str();
}

std::string intArray4(const std::array<int, 4>& values) {
    std::ostringstream out;
    out << values[0] << "," << values[1] << "," << values[2] << "," << values[3];
    return out.str();
}

std::string distributionText(const RawChannelDistribution& stats) {
    std::ostringstream out;
    out << std::fixed << std::setprecision(5)
        << "min=" << stats.min
        << ",p0.1=" << stats.p0_1
        << ",p1=" << stats.p1
        << ",median=" << stats.median
        << ",p99=" << stats.p99
        << ",max=" << stats.max;
    return out.str();
}

std::string joinPath(const std::string& directory, const std::string& filename) {
    if (directory.empty()) return filename;
    const char last = directory.back();
    return directory + ((last == '/' || last == '\\') ? "" : "/") + filename;
}

void resolveRawCfaContractInPlace(RawDomainInfo& info) noexcept {
    info.cfaContract = bncam::raw::resolveCfaContract(
            info.sensorCfaPattern,
            info.cfaOffsetX,
            info.cfaOffsetY);
    info.effectiveCfaPattern = info.cfaContract.effectiveBayerPattern;
}

} // namespace

bool rawCfaIsStandardBayer(int cfaPattern) noexcept {
    return bncam::raw::isStandardBayerArrangement(cfaPattern);
}

int effectiveCfaPatternAtOrigin(int sensorCfaPattern, int cfaOffsetX, int cfaOffsetY) {
    return bncam::raw::effectiveBayerPatternAtOrigin(
            sensorCfaPattern, cfaOffsetX, cfaOffsetY);
}

const char* rawCfaPatternName(int cfaPattern) {
    return bncam::raw::cfaArrangementName(cfaPattern);
}

const char* rawCfaContractKindName(bncam::raw::RawCfaContractKind kind) {
    return bncam::raw::cfaContractKindName(kind);
}

const char* rawSourceFormatName(RawSourceFormat sourceFormat) {
    switch (sourceFormat) {
        case RawSourceFormat::RAW10: return "RAW10";
        case RawSourceFormat::RAW_SENSOR: return "RAW_SENSOR";
        case RawSourceFormat::RAW16_MASTER: return "RAW16_MASTER";
        default: return "UNKNOWN";
    }
}

const char* rawStorageAlignmentName(RawStorageAlignment alignment) {
    switch (alignment) {
        case RawStorageAlignment::RIGHT_JUSTIFIED: return "RIGHT_JUSTIFIED";
        case RawStorageAlignment::LEFT_JUSTIFIED: return "LEFT_JUSTIFIED";
        case RawStorageAlignment::PACKED: return "PACKED";
        default: return "UNKNOWN";
    }
}

const char* rawSampleTransformName(RawSampleTransform transform) {
    switch (transform) {
        case RawSampleTransform::IDENTITY_NATIVE_TO_PAYLOAD: return "IDENTITY_NATIVE_TO_PAYLOAD";
        case RawSampleTransform::RAW10_PACKED_TO_BLACK_ANCHORED_PAYLOAD: return "RAW10_PACKED_TO_BLACK_ANCHORED_PAYLOAD";
        case RawSampleTransform::RAW_SENSOR_RIGHT_JUSTIFIED_TO_PAYLOAD: return "RAW_SENSOR_RIGHT_JUSTIFIED_TO_PAYLOAD";
        case RawSampleTransform::RAW16_MASTER_IDENTITY: return "RAW16_MASTER_IDENTITY";
        default: return "UNKNOWN";
    }
}

float RawNormalizedSampleView::sample(int x, int y) const noexcept {
    if (!valid || masterRaw16 == nullptr || x < 0 || y < 0 || x >= info.width || y >= info.height) {
        return std::numeric_limits<float>::quiet_NaN();
    }
    const auto* sourceRow = reinterpret_cast<const uint16_t*>(
            reinterpret_cast<const uint8_t*>(masterRaw16) +
            static_cast<size_t>(y) * rowStrideBytes);
    const int blackIndex = (((y + info.cfaOffsetY) & 1) << 1) |
            ((x + info.cfaOffsetX) & 1);
    const float black = sampleBlack[static_cast<size_t>(blackIndex)];
    if (float(sourceRow[x]) == info.effectiveWhiteLevelInMasterUnits) return 1.0f;
    return bncam::signed_raw::signedMeasurement(float(sourceRow[x]),black,
            sampleInverseRange[static_cast<size_t>(blackIndex)]);
}

RawNormalizedSampleView makeRawNormalizedSampleView(
        const uint16_t* masterRaw16,
        const RawDomainInfo& requestedInfo
) noexcept {
    RawNormalizedSampleView view{};
    view.masterRaw16 = masterRaw16;
    view.info = requestedInfo;
    resolveRawCfaContractInPlace(view.info);

    if (!view.info.cfaContract.classicalBayerReconstructionAllowed) {
        view.failureReason = "unsupported_cfa_contract_for_bayer_mosaic_normalization";
        return view;
    }
    if (masterRaw16 == nullptr || view.info.width <= 0 || view.info.height <= 0) {
        view.failureReason = "invalid_master_pointer_or_dimensions";
        return view;
    }
    const size_t minimumStride = static_cast<size_t>(view.info.width) * sizeof(uint16_t);
    view.rowStrideBytes = view.info.masterRowStrideBytes > 0u
            ? view.info.masterRowStrideBytes : minimumStride;
    if (view.rowStrideBytes < minimumStride) {
        view.failureReason = "master_row_stride_smaller_than_width";
        return view;
    }

    const float white = view.info.effectiveWhiteLevelInMasterUnits;
    if (!std::isfinite(white) || white <= 0.0f) {
        view.failureReason = "invalid_effective_white_level_in_master_units";
        return view;
    }
    for (size_t channel = 0u;
         channel < view.info.effectiveBlackLevelPatternInMasterUnits.size(); ++channel) {
        const float black = view.info.effectiveBlackLevelPatternInMasterUnits[channel];
        if (!std::isfinite(black) || black < 0.0f || white-black < 1.0f) {
            view.failureReason = "invalid_effective_black_level_pattern_in_master_units";
            return view;
        }
        view.sampleBlack[channel] = black;
        view.sampleInverseRange[channel] = 1.0f / std::max(1.0f, white - black);
    }

    view.valid = true;
    view.failureReason = "none";
    return view;
}

LinearFloatRaw normalizeRawForJpeg(const uint16_t* masterRaw16, const RawDomainInfo& requestedInfo) {
    LinearFloatRaw out{};
    out.info = requestedInfo;
    resolveRawCfaContractInPlace(out.info);

    if (!out.info.cfaContract.classicalBayerReconstructionAllowed) {
        out.diagnostics.failureReason = "unsupported_cfa_contract_for_bayer_mosaic_normalization";
        RAW_DOMAIN_LOGE(
                "RAW normalization rejected CFA arrangement=%d name=%s contract=%s reason=%s",
                out.info.sensorCfaPattern,
                rawCfaPatternName(out.info.sensorCfaPattern),
                rawCfaContractKindName(out.info.cfaContract.kind),
                out.info.cfaContract.reason);
        return out;
    }

    if (masterRaw16 == nullptr || out.info.width <= 0 || out.info.height <= 0) {
        out.diagnostics.failureReason = "invalid_master_pointer_or_dimensions";
        RAW_DOMAIN_LOGE("RAW normalization rejected invalid input");
        return out;
    }

    const size_t minimumStride = static_cast<size_t>(out.info.width) * sizeof(uint16_t);
    const size_t rowStride = out.info.masterRowStrideBytes > 0
            ? out.info.masterRowStrideBytes
            : minimumStride;
    if (rowStride < minimumStride) {
        out.diagnostics.failureReason = "master_row_stride_smaller_than_width";
        RAW_DOMAIN_LOGE("RAW normalization rejected rowStride=%zu minimum=%zu", rowStride, minimumStride);
        return out;
    }

    const float white = out.info.effectiveWhiteLevelInMasterUnits;
    if (!std::isfinite(white) || white <= 0.0f) {
        out.diagnostics.failureReason = "invalid_effective_white_level_in_master_units";
        RAW_DOMAIN_LOGE("RAW normalization rejected master white=%f", white);
        return out;
    }
    for (float black : out.info.effectiveBlackLevelPatternInMasterUnits) {
        if (!std::isfinite(black) || black < 0.0f || white-black < 1.0f) {
            out.diagnostics.failureReason = "invalid_effective_black_level_pattern_in_master_units";
            RAW_DOMAIN_LOGE("RAW normalization rejected black=%f white=%f", black, white);
            return out;
        }
    }

    // Read immutable sites, including when a cluster of known defects is
    // replaced. No scan-order dependency and no full-frame scratch copy.
    const auto view=makeRawNormalizedSampleView(masterRaw16,out.info);
    if(!view.valid){out.diagnostics.failureReason=view.failureReason;return out;}
    const auto& ids=out.info.knownDefects;
    auto mapped=[&](int x,int y){
        return std::binary_search(ids.begin(),ids.end(),uint32_t(y*out.info.width+x));
    };
    auto read=[&](int x,int y){return view.sample(x,y);};
    out.mosaic=cv::Mat(out.info.height,out.info.width,CV_32FC1);
    const int payloadWhite=out.info.payloadWhiteLevel>0?out.info.payloadWhiteLevel:int(white);
    auto clipped=[&](int x,int y){
        const auto* row=reinterpret_cast<const uint16_t*>(
            reinterpret_cast<const uint8_t*>(masterRaw16)+size_t(y)*view.rowStrideBytes);
        return row[x]>=payloadWhite;
    };
    std::atomic<uint64_t> hot{0},kept{0},saturated{0};
    cv::parallel_for_(cv::Range(0,out.info.height),[&](const cv::Range& range){
        uint64_t inferred=0,protectedCount=0,original=0;
        for(int y=range.start;y<range.end;y++){
            auto* row=out.mosaic.ptr<float>(y);
            for(int x=0;x<out.info.width;x++){
                int site=(((y+out.info.cfaOffsetY)&1)<<1)|((x+out.info.cfaOffsetX)&1);
                int ch=site^out.info.sensorCfaPattern,kind;
                const bool atWhite=clipped(x,y);
                original+=atWhite;
                if(atWhite){row[x]=read(x,y);continue;}
                row[x]=bncam::signed_raw::correctSite(read,mapped,x,y,out.info.width,out.info.height,
                    read(x,y),view.sampleInverseRange[site],out.info.defectShot[ch],
                    out.info.defectRead[ch],false,kind);
                inferred+=kind==1;
                protectedCount+=kind==2||kind==4;
            }
        }
        saturated.fetch_add(original,std::memory_order_relaxed);
        hot.fetch_add(inferred,std::memory_order_relaxed);
        kept.fetch_add(protectedCount,std::memory_order_relaxed);
    });
    for(uint32_t id:ids){
        int x=id%out.info.width,y=id/out.info.width,kind;
        if(y>=out.info.height)continue;
        float value=bncam::signed_raw::correctSite(read,mapped,x,y,out.info.width,out.info.height,
            read(x,y),0,0,0,true,kind);
        if(kind==3){out.mosaic.ptr<float>(y)[x]=value;++out.diagnostics.knownCorrected;out.diagnostics.mappedAtWhite+=clipped(x,y);}
        else ++out.diagnostics.skippedKnown;
    }
    out.diagnostics.originalAtWhite=saturated.load();
    out.diagnostics.inferredHot=hot.load();
    out.diagnostics.protectedSites=kept.load();
    out.diagnostics.clampAppliedAfterStats=false;
    out.diagnostics.valid = true;
    out.diagnostics.failureReason = "none";

    if (out.info.debugDumpsEnabled) dumpNormalizedMosaicPreview(out);
    return out;
}

std::string formatRawNormalizationDebug(
        const LinearFloatRaw& workingRaw,
        const std::array<float, 4>& awbGains,
        const std::array<float, 9>& colorMatrix,
        float renderGain,
        float luminanceP50,
        float luminanceP75,
        float luminanceP95,
        float luminanceP99,
        const std::string& demosaicMode,
        const std::string& toneCurveMode,
        const std::string& gammaMode
) {
    const RawDomainInfo& info = workingRaw.info;
    const RawNormalizationDiagnostics& diagnostics = workingRaw.diagnostics;
    static const std::array<const char*, 4> channelNames{{"R", "Gr", "Gb", "B"}};
    std::ostringstream out;
    out << std::fixed << std::setprecision(5)
        << "RAW_NORMALIZATION_DEBUG:"
        << ";sourceFormat=" << rawSourceFormatName(info.sourceFormat)
        << ";imageWidth=" << info.width
        << ";imageHeight=" << info.height
        << ";nativeBitDepth=" << info.nativeBitDepth
        << ";sourceStorageAlignment=" << rawStorageAlignmentName(info.sourceStorageAlignment)
        << ";masterStorageAlignment=" << rawStorageAlignmentName(info.masterStorageAlignment)
        << ";nativeBlackLevels=" << array4(info.nativeBlackLevels)
        << ";nativeWhiteLevel=" << info.nativeWhiteLevel
        << ";payloadBlackLevels=" << array4(info.payloadBlackLevels)
        << ";payloadWhiteLevel=" << info.payloadWhiteLevel
        << ";sampleTransform=" << rawSampleTransformName(info.sampleTransform)
        << ";dynamicBlackLevelUsed=" << (info.dynamicBlackLevelUsed ? "true" : "false")
        << ";dynamicWhiteLevelUsed=" << (info.dynamicWhiteLevelUsed ? "true" : "false")
        << ";staticBlackLevelUsed=" << (info.staticBlackLevelUsed ? "true" : "false")
        << ";staticWhiteLevelUsed=" << (info.staticWhiteLevelUsed ? "true" : "false")
        << ";manualOverrideUsed=" << (info.manualOverrideUsed ? "true" : "false")
        << ";physicalCameraId=" << info.physicalCameraId
        << ";lensId=" << info.lensId
        << ";lensShadingState=" << info.lensShadingState
        << ";validationWarnings=" << info.validationWarnings
        << ";sourceRowStride=" << info.sourceRowStrideBytes
        << ";sourcePixelStride=" << info.sourcePixelStrideBytes
        << ";masterRowStride=" << info.masterRowStrideBytes
        << ";masterPixelStride=" << info.masterPixelStrideBytes
        << ";cfaArrangementValue=" << info.sensorCfaPattern
        << ";cfaPatternFromCameraCharacteristics=" << rawCfaPatternName(info.sensorCfaPattern)
        << ";cfaContractKind=" << rawCfaContractKindName(info.cfaContract.kind)
        << ";cfaStandardBayerMosaic=" << (info.cfaContract.standardBayerMosaic ? "true" : "false")
        << ";cfaClassicalBayerAllowed=" << (info.cfaContract.classicalBayerReconstructionAllowed ? "true" : "false")
        << ";cfaContractReason=" << info.cfaContract.reason
        << ";effectiveCfaPatternAtBufferOrigin=" << rawCfaPatternName(info.effectiveCfaPattern)
        << ";cfaOffsetX=" << info.cfaOffsetX
        << ";cfaOffsetY=" << info.cfaOffsetY
        << ";activeArray=" << intArray4(info.activeArray)
        << ";cropRegion=" << intArray4(info.cropRegion)
        << ";preCorrectionArray=" << intArray4(info.preCorrectionArray)
        << ";sensorInfoWhiteLevel=" << info.sensorInfoWhiteLevel
        << ";sensorDynamicWhiteLevel=" << (info.hasDynamicWhiteLevel ? std::to_string(info.sensorDynamicWhiteLevel) : "missing")
        << ";sensorBlackLevelPattern=" << array4(info.sensorBlackLevelPattern)
        << ";sensorDynamicBlackLevel=" << (info.hasDynamicBlackLevel ? array4(info.sensorDynamicBlackLevel) : "missing")
        << ";chosenBlackLevelSource=" << info.chosenBlackLevelSource
        << ";chosenBlackLevelPatternMasterUnits=" << array4(info.effectiveBlackLevelPatternInMasterUnits)
        << ";chosenWhiteLevelSource=" << info.chosenWhiteLevelSource
        << ";chosenWhiteLevelMasterUnits=" << info.effectiveWhiteLevelInMasterUnits
        << ";sourceBitDepth=" << info.sourceBitDepth
        << ";effectiveSourceRange=" << info.effectiveSourceRange
        << ";masterStorageScale=" << info.masterStorageScale
        << ";masterStorageLeftShift=" << info.masterStorageLeftShift
        << ";masterStorageContract=" << info.masterStorageContract
        << ";negativeValuesTrackedBeforeClamp=" << (diagnostics.negativeValuesTrackedBeforeClamp ? "true" : "false")
        << ";clampAppliedAfterStats=" << (diagnostics.clampAppliedAfterStats ? "true" : "false")
        << ";normalizationValid=" << (diagnostics.valid ? "true" : "false")
        << ";normalizationFailureReason=" << diagnostics.failureReason;

    for (size_t channel = 0; channel < 4; ++channel) {
        const auto& stats = diagnostics.channels[channel];
        if (!stats.pixelCount) continue;
        out << ";rawBeforeBlack_" << channelNames[channel] << "={" << distributionText(stats.beforeBlack) << "}"
            << ";rawAfterBlack_" << channelNames[channel] << "={" << distributionText(stats.afterBlack) << "}"
            << ";belowZeroPct_" << channelNames[channel] << "=" << stats.belowZeroPct
            << ";aboveWhitePct_" << channelNames[channel] << "=" << stats.aboveWhitePct
            << ";normalizedBeforeClamp_" << channelNames[channel] << "={" << distributionText(stats.normalizedBeforeClamp) << "}"
            << ";normalizedFinal_" << channelNames[channel] << "={" << distributionText(stats.normalizedFinal) << "}";
    }

    out << ";demosaicCfaModeUsed=" << demosaicMode
        << ";awbGainsUsed=" << array4(awbGains, 5)
        << ";ccmUsed=" << array9(colorMatrix)
        << ";sceneLuminanceP50=" << luminanceP50
        << ";sceneLuminanceP75=" << luminanceP75
        << ";sceneLuminanceP95=" << luminanceP95
        << ";sceneLuminanceP99=" << luminanceP99
        << ";renderGainUsed=" << renderGain
        << ";toneCurveModeUsed=" << toneCurveMode
        << ";gammaModeUsed=" << gammaMode
        << ";debugDumpsEnabled=" << (info.debugDumpsEnabled ? "true" : "false");
    return out.str();
}

bool dumpNormalizedMosaicPreview(const LinearFloatRaw& workingRaw) {
    if (!workingRaw.info.debugDumpsEnabled || workingRaw.info.debugDumpDirectory.empty() ||
        workingRaw.mosaic.empty() || workingRaw.mosaic.type() != CV_32FC1) {
        return false;
    }
    try {
        cv::Mat preview16;
        workingRaw.mosaic.convertTo(preview16, CV_16UC1, 65535.0);
        const std::string path = joinPath(workingRaw.info.debugDumpDirectory, "normalized_mosaic_preview.pgm");
        const bool written = cv::imwrite(path, preview16);
        RAW_DOMAIN_LOGI("RAW debug normalized mosaic dump %s: %s", written ? "written" : "failed", path.c_str());
        return written;
    } catch (const cv::Exception& error) {
        RAW_DOMAIN_LOGE("RAW normalized mosaic dump failed: %s", error.what());
        return false;
    }
}
