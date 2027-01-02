package com.bncam.core.quality

import android.graphics.ImageFormat
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.CaptureSettingKeys
import com.bncam.data.settings.ProfileSettingSpec
import com.bncam.data.settings.ProfileSettingValueType
import com.bncam.data.settings.ProfileIspKeys
import com.bncam.data.settings.ProfileAwbSettingKeys

/** Single typed allowlist shared by capture, rendering, reset and portable profiles. */
object LibpatcherProfileResolver {
    private fun f(key: String, default: Float = 0f) =
        ProfileSettingSpec(key, ProfileSettingValueType.FLOAT, default.toString())
    private fun i(key: String, default: Int) =
        ProfileSettingSpec(key, ProfileSettingValueType.INT, default.toString())
    private fun s(key: String, default: String) =
        ProfileSettingSpec(key, ProfileSettingValueType.STRING, default)

    val renderSpecs = listOf(
        i(CaptureSettingKeys.JPEG_QUALITY, 98),
        s(DemosaicMode.PROFILE_KEY, DemosaicMode.DEFAULT.displayName),
        i(ProfileIspKeys.SPECTRA_ENABLED, 0),
        f(ProfileIspKeys.SPECTRA_LUMA, SpectraProfileDefaults.LUMA),
        f(ProfileIspKeys.SPECTRA_CHROMA, SpectraProfileDefaults.CHROMA),
        f(ProfileIspKeys.SPECTRA_DETAIL, SpectraProfileDefaults.DETAIL_PROTECTION),
        f(ProfileIspKeys.SPECTRA_LOW_FREQUENCY, SpectraProfileDefaults.LOW_FREQUENCY),
        f(ProfileIspKeys.PRESENCE_SATURATION),
        f(ProfileIspKeys.DETAIL_SHARPENING_AMOUNT),
        f(ProfileIspKeys.DETAIL_SHARPENING_EDGE),
        f(ProfileIspKeys.DETAIL_SHARPENING_ANTI_ZIPPER),
        f(ProfileIspKeys.DETAIL_SHARPENING_DETAIL),
        f(ProfileIspKeys.DETAIL_SHARPENING_LEGIBILITY)
    ) + PhotoControl.nativeControls.map { f(it.key, it.defaultStrength) }
    val captureSpecs = listOf(
        i(CaptureSettingKeys.FUSION_FRAMES_YUV, 8),
        i(CaptureSettingKeys.FUSION_FRAMES_RAW10, 8),
        i(CaptureSettingKeys.FUSION_FRAMES_RAW_SENSOR, 5),
        s(CaptureSettingKeys.SHOT_BIAS_EXPOSURE, "Auto"),
        s(CaptureSettingKeys.SHOT_BIAS_MAX_FRAME_EXPOSURE, "Max exposure time"),
        f(CaptureSettingKeys.CAPTURE_EV_BIAS)
    )
    private val portable = renderSpecs + captureSpecs + ProfileAwbSettingKeys.portableSpecs()
    val byKey = portable.associateBy { it.key }
    fun allProfileSettingSpecs(): List<ProfileSettingSpec> = portable

    fun photographic(profileId: String, settings: com.bncam.data.settings.ProfileSettingsSnapshot) =
        if (DefaultIspProfile.isDisabledProfileId(profileId)) PhotographicProfile.Neutral
        else PhotographicProfile.from(settings.floatValues)

    fun resolve(
        settings: com.bncam.data.settings.ProfileSettingsSnapshot,
        profileId: String,
        frameSourceFormat: Int,
        captureMode: CaptureStrategy,
        live: ViewfinderLiveTuningSnapshot,
        ultraHdrGainmapEnabled: Boolean
    ): RenderQualityPreferencesSnapshot {
        val disabled = DefaultIspProfile.isDisabledProfileId(profileId)
        val raw = frameSourceFormat == ImageFormat.RAW10 || frameSourceFormat == ImageFormat.RAW_SENSOR
        fun value(key: String): Float = settings.floatValues[key]
            ?.takeIf { !disabled && it.isFinite() }?.coerceIn(-1f, 1f)
            ?: byKey.getValue(key).portableDefault!!.toFloat()
        val mode = DemosaicMode.forProfile(settings.stringValues[DemosaicMode.PROFILE_KEY].takeUnless { disabled })
        return RenderQualityPreferencesSnapshot(
            profileId = profileId,
            frameSourceFormat = frameSourceFormat,
            captureMode = captureMode,
            jpegQuality = settings.intValues[CaptureSettingKeys.JPEG_QUALITY]?.takeUnless { disabled }?.coerceIn(80, 100) ?: 98,
            demosaic = DemosaicMode.resolveForPhase4(mode.displayName),
            noiseTuning = ProfileNoiseTuning(
                spectraEnabled = raw && !disabled && settings.intValues[ProfileIspKeys.SPECTRA_ENABLED] == 1,
                spectraLuma = value(ProfileIspKeys.SPECTRA_LUMA),
                spectraChroma = value(ProfileIspKeys.SPECTRA_CHROMA),
                spectraDetailProtection = value(ProfileIspKeys.SPECTRA_DETAIL),
                spectraLowFrequency = value(ProfileIspKeys.SPECTRA_LOW_FREQUENCY)
            ),
            photographic = photographic(profileId, settings),
            colorTuning = live.applyColor(ProfileColorTuning(saturation = value(ProfileIspKeys.PRESENCE_SATURATION))),
            liveViewfinderTuning = live,
            detailTuning = ProfileDetailTuning(
                amount = value(ProfileIspKeys.DETAIL_SHARPENING_AMOUNT),
                edge = value(ProfileIspKeys.DETAIL_SHARPENING_EDGE),
                antiZipper = value(ProfileIspKeys.DETAIL_SHARPENING_ANTI_ZIPPER),
                legibility = value(ProfileIspKeys.DETAIL_SHARPENING_LEGIBILITY),
                detail = value(ProfileIspKeys.DETAIL_SHARPENING_DETAIL)
            ).sanitized(),
            ultraHdrGainmapEnabled = ultraHdrGainmapEnabled
        )
    }
}
