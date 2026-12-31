package com.bncam.core.quality

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains

class ToneMappingTruthTelemetrySourceContractTest {
    private fun source(relative: String): String = File(relative).readText()

    @Test
    fun previewReportsZeroForCaptureOnlyLocalTone() {
        val shader = com.bncam.test.ProductionSource.native("vulkan/shaders/raw_preview_image.comp")
        val backend = com.bncam.test.ProductionSource.native("vulkan/VulkanRawPreviewBackend.cpp")
        for ((index, field) in listOf("STRENGTH", "MAX_LIFT_EV", "MAX_COMPRESS_EV").withIndex()) {
            val name = "FLLF_${field}_INDEX"
            assertContains(shader, "$name = ${559 + index}u")
            assertContains(shader, "statsBuffer[$name] = floatBitsToUint(0.0)")
            assertContains(backend, "readFloatStat(${559 + index}u,")
        }
    }

    @Test
    fun previewJniAndRendererExposeToneTruthWithoutChangingLegacyIndices() {
        val native = source("src/main/cpp/native-lib.cpp")
        val renderer = source("src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt")
        assertContains(native, "TONE_TRUTH_START_INDEX = DISPLAY_B_CLIP_INDEX + 1")
        assertContains(native, "FIRST_ACTIVATION_DIAGNOSTICS_START_INDEX = TONE_TRUTH_START_INDEX + 10")
        assertContains(native, "FIRST_ACTIVATION_DIAGNOSTICS_COUNT = 20")
        assertContains(renderer, "sceneMidtoneTarget = result.getOrElse(566)")
        assertContains(renderer, "ltmMaxCompressEv = result.getOrElse(575)")
        assertContains(renderer, "gtmShoulder=")
        assertContains(renderer, "ltmStrength=")
    }

    @Test
    fun captureShotSummarySurfacesHighSignalTonePolicy() {
        val logger = source("src/main/java/com/bncam/core/debug/ShotLogger.kt")
        assertContains(logger, "nativeRawIsp.toneSceneMidtoneTarget")
        assertContains(logger, "nativeRawIsp.toneShoulderStart")
        assertContains(logger, "nativeRawIsp.localToneStrength")
        assertContains(logger, "nativeRawIsp.highlightOccupancyPct")
    }
}
