package com.bncam.core.quality

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.ResolvedLensHardwareSettings
import com.bncam.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import java.util.Locale

data class WhiteBalanceGains(
    val red: Float,
    val greenEven: Float,
    val greenOdd: Float,
    val blue: Float,
    val fromMetadata: Boolean,
    val source: String
) {
    fun toNativeArray(): FloatArray = floatArrayOf(red, greenEven, greenOdd, blue)

    fun description(): String = String.format(
        Locale.US,
        "R=%.3f, G_even=%.3f, G_odd=%.3f, B=%.3f (%s)",
        red,
        greenEven,
        greenOdd,
        blue,
        source
    )
}

data class ColorCorrectionMatrix(
    val values: FloatArray,
    val fromMetadata: Boolean,
    val source: String,
    val note: String,
    val validationPassed: Boolean = fromMetadata,
    val rejectReason: String = if (fromMetadata) "none" else note,
    val identityFallbackUsed: Boolean = !fromMetadata
) {
    fun toNativeArray(): FloatArray = if (values.size == 9) values else identityArray()

    fun description(): String = if (values.size == 9) {
        String.format(
            Locale.US,
            "[%.4f %.4f %.4f; %.4f %.4f %.4f; %.4f %.4f %.4f] (%s, validation=%s)",
            values[0], values[1], values[2],
            values[3], values[4], values[5],
            values[6], values[7], values[8],
            source,
            validationPassed.toString()
        )
    } else {
        "identity fallback ($source)"
    }

    companion object {
        fun identity(source: String, note: String): ColorCorrectionMatrix = ColorCorrectionMatrix(
            values = identityArray(),
            fromMetadata = false,
            source = source,
            note = note,
            validationPassed = false,
            rejectReason = note,
            identityFallbackUsed = true
        )

        fun identityArray(): FloatArray = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
        )
    }
}

data class PostProcessingQualityConfig(
    val jpegQuality: Int
)

data class ProfileNoiseTuning(
    val spectraEnabled: Boolean = false,
    val spectraLuma: Float = SpectraProfileDefaults.LUMA,
    val spectraChroma: Float = SpectraProfileDefaults.CHROMA,
    val spectraDetailProtection: Float = SpectraProfileDefaults.DETAIL_PROTECTION,
    val spectraLowFrequency: Float = SpectraProfileDefaults.LOW_FREQUENCY
) {
    /** Fixed master writeback authority. It is deliberately not a profile setting. */
    val neuralDenoiseStrength: Float
        get() = if (spectraEnabled) SpectraProfileDefaults.MASTER_AUTHORITY else 0f

    /** Fixed full sigma/SNR adaptivity. It is deliberately not a profile setting. */
    val neuralAdaptiveResponse: Float
        get() = SpectraProfileDefaults.ADAPTIVE_RESPONSE

    /** Legacy trace/recipe alias only; no persistence key can change this value. */
    @Deprecated("Global Neural strength is fixed; use spectraEnabled plus component controls")
    val spectraStrength: Float
        get() = neuralDenoiseStrength

    fun sanitized(): ProfileNoiseTuning = copy(
        spectraLuma = spectraLuma.coerceIn(-1f, 1f),
        spectraChroma = spectraChroma.coerceIn(-1f, 1f),
        spectraDetailProtection = spectraDetailProtection.coerceIn(-1f, 1f),
        spectraLowFrequency = spectraLowFrequency.coerceIn(-1f, 1f)
    )

    fun debugPairs(): List<Pair<String, String>> = listOf(
        "Profile Neural Enabled" to spectraEnabled.toString(),
        "Neural Master Authority" to (if (spectraEnabled) "1.00 (fixed)" else "0.00 (off)"),
        "Neural Adaptive Response" to (if (spectraEnabled) "1.00 (fixed)" else "inactive"),
        "Neural Luma" to String.format(Locale.US, "%+.2f", spectraLuma),
        "Neural Chroma" to String.format(Locale.US, "%+.2f", spectraChroma),
        "Neural Detail Protection" to String.format(Locale.US, "%+.2f", spectraDetailProtection),
        "Neural Low Frequency" to String.format(Locale.US, "%+.2f", spectraLowFrequency)
    )

    /** Phase-9 dedicated authority/debug surface. */
    fun authorityDebugPairs(): List<Pair<String, String>> = listOf(
        "Enabled" to spectraEnabled.toString(),
        "Strength" to (if (spectraEnabled) "1.00 (fixed)" else "0.00 (off)"),
        "Luma" to String.format(Locale.US, "%+.2f", spectraLuma),
        "Chroma" to String.format(Locale.US, "%+.2f", spectraChroma),
        "Detail Protection" to String.format(Locale.US, "%+.2f", spectraDetailProtection),
        "Low Frequency Cleanup" to String.format(Locale.US, "%+.2f", spectraLowFrequency),
        "Adaptive Response" to (if (spectraEnabled) "1.00 (fixed)" else "0.00 (off)")
    )
}

