package com.bncam.core.quality

import android.graphics.ImageFormat
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OriginalSettingsPipelineTest {
    private val catalog = LibpatcherProfileResolver
    private fun source(path: String) = File("src/main/$path").readText()
    private fun runtime(snapshot: ProfileSettingsSnapshot, source: Int, mode: CaptureStrategy) =
        catalog.resolve(snapshot, "lens_profile_1", source, mode, ViewfinderLiveTuningSnapshot(), false)

    @Test fun everyRenderControlChangesItsIntendedConfiguration() {
        for (format in listOf(ImageFormat.YUV_420_888, ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            for (mode in CaptureStrategy.entries) {
                val snapshot = ProfileSettingsSnapshot(
                    floatValues = catalog.renderSpecs.filter { it.type == ProfileSettingValueType.FLOAT }
                        .associate { it.key to 0.75f },
                    intValues = mapOf(ProfileIspKeys.SPECTRA_ENABLED to 1, CaptureSettingKeys.JPEG_QUALITY to 85),
                    stringValues = mapOf(DemosaicMode.PROFILE_KEY to DemosaicMode.AMAZE.displayName)
                )
                val resolved = runtime(snapshot, format, mode)
                assertEquals(85, resolved.jpegQuality)
                assertEquals(DemosaicMode.AMAZE, resolved.demosaic.requestedMode)
                assertEquals(format != ImageFormat.YUV_420_888, resolved.noiseTuning.spectraEnabled)
                assertEquals(0.875f, resolved.colorTuning.nativeSaturation, 0f)
                assertEquals(ProfileDetailTuning(0.75f, 0.75f, 0.75f, 0.75f, 0.75f), resolved.detailTuning)
                for (key in snapshot.floatValues.keys) {
                    val changed = snapshot.copy(floatValues = snapshot.floatValues + (key to -0.5f))
                    assertNotEquals(key, resolved, runtime(changed, format, mode))
                }
            }
        }
    }

    @Test fun previewAndBothRenderEntrypointsReceiveOnlyMappedSaturationAndLiveContrast() {
        val kotlin = source("java/com/bncam/core/engine/ImageUtils.kt")
        val bridge = source("cpp/native-lib.cpp")
        val cfg = source("cpp/NativeRenderQualityConfig.h")
        assertTrue(source("java/com/bncam/core/engine/BnCameraManager.kt").contains("profileSaturation = quality.profileColorTuning.nativeSaturation"))
        assertEquals(2, kotlin.split("nativeSaturation").size - 1)
        assertTrue(bridge.contains("sanitizeProfileSaturation(static_cast<float>(profileSaturation))"))
        assertEquals(2, bridge.split("sanitizeProfileSaturation(profileColorSaturation)").size - 1)
        for (name in listOf("profileTone", "profileVibrance", "profilePresence", "profileColorRecovery",
                "profileCurve", "profileDetailNoise", "profileGamma")) {
            for (stage in listOf(kotlin, bridge, cfg)) assertFalse(name, stage.contains(name, ignoreCase = true))
        }
        val preview = source("cpp/vulkan/VulkanRawPreviewBackend.cpp")
        assertTrue(preview.contains("static_assert(sizeof(PushConstants) == 128u"))
        assertTrue(preview.contains("previousExposureGain_ = automaticExposureGain;"))
        assertTrue(source("cpp/RawPreview.cpp").contains("previewRequest.profileSaturation = parameters.quality.profileColorSaturation"))
        assertTrue(source("cpp/vulkan/shaders/raw_preview_image.comp").contains("clamp(pc.profileSaturation, 0.0, 1.0) * 0.85"))
    }

    @Test fun oldPackedColorCannotBypassTheCatalogOnCpuOrEitherShader() {
        for (path in listOf("ProfileColorManagement.h", "vulkan/shaders/yuv_single_frame_isp.comp",
                "vulkan/shaders/spectra_tone_resident.comp")) {
            val text = source("cpp/$path")
            assertTrue(path, text.contains("saturationControl * 0.85"))
            for (name in listOf("CreativeCarrier", "applyProfilePop", "ColorRecovery", "vibranceControl")) {
                assertFalse("$path $name", text.contains(name))
            }
        }
    }

    @Test fun noProfileCurveOrExposureCanChangeTheTechnicalTonePath() {
        val core = source("cpp/IspCore.cpp")
        val shader = source("cpp/vulkan/shaders/spectra_tone_resident.comp")
        assertTrue(core.contains("FLLF_SCENE_LINEAR_RGB"))
        assertTrue(core.contains("softHighlightTone("))
        assertTrue(core.contains("softHighlightGamut("))
        assertFalse(core.contains("profileTonePlan"))
        assertFalse(core.contains("applyProfileTonalRanges("))
        assertFalse(core.contains("GTM_SCENE_PLACEMENT"))
        assertFalse(shader.contains("applyAgXTonemap"))
        val mapper = shader.indexOf("rawDisplayTone(rgb,pc.highlightReserve)")
        assertTrue(mapper > 0 && shader.indexOf("applyProfileColor(", mapper) > mapper)
        assertFalse(catalog.byKey.keys.any { it.startsWith("tone_") || it.startsWith("curve_") })
    }

    @Test fun sharpeningAndNeuralDenoiseHaveNoHiddenMethodOrManualNoiseOwner() {
        val keys = catalog.byKey.keys
        assertEquals(setOf("amount", "detail", "edge", "anti_zipper", "legibility"),
            keys.filter { it.startsWith("detail_sharpening_") }.map { it.removePrefix("detail_sharpening_") }.toSet())
        assertFalse(keys.any { it.startsWith("detail_nr_") || it.startsWith("polysharp_") })
        assertEquals(setOf("enabled", "luma", "chroma", "detail", "low_frequency"),
            keys.filter { it.startsWith("spectra_profile_") }.map { it.removePrefix("spectra_profile_") }.toSet())
        val core = source("cpp/IspCore.cpp")
        assertTrue(core.contains("physicalNoiseStatisticsActive = frozenPhysicalNoise.available"))
        assertTrue(core.contains("baselinePhysicalLuma"))
        assertTrue(core.contains("baselinePhysicalChroma"))
        assertTrue(source("cpp/native-lib.cpp").contains("encodePair(profileDetailDetail, profileLegibility)"))
        assertTrue(source("cpp/PerceptualDetailPolicy.h").contains("decodeAntiZipper(packedEdgeZipper)"))
    }
}
