package com.bncam.ui.screens.capture

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderControlDesignContractTest {
    private val camera = File("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt").readText()

    @Test
    fun legacySlidersRemainHiddenWhenUsingAssignedControls() {
        for (overlay in listOf("FocusOverlay(", "ExposureOverlay(")) {
            val call = camera.substringAfter(overlay).substringBefore(")")
            assertTrue(call.contains("showSlider = false"))
        }
        assertTrue(camera.contains("AssignedViewfinderSlider("))
    }

    @Test
    fun `side slider assignments exclude dedicated exposure and zoom controls`() {
        val block = camera.substringAfter("private fun AssignedViewfinderSlider(")
            .substringBefore("fun FocusOverlay(")

        assertTrue(block.contains("ViewfinderSliderAssignment.FOCUS"))
        assertTrue(block.contains("ViewfinderSliderAssignment.EV"))
        assertTrue(block.contains("ViewfinderSliderAssignment.WHITE_BALANCE"))
        assertTrue(block.contains("ViewfinderSliderAssignment.SATURATION"))
        assertTrue(block.contains("ViewfinderSliderAssignment.CONTRAST"))
        assertFalse(block.contains("ViewfinderSliderAssignment.ISO"))
        assertFalse(block.contains("ViewfinderSliderAssignment.SHUTTER"))
        assertFalse(block.contains("ViewfinderSliderAssignment.ZOOM"))
    }
}
