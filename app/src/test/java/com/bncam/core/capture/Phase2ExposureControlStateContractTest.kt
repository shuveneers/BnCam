package com.bncam.core.capture

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2ExposureControlStateContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/CMakeLists.txt").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    private fun source(relative: String): String = File(appDir, relative).readText()

    @Test
    fun `live exposure statistics are histogram diagnostics and do not drive Camera2 AE`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val publish = manager.substringAfter("private fun publishLiveExposureStatistics")
            .substringBefore("private class PreviewNv21")
        val exposureStats = source("src/main/java/com/bncam/core/capture/ExposureStatistics.kt")

        assertTrue(publish.contains("latestExposureStatistics = statistics"))
        assertTrue(publish.contains("Standard AE metering is fully Camera2-region driven"))
        assertFalse(publish.contains("CONTROL_AE_EXPOSURE_COMPENSATION"))
        assertFalse(publish.contains("CameraAutoExposurePolicy"))
        assertFalse(exposureStats.contains("object CameraAutoExposurePolicy"))
    }

    @Test
    fun `Camera2 EV compensation rounds symmetrically and only applies explicit user EV`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val metering = manager.substringAfter("fun applyMeteringPolicy")
            .substringBefore("private fun Rect.clampedInside")

        // Check the two explicit offsets at the call site and the actual index
        // behavior, including negative half steps which roundToInt alone gets wrong.
        assertTrue(metering.contains("currentEvOffset + profileCaptureEv"))
        assertTrue(metering.contains("CameraExposurePolicy.compensationIndex(effectiveAeEv"))
        assertTrue(metering.contains("builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,index)"))
        assertTrue(CameraExposurePolicy.compensationIndex(.25f,.5f,-3,3) == 1)
        assertTrue(CameraExposurePolicy.compensationIndex(-.25f,.5f,-3,3) == -1)
        assertTrue(CameraExposurePolicy.compensationIndex(1f,0f,-3,3) == null)
        assertTrue(metering.contains("hiddenAutoEv=disabled"))
        assertFalse(metering.contains("liveMeteringAutoEv"))
    }

    @Test
    fun `YUV Vulkan exposure statistics only run for explicitly requested analysis`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val needsStats = manager.substringAfter("private fun needsLiveExposureStatistics")
            .substringBefore("private fun publishLiveExposureStatistics")

        assertTrue(needsStats.contains("histogramAnalysisEnabled"))
        assertFalse(needsStats.contains("MeteringMode"))
    }

    @Test
    fun `metering updates remain repeating request controls and do not rebuild camera session`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val setMetering = manager.substringAfter("fun setMeteringStyle")
            .substringBefore("private fun clearTouchAeOverride")

        assertTrue(setMetering.contains("updatePreviewRepeatingRequest"))
        assertFalse(setMetering.contains("createCaptureSession"))
        assertFalse(setMetering.contains("startCameraAndZsl"))
        assertFalse(setMetering.contains("resetPipeline"))
    }
}
