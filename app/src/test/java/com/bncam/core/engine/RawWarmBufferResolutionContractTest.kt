package com.bncam.core.engine

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class RawWarmBufferResolutionContractTest {
    private fun appRoot(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java/com/bncam/core/engine/BnCameraManager.kt").isFile }
        ?: error("Cannot locate app module")

    private fun source(relative: String): String = File(appRoot(), relative).readText()

    @Test
    fun `RAW warm producer uses a still quality capture contract`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val resolver = manager.substringAfter("private fun resolveWarmRepeatingRequestTemplate")
            .substringBefore("private fun createCaptureSession")
        val session = manager.substringAfter("private fun createCaptureSession")
            .substringBefore("private fun submitCaptureRequest")

        assertTrue(resolver.contains("CameraDevice.TEMPLATE_ZERO_SHUTTER_LAG"))
        assertTrue(resolver.contains("CaptureRequest.CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG"))
        assertTrue(resolver.contains("CameraDevice.TEMPLATE_STILL_CAPTURE"))
        assertTrue(resolver.contains("CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE"))
        assertTrue(session.contains("createPipelineCaptureRequestBuilder(camera, warmTemplate.template)"))
        assertTrue(session.contains("CONTROL_CAPTURE_INTENT, warmTemplate.captureIntent"))
    }

    @Test
    fun `RAW cadence is bounded by selected full resolution stream duration before YUV 60 fps policy`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val fps = manager.substringAfter("private fun applyOptimalAeTargetFpsRange")
        val duration = fps.indexOf("getOutputMinFrameDuration(rawIdentity.bufferFormat, selectedSize)")
        assertTrue(duration >= 0 && duration < fps.indexOf("RAW_STREAM_MIN_FRAME_DURATION"))
        assertTrue(fps.contains("android.util.Size(rawIdentity.width, rawIdentity.height)"))
    }


    @Test
    fun rawCaptureSizeIsIndependentOfPreviewPriority() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val identity = manager.substringAfter("private suspend fun buildPipelineIdentity")
            .substringBefore("private fun decidePipelineReset")
        assertTrue(identity.contains("CameraStreamGeometryPolicy.selectRaw("))
        val master = identity.substringAfter("val availableSizes:").substringBefore("val bestSize =")
        assertTrue("rawPriority" !in master && "preferFps" !in master)
        assertTrue("standardMap.captureSizes(effectiveFormat)" in identity)
        assertTrue(identity.contains("standardSizes.filter { it.extent() == chosen.size }"))
    }

    @Test
    fun `producer reset rebuilds and refines RAW runtime profile for the new generation`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val reset = manager.substringAfter("val resetGeneration = pipelineGeneration")
            .substringBefore("private data class WarmRepeatingRequestTemplate")

        assertTrue(reset.contains("RawPipelineRuntimeProfileFactory.buildAndPublish"))
        assertTrue(reset.contains("sessionGeneration = resetGeneration"))
        assertTrue(reset.contains("RawPipelineRuntimeProfileFactory.refinePublishedLayoutFromImage"))
    }

    @Test
    fun `RAW preview uses runtime geometry only when generation format and dimensions all match`() {
        val renderer = source("src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt")
        assertTrue(renderer.contains("binding.sensor != request.config.calibrationSensorId"))
        assertTrue(renderer.contains("!binding.accepts(request.sourceWidth, request.sourceHeight, request.config.source.imageFormat"))
        assertTrue(renderer.contains("request.config.pipelineGeneration, request.sensorTimestampNs"))
        assertTrue(renderer.contains("RAW_PREVIEW_RUNTIME_GEOMETRY_REJECTED"))
    }
}
