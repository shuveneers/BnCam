package com.bncam.ui.screens.capture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostPhase10ViewfinderControlMotionContractTest {
    private fun source(): String {
        val root = requireNotNull(System.getProperty("user.dir"))
        return File(root, "src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt").readText()
    }

    @Test
    fun focusAndEvSubmitDirectlyWhileZoomRemainsAnimated() {
        val source = source()
        assertTrue(source.contains("bnCameraManager.setFocus(manualFocusDistance, activeLens.id)"))
        assertTrue(source.contains("bnCameraManager.setExposure(value, activeLens.id)"))
        assertTrue(source.contains("zoomActuator.animateTo"))
        assertFalse(source.contains("currentZoomLevel = (currentZoomLevel * zoomMultiplier)"))
        assertFalse(source.contains("focusActuator.animateTo"))
        assertFalse(source.contains("evActuator.animateTo"))
    }

    @Test
    fun viewfinderUsesFullWidthExposureAndFocalDials() {
        val source = source()
        assertTrue(source.contains("FullWidthExposureDial"))
        assertTrue(source.contains("FullWidthFocalLengthDial"))
        assertTrue(source.contains("sensorStops = globalZoomSensorStops"))
        assertTrue(source.contains("pendingPinchLensId"))
        assertTrue(source.contains("onLensSelected(targetLens)"))
    }
}