private fun Float.signedControl() = takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f

const val PROFILE_SATURATION_ENABLED = false

data class ProfileColorTuning(
    val saturation: Float = 0f,
    // Temporary viewfinder offset only. Never read from a profile.
    val contrast: Float = 0f
) {
    fun sanitized() = copy(saturation = saturation.signedControl(), contrast = contrast.signedControl())

    // UI and .bnc keep signed values. Only the renderer consumes the recalibrated scale.
    val effectiveSaturation get() = if (PROFILE_SATURATION_ENABLED) nativeSaturation else 0f
    val nativeSaturation: Float get() = (saturation.signedControl() + 1f) * 0.5f

    fun debugPairs() = listOf(
        "Saturation (with live offset)" to saturation.toString(),
        "Saturation (renderer)" to effectiveSaturation.toString(),
        "Live contrast offset" to contrast.toString()
    )
}

data class ProfileDetailTuning(
    val amount: Float = 0f,
    val edge: Float = 0f,
    val antiZipper: Float = 0f,
    val legibility: Float = 0f,
    val detail: Float = 0f
) {
    fun sanitized() = copy(
        amount = amount.signedControl(),
        edge = edge.signedControl(),
        antiZipper = antiZipper.signedControl().coerceAtLeast(0f),
        legibility = legibility.signedControl(),
        detail = detail.signedControl()
    )

    fun debugPairs() = listOf(
        "JPEG global sharpness" to amount.toString(),
        "JPEG edge" to edge.toString(),
        "JPEG anti-zipper" to antiZipper.toString(),
        "JPEG legibility" to legibility.toString(),
        "JPEG detail" to detail.toString()
    )
}

data class RenderQualityPreferencesSnapshot(
    val profileId: String,
    val frameSourceFormat: Int,
    val captureMode: CaptureStrategy,
    val jpegQuality: Int,
    val demosaic: DemosaicSelection,
    val noiseTuning: ProfileNoiseTuning = ProfileNoiseTuning(),
    val photographic: PhotographicProfile = PhotographicProfile.Neutral,
    val colorTuning: ProfileColorTuning = ProfileColorTuning(),
    val profileAwb: com.bncam.data.settings.LensAwbCalibrationSettings = com.bncam.data.settings.LensAwbCalibrationSettings(),
    val liveViewfinderTuning: ViewfinderLiveTuningSnapshot = ViewfinderLiveTuningSnapshot(),
    val detailTuning: ProfileDetailTuning = ProfileDetailTuning(),
    val ultraHdrGainmapEnabled: Boolean = false
)

