package com.bncam.core.capture

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeteringExposureOwnershipSourceContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/CMakeLists.txt").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    private fun source(relative: String): String = File(appDir, relative).readText()

    @Test
    fun `metering remains a Camera2 control concern and does not mutate RAW preview`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val metering = manager.substringAfter("fun setMeteringStyle")
            .substringBefore("private fun stabilizeRawPreviewAutoWb")

        assertFalse(metering.contains("rawPreviewRenderer.updateExposureTruthMode"))
        assertFalse(metering.contains("renderRawPreview"))
        assertTrue(metering.contains("CaptureRequest.CONTROL_AE_REGIONS"))
    }

    @Test
    fun `logical AE owner is always written and physical route is additive`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val metering = manager.substringAfter("fun applyMeteringPolicy")
            .substringBefore("private fun Rect.clampedInside")

        assertTrue(metering.contains("builder.set(CaptureRequest.CONTROL_AE_REGIONS"))
        assertTrue(metering.contains("builder.setPhysicalCameraKey("))
        assertTrue(metering.contains("physicalAeWritable"))
        assertFalse(metering.contains("Keep the logical domain neutral"))
    }

    @Test
    fun `touch moves the anchor and preserves the selected mode`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val tap = manager.substringAfter("private fun tapToFocusAtOwned(")
            .substringBefore("fun tapToFocusAndStartTracking")
        assertTrue(tap.contains("changeMetering(mapped.sensorNormPoint)"))
        assertFalse(tap.contains("MeteringMode.AUTO_DEFAULT_AE"))
        assertFalse(tap.contains("currentMeteringStyle ="))
        assertTrue(tap.contains("applyMeteringPolicy(request)"))
    }

    @Test
    fun `single manual axis uses paired spatial feedback`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(manager.contains("CameraExposurePolicy.priority(plan, requestedManualIso != null"))
        assertTrue(manager.contains("PhysicalSensorExposureOwner.USER_MANUAL_SENSOR -> partialManual()"))
        assertTrue(manager.contains("adaptPriority(observation.spatial"))
        assertFalse(manager.contains("modeMultiplier"))
    }
}
