package com.bncam.core.quality

import com.bncam.test.ProductionSource
import org.junit.Assert.*
import org.junit.Test

class RawPreviewGtmParitySourceContractTest {
    private val preview = ProductionSource.native("vulkan/shaders/raw_preview_image.comp")
    private val jpeg = ProductionSource.native("vulkan/shaders/spectra_tone_resident.comp")

    @Test fun bothOutputTransportsCompileTheSamePreviewShader() {
        val build = ProductionSource.native("CMakeLists.txt")
        for (start in listOf("set(BNCAM_RAW_PREVIEW_SPV", "set(BNCAM_RAW_PREVIEW_IMAGE_SPV")) {
            val command = build.substringAfter(start).substringBefore("add_custom_target")
            assertTrue(command.contains("/raw_preview_image.comp"))
            assertFalse(command.contains("/raw_preview.comp"))
        }
        assertTrue(build.contains("-DBNCAM_RAW_PREVIEW_BUFFER_OUTPUT=1"))
    }

    @Test fun physicalExposureIsIndependentOfCreativeControls() {
        assertTrue(preview.contains("colorTransform(sensor) * pc.postRawGain"))
        val meter = preview.indexOf("recordDisplay(gid, rgb)")
        assertTrue(meter >= 0 && meter < preview.indexOf("photoControls(rgb.r"))
        assertTrue(preview.contains("rawSceneReserve("))
    }

    @Test fun previewAndStillShareShoulderContrastAndPhotoProcessingOrder() {
        val contrast = "rawProfileContrast(rgb, pc.profileContrast)"
        assertTrue(preview.substringAfter("vec3 applyProfileLook(").substringBefore("vec3 srgbEncode(").contains(contrast))
        for ((shader, look) in listOf(preview to "applyProfileLook(rgb)", jpeg to contrast)) {
            var previous = -1
            for (step in listOf("rawDisplayTone(rgb,", look, "photoRawTone(")) {
                val index = shader.indexOf(step, previous + 1)
                assertTrue(step, index > previous)
                previous = index
            }
        }
    }
}
