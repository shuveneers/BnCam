package com.bncam.ui.screens.capture

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewLiveColorContractTest {
    private val source = File("src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt").readText()
    private val manager = File("src/main/java/com/bncam/core/engine/BnCameraManager.kt").readText()

    @Test
    fun contrastEditsRetainCalibrationAndSurviveLateBuilds() {
        val live = source.substringAfter("fun updateLiveColorTuning()").substringBefore("fun configure(")
        assertTrue(live.contains("current.copy(profileContrast = contrast)"))
        assertTrue(!live.contains("configRevision.incrementAndGet()"))
        val configure = source.substringAfter("fun configure(candidate:").substringBefore("val previous = activeConfig")
        assertTrue(configure.contains("ViewfinderLiveTuning.snapshot().contrastOffset"))
        assertTrue(source.contains("profileContrast = request.config.profileContrast"))
    }

    @Test
    fun `manager pushes live color directly without invalidating raw calibration`() {
        val notify = manager.substringAfter("fun notifyViewfinderLiveTuningChanged()")
            .substringBefore("fun reportRawPreviewGlUploadTime")
        assertTrue(notify.contains("rawPreviewRenderer.updateLiveColorTuning("))
        assertTrue(!notify.contains("rawPreviewConfiguredGeneration = -1"))
        assertTrue(!notify.contains("rawPreviewConfigBuildInFlight = false"))
    }

    @Test fun captureKeepsPerFrameMetadataFlowingAndNeverWaitsForTheViewfinder() {
        val callback = manager.substringAfter("ringBuffer.addMetadata(")
            .substringBefore("override fun onCaptureBufferLost(")
        val route = callback.substringAfter("if (targetViewfinderSource != ViewfinderEffectiveSource.YUV) {")
        assertTrue(route.trimStart().startsWith("recordExactRawPreviewMetadata(result, sessionGeneration)"))
        assertTrue(route.contains("if (!isCapturing || rawPreviewConfiguredGeneration != sessionGeneration)"))
        val drain = source.substringAfter("private fun drainLatest()")
        val color = drain.indexOf("colorHistory.forDisplay(")
        assertTrue(color >= 0 && color < drain.indexOf("gpuInteropController.beginProbe("))
    }
}
