package com.bncam.core.engine

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawExposureAwbStabilitySourceContractTest {
    private fun appRoot(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java/com/bncam/core/engine/BnCameraManager.kt").isFile }
        ?: error("Cannot locate app module")

    private fun source(relative: String): String = File(appRoot(), relative).readText()

    @Test
    fun meteringPrecedesPhotographicControlsOnBothTransports() {
        val build = source("src/main/cpp/CMakeLists.txt")
        val shader = source("src/main/cpp/vulkan/shaders/raw_preview_image.comp").substringAfter("void renderPass()")
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(build.contains("-DBNCAM_RAW_PREVIEW_BUFFER_OUTPUT=1"))
        assertTrue(shader.indexOf("recordDisplay(gid, rgb);") in 0 until shader.indexOf("photoControls("))
        assertTrue(manager.contains("runExposureAnalysis && frame.displaySampleCount > 0"))
        assertFalse(manager.contains("else if (runExposureAnalysis)"))
        assertTrue(source("src/main/cpp/IspCore.cpp").contains("const float exposureGain = postRawGain;"))
    }

    @Test
    fun `auto white balance tracks camera metadata without a user lock mechanism`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val settings = source("src/main/java/com/bncam/data/settings/SettingsRepository.kt")
        val viewfinder = source("src/main/java/com/bncam/ui/screens/settings/ViewfinderScreen.kt")

        assertTrue(manager.contains("rawPreviewRenderer.recordCameraColor("))
        assertFalse(manager.contains("observePhysical("))
        assertTrue(manager.contains("CaptureRequest.CONTROL_AWB_LOCK, false"))
        assertFalse(manager.contains("whiteBalanceLockRequested"))
        assertFalse(manager.contains("fun setWhiteBalanceLock"))
        assertFalse(settings.contains("whiteBalanceLockFlow"))
        assertFalse(settings.contains("setWhiteBalanceLock"))
        assertFalse(viewfinder.contains("White balance lock"))
    }
}