data class RenderQualityConfig(
    val profileId: String,
    val frameSourceFormat: Int,
    val frameSourceLabel: String,
    val captureMode: CaptureStrategy,
    val cfaPattern: Int,
    val cfaName: String,
    val cfaSource: String,
    val cfaSupportedForRawJpeg: Boolean,
    val blackLevels: List<Float>,
    val blackLevelSource: String,
    val whiteLevel: Int,
    val whiteLevelSource: String,
    val rawLevelNote: String,
    val whiteBalanceGains: WhiteBalanceGains,
    val colorCorrectionMatrix: ColorCorrectionMatrix,
    val post: PostProcessingQualityConfig,
    val demosaic: DemosaicSelection = DemosaicMode.resolveForPhase4(null),
    val profileNoiseTuning: ProfileNoiseTuning = ProfileNoiseTuning(),
    val photographic: PhotographicProfile = PhotographicProfile.Neutral,
    val profileColorTuning: ProfileColorTuning = ProfileColorTuning(),
    val profileDetailTuning: ProfileDetailTuning = ProfileDetailTuning(),
    val lensHardwareSettings: ResolvedLensHardwareSettings? = null,
    val finalCalibration: FinalSensorCalibration? = null,
    val ultraHdrGainmapEnabled: Boolean = false
){
    val isRawPipeline: Boolean = frameSourceFormat == ImageFormat.RAW10 || frameSourceFormat == ImageFormat.RAW_SENSOR
    val isYuvPipeline: Boolean = frameSourceFormat == ImageFormat.YUV_420_888
    val isMultiFrameMode: Boolean = captureMode != CaptureStrategy.SINGLE_FRAME_ZSL

    fun debugPairs(): List<Pair<String, String>> = listOf(
        "Profile ID" to profileId,
        "Resolved photographic White Point" to photographic.whitePoint.toString(),
        "Frame Source" to frameSourceLabel,
        "Capture Mode" to captureMode.name,
        "CFA Source" to cfaSource,
        "CFA Pattern" to "$cfaPattern / $cfaName",
        "CFA Supported For RAW JPEG" to cfaSupportedForRawJpeg.toString(),
        "Black Levels" to blackLevels.joinToString(prefix = "[", postfix = "]"),
        "Black Level Source" to blackLevelSource,
        "White Level" to whiteLevel.toString(),
        "White Level Source" to whiteLevelSource,
        "RAW Level Note" to rawLevelNote,
        "White Balance Source" to whiteBalanceGains.source,
        "White Balance Gains" to whiteBalanceGains.description(),
        "Color Matrix Source" to colorCorrectionMatrix.source,
        "Color Matrix Applied" to colorCorrectionMatrix.validationPassed.toString(),
        "Color Matrix Validation Passed" to colorCorrectionMatrix.validationPassed.toString(),
        "Color Matrix Reject Reason" to colorCorrectionMatrix.rejectReason,
        "Identity Matrix Fallback Used" to colorCorrectionMatrix.identityFallbackUsed.toString(),
        "Color Matrix Values" to colorCorrectionMatrix.description(),
        "Color Matrix Note" to colorCorrectionMatrix.note,
        "Lens Hardware Config Present" to (lensHardwareSettings != null).toString(),
        "Lens Hardware Fingerprint" to (lensHardwareSettings?.fingerprint() ?: "none"),
        "JPEG Quality" to post.jpegQuality.toString(),
        "Ultra HDR Gainmap Requested" to ultraHdrGainmapEnabled.toString()

    ) + (if (isRawPipeline) demosaic.debugPairs + profileNoiseTuning.debugPairs() else emptyList()) +
        profileColorTuning.debugPairs() + profileDetailTuning.debugPairs() +
        photographic.parameters().map { it.key to it.value.toString() } +
        (finalCalibration?.debugPairs() ?: listOf("Sensor Calibration Summary" to "not resolved"))

    companion object {
        suspend fun snapshotPreferences(
            repo: SettingsRepository,
            profileId: String,
            frameSourceFormat: Int,
            captureMode: CaptureStrategy
        ): RenderQualityPreferencesSnapshot {
            val (settings, awb) = repo.readRenderSnapshot(profileId)
            return LibpatcherProfileResolver.resolve(
                settings = settings,
                profileId = profileId,
                frameSourceFormat = frameSourceFormat,
                captureMode = captureMode,
                live = ViewfinderLiveTuning.snapshot(),
                ultraHdrGainmapEnabled = repo.ultraHdrGainmapEnabledFlow.first()
            ).copy(profileAwb = awb)
        }

        suspend fun load(
            repo: SettingsRepository,
            profileId: String,
            frameSourceFormat: Int,
            captureMode: CaptureStrategy,
            characteristics: CameraCharacteristics,
            captureResult: CaptureResult?,
            sensorMetadata: SensorMetadata? = null,
            lensHardwareSettings: ResolvedLensHardwareSettings? = null,
            preferenceSnapshot: RenderQualityPreferencesSnapshot? = null,
            stableAutoWhiteBalance: com.bncam.core.quality.RawColorHistory.Snapshot? = null
        ): RenderQualityConfig {
            val capturedPreferences = preferenceSnapshot
                ?: snapshotPreferences(repo, profileId, frameSourceFormat, captureMode)
            require(capturedPreferences.profileId == profileId)
            require(capturedPreferences.frameSourceFormat == frameSourceFormat)
            require(capturedPreferences.captureMode == captureMode)

            val frameSourceLabel = formatLabel(frameSourceFormat)

            // Resolve one deterministic physical sensor authority before entering the central
            // calibration resolver. This prevents a logical multi-camera TotalCaptureResult from
            // being interpreted against logical characteristics or an arbitrary physical child.
            val calibrationInput = PhysicalSensorProfileRegistry.resolveCurrentCalibrationInput(
                fallbackCharacteristics = characteristics,
                captureResult = captureResult,
                sensorMetadata = sensorMetadata
            )

            // 1. Haal de keiharde waarheid en UI overrides op via de nieuwe architectuur!
            val finalCal = SensorCalibrationResolver.resolve(
                lensId = lensHardwareSettings?.lensId ?: "default",
                physicalCameraId = calibrationInput.physicalCameraId,
                frameSourceFormat = frameSourceFormat,
                characteristics = calibrationInput.characteristics,
                sensorMetadata = calibrationInput.sensorMetadata,
                lensSettings = lensHardwareSettings,
                liveWhiteBalanceKelvin = capturedPreferences.liveViewfinderTuning.whiteBalanceKelvin,
                profileNoiseTuning = capturedPreferences.noiseTuning,
                profileAwb = capturedPreferences.profileAwb,
                stableAutoWhiteBalance = stableAutoWhiteBalance
            )

            // 2. Map the central SensorCalibrationResolver output to the legacy config fields.
            // This keeps SensorCalibrationResolver as the single source of truth for RAW metadata.
            val cfaPattern = finalCal.base.cfaPattern
            val cfaSource = calibrationInput.sensorMetadata.cfa.source
            val cfaName = finalCal.base.cfaName
            val cfaSupported = isSupportedBayerCfa(cfaPattern)

            val blackLevels = finalCal.effectiveBlackLevels.toList()
            val whiteLevel = finalCal.effectiveWhiteLevel
            val blackLevelSource = finalCal.effectiveBlackLevelSource
            val whiteLevelSource = finalCal.effectiveWhiteLevelSource
            val rawLevelNote = "SensorCalibrationResolver V2. appliedDomain=${finalCal.effectiveWhiteLevelAppliedDomain}; blackScale=${String.format(Locale.US, "%.6f", finalCal.blackLevelScaleFactor)}; whiteScale=${String.format(Locale.US, "%.6f", finalCal.effectiveWhiteLevelScaleFactor)}; sensorAuthority=${calibrationInput.authority}; physicalCameraId=${calibrationInput.physicalCameraId ?: "STANDALONE"}; deterministic=${calibrationInput.deterministic}; sensorMetadataCore=${calibrationInput.sensorMetadata.coreRawMetadataStatus}; staticFingerprint=${calibrationInput.staticFingerprint ?: "none"}."

            val colorMatrix = ColorCorrectionMatrix(
                values = finalCal.effectiveColorMatrix ?: ColorCorrectionMatrix.identityArray(),
                fromMetadata = finalCal.effectiveColorMatrixSource.contains("CaptureResult", ignoreCase = true) ||
                    finalCal.effectiveColorMatrixSource.contains("CameraCharacteristics", ignoreCase = true),
                source = finalCal.effectiveColorMatrixSource,
                note = finalCal.effectiveColorMatrixNote,
                validationPassed = finalCal.effectiveColorMatrixApplied,
                rejectReason = finalCal.effectiveColorMatrixRejectReason,
                identityFallbackUsed = finalCal.effectiveColorMatrixIdentityFallbackUsed
            )

            val effectiveWb = finalCal.effectiveWbGains.takeIf { it.size >= 4 } ?: floatArrayOf(1f, 1f, 1f, 1f)
            val wbGains = WhiteBalanceGains(
                red = effectiveWb[0],
                greenEven = effectiveWb[1],
                greenOdd = effectiveWb[2],
                blue = effectiveWb[3],
                fromMetadata = finalCal.effectiveWbSource.contains("CaptureResult", ignoreCase = true),
                source = finalCal.effectiveWbSource
            )

            val basePost = PostProcessingQualityConfig(
                jpegQuality = capturedPreferences.jpegQuality
            )
            val demosaic = capturedPreferences.demosaic


            return RenderQualityConfig(
                profileId = profileId,
                frameSourceFormat = frameSourceFormat,
                frameSourceLabel = frameSourceLabel,
                captureMode = captureMode,
                cfaPattern = cfaPattern,
                cfaName = cfaName,
                cfaSource = cfaSource,
                cfaSupportedForRawJpeg = cfaSupported,
                blackLevels = blackLevels,
                blackLevelSource = blackLevelSource,
                whiteLevel = whiteLevel,
                whiteLevelSource = whiteLevelSource,
                rawLevelNote = rawLevelNote,
                whiteBalanceGains = wbGains,
                colorCorrectionMatrix = colorMatrix,
                post = basePost,
                demosaic = demosaic,
                profileNoiseTuning = capturedPreferences.noiseTuning,
                photographic = capturedPreferences.photographic,
                profileColorTuning = capturedPreferences.colorTuning,
                profileDetailTuning = capturedPreferences.detailTuning,
                lensHardwareSettings = lensHardwareSettings,
                finalCalibration = finalCal,
                ultraHdrGainmapEnabled = capturedPreferences.ultraHdrGainmapEnabled
            )
        }
        // RAW color metadata resolution is intentionally owned by SensorCalibrationResolver.
        // Do not add a parallel resolver here; RenderQualityConfig only maps the central result.

        fun formatLabel(format: Int): String = when (format) {
            ImageFormat.RAW_SENSOR -> "RAW_SENSOR"
            ImageFormat.RAW10 -> "RAW10"
            ImageFormat.YUV_420_888 -> "YUV"
            else -> "UNKNOWN($format)"
        }

        fun cfaName(cfa: Int): String = when (cfa) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> "RGGB"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> "GRBG"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> "GBRG"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> "BGGR"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGB -> "RGB_NON_BAYER"
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_MONO -> "MONO_NON_BAYER"
            else -> "UNKNOWN_OR_UNSUPPORTED"
        }

        fun isSupportedBayerCfa(cfa: Int): Boolean = when (cfa) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB,
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG,
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG,
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> true
            else -> false
        }

        private fun format(value: Float): String = String.format(Locale.US, "%.3f", value)
    }
}
