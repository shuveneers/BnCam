package com.bncam.core.quality

import android.graphics.ImageFormat
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.*
import org.junit.Assert.*
import org.junit.Test

class ProfileToneTuningTest {
    private fun resolve(values: Map<String, Float>, source: Int, mode: CaptureStrategy) =
        LibpatcherProfileResolver.resolve(
            ProfileSettingsSnapshot(floatValues = values), "1_profile_1", source, mode,
            ViewfinderLiveTuningSnapshot(), false
        )

    @Test fun retiredToneAndPresenceCannotChangeAnyCaptureRoute() {
        val values = listOf("tone_exposure", "tone_highlights", "tone_shadows", "tone_whites", "tone_blacks",
            "tone_contrast", "tone_local_tone_bias", "tone_gamma_contrast", "tone_dehaze", "tone_clarity",
            "presence_pop", "presence_vibrance", "presence_color_recovery", "presence_color_fringe_suppression",
            "detail_sharpening_masking", "detail_sharpening_radius", "polysharp_gain", "detail_nr_color")
            .associateWith { 1f }
        for (source in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR, ImageFormat.YUV_420_888)) {
            for (mode in CaptureStrategy.entries) {
                assertEquals(resolve(emptyMap(), source, mode), resolve(values, source, mode))
            }
        }
    }

    @Test fun saturationIsRecalibratedOnceAfterLiveAdjustment() {
        for ((ui, native) in listOf(-1f to 0f, 0f to 0.5f, 0.2f to 0.6f, 1f to 1f, Float.NaN to 0.5f)) {
            val color = resolve(mapOf("presence_saturation" to ui), ImageFormat.RAW10, CaptureStrategy.SINGLE_FRAME_ZSL).colorTuning
            assertEquals(native, color.nativeSaturation, 0f)
            assertEquals(native, color.sanitized().nativeSaturation, 0f)
        }
        assertEquals(0.6f, ViewfinderLiveTuningSnapshot(saturationOffset = 0.2f)
            .applyColor(ProfileColorTuning()).nativeSaturation, 0f)
    }

    @Test fun signedDetailAndUnsignedRepairHaveDistinctLimits() {
        val detail = ProfileDetailTuning(Float.NaN, -2f, -1f, Float.POSITIVE_INFINITY, 2f)
        assertEquals(ProfileDetailTuning(edge = -1f, detail = 1f), detail.sanitized())
    }
}
