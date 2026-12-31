package com.bncam.ui.screens.capture

import com.bncam.test.ProductionSource
import org.junit.Assert.*
import org.junit.Test

class ViewfinderLiveControlContractTest {
    private val camera = ProductionSource.kotlin("ui/screens/capture/CameraScreen")

    @Test fun bothSlidersDispatchFinalValuesOnMovement() {
        val sliders = camera.split("AssignedViewfinderSlider(").drop(1).take(2)
        assertEquals(2, sliders.size)
        sliders.forEach {
            assertTrue(it.substringBefore("onFocusReset").contains("applyManualFocus(newValue)"))
            assertTrue(it.substringBefore("onIsoChange").contains("applyExposure(it)"))
            assertTrue(it.substringBefore("onZoomReset").contains("requestSmoothZoom(targetZoom"))
        }
        assertFalse(camera.contains("LaunchedEffect(manualExposureValue,"))
        assertFalse(camera.contains("LaunchedEffect(manualFocusDistance,"))
    }

    @Test fun rawAndYuvHaveSeparateDisplayControls() {
        val view = ProductionSource.kotlin("ui/screens/capture/FocusPeakingView")
        assertTrue(camera.contains("view.setLiveColorTuning("))
        assertTrue(camera.contains("bnCameraManager.notifyViewfinderLiveTuningChanged()"))
        assertTrue(view.contains("if (useRaw) 0f else liveContrastOffset"))
        assertTrue(view.contains("if (useRaw) neutralWhiteBalance else liveWhiteBalanceCompensation"))
    }

    @Test fun zoomFollowsTheActiveLensAndPhysicalHandover() {
        assertTrue(camera.contains("applyGlobalZoom("))
        assertTrue(camera.contains("pendingPinchLensId"))
        assertTrue(camera.contains("view.setRawDisplayZoom(digitalZoom())"))
    }
}
