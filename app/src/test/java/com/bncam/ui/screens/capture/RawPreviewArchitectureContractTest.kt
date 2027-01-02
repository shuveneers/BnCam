package com.bncam.ui.screens.capture

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewArchitectureContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/CMakeLists.txt").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    @Test
    fun rawPreviewBorrowsTheAuthoritativeWarmBufferAndAcquiresNativeOwnership() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val ring = source("src/main/java/com/bncam/core/buffer/FrameRingBuffer.kt")
        val native = source("src/main/cpp/native-lib.cpp")

        assertTrue(ring.contains("fun withBorrowedImageFrame("))
        assertTrue(manager.contains("withBorrowedImageFrame"))
        assertFalse(manager.contains("offerRawPreviewForTimestamp"))
        assertTrue(native.contains("AHardwareBuffer_acquire"))
        assertTrue(native.contains("retainRawPreviewHardwareBufferNative"))
        assertTrue(native.contains("releaseRawPreviewHardwareBufferNative"))
        assertFalse(manager.contains("rawPreviewImageReader"))
        assertFalse(manager.contains("previewRawImageReader"))
    }

    @Test
    fun previewIsLatestFrameWinsDownscaledAndDoesNotRunCaptureJpeg() {
        val renderer = source("src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt")
        val previewNative = source("src/main/cpp/RawPreview.cpp")
        assertTrue(renderer.contains("pendingFrames.offer("))
        assertTrue(renderer.contains("RawPreviewResolutionPolicy.tier("))
        assertTrue(renderer.contains("duplicateOfferRejected"))
        assertTrue(previewNative.contains("executeRawPreview("))
        assertFalse(previewNative.contains("renderRawBaselineJpeg"))
        assertFalse(previewNative.contains("imencode"))
    }

    @Test
    fun uniqueSensorFramesAreSubmittedImmediatelyAndDriveAnAdaptiveSurfaceRate() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val view = source("src/main/java/com/bncam/ui/screens/capture/FocusPeakingView.kt")

        assertTrue(manager.contains("The Image callback is the single owner of live-preview submission"))
        assertTrue(view.contains("RawSourceFrameRateEstimator"))
        assertTrue(view.contains("Submitting as soon as Vulkan completes"))
        assertFalse(view.contains("Choreographer.getInstance().postFrameCallback"))
        assertTrue(view.contains("FRAME_RATE_COMPATIBILITY_FIXED_SOURCE"))
        assertTrue(view.contains("getRawPreviewEglDisplayPresentTime"))
    }

    @Test
    fun displayedRawTextureRemainsTheSnapshotSourceAndSettingIsNotAPipelineKey() {
        val camera = source("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        val view = source("src/main/java/com/bncam/ui/screens/capture/FocusPeakingView.kt")

        assertTrue(camera.contains("viewfinderStreamFlow"))
        assertTrue(camera.contains("configureViewfinderStream"))
        assertTrue(view.contains("GL_TEXTURE_2D"))
        assertTrue(view.contains("glTexSubImage2D"))
        assertTrue(view.contains("RawPreviewTextureTransform.coordinates"))
        assertTrue(view.contains("captureSnapshot"))
        val pipelineKeyBlock = camera.substringAfter("val requestedPipelineKey =").substringBefore("if (requestedPipelineKey")
        assertFalse(pipelineKeyBlock.contains("viewfinderStream"))
    }

    @Test
    fun rawDisplayZoomIsAppliedOnlyInTheRawTextureCoordinatePath() {
        val camera = source("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        val view = source("src/main/java/com/bncam/ui/screens/capture/FocusPeakingView.kt")

        assertTrue(view.contains("fun setRawDisplayZoom(zoom: Float)"))
        assertTrue(camera.contains("digitalZoom = { currentZoomLevelState.value }"))
        assertTrue(camera.contains("view.setRawDisplayZoom(digitalZoom())"))
        assertTrue(view.contains("digitalZoom = rawDisplayZoom"))
        assertTrue(view.contains("if (useRaw) {\n                RawPreviewTextureTransform.coordinates"))
        assertFalse(view.contains("yuvTextureCoordinates(yuvOrientationCorrectionDegrees, rawDisplayZoom"))
    }

    @Test
    fun selectedBufferPrimesRawPreviewFromTheExistingWarmGeneration() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")

        assertTrue(manager.contains("primeRawViewfinderFromWarmBuffer"))
        assertTrue(manager.contains("ringBuffer.latestImageTimestamp(generation)"))
        assertTrue(manager.contains("RAW_VIEWFINDER_WARM_PRIME"))
        assertTrue(manager.contains("rawPreviewRenderer.offerBorrowedHardwareBuffer"))
        assertFalse(manager.contains("RAW_VIEWFINDER_WARM_PRIME_FORCE_CAPTURE"))
    }


    @Test
    fun customPreviewRequiresFreshPresentedFramesBeforeSuppressingRing() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(manager.contains("if (isCustomRawPreviewFresh(generation)) return"))
        assertTrue(manager.contains("rawPreviewProducerAuthorityTracker.maySuppressCanonical(generation, inputFresh)"))
        assertTrue(manager.contains("rawPreviewProducerAuthorityTracker.customFramePresented(generation)"))
        assertTrue(manager.contains("preserveResidentRawConfig = canPreserveResidentRawConfig"))
        assertTrue(manager.contains("val keepResidentRawConfig = preserveResidentRawConfig"))
    }

    @Test
    fun rawPreviewBootstrapsBeforeAsyncProfileRefinementAndReportsFailures() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val renderer = source("src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt")

        val bootstrap = manager.indexOf("buildBootstrapRawPreviewConfig(")
        val refinement = manager.indexOf("rawPreviewScope.launch", bootstrap)
        assertTrue(bootstrap >= 0)
        assertTrue(refinement > bootstrap)
        assertTrue(manager.contains("RAW_PREVIEW_BOOTSTRAP"))
        assertTrue(renderer.contains("retainFailures"))
        assertTrue(renderer.contains("renderFailures"))
    }

    @Test
    fun rawSensorUsesDevelopedAuthorityAndSharedHighlightShoulder() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val previewNative = source("src/main/cpp/RawPreview.cpp")

        assertTrue(manager.contains("RawPreviewCalibrationTransform.developedLevelsInSourceDomain"))
        assertTrue(manager.contains("RAW_PREVIEW_WHITE_AUTHORITY"))
        val preview = source("src/main/cpp/vulkan/shaders/raw_preview_image.comp")
        val shoulder = source("src/main/cpp/vulkan/shaders/RawShoulder.glsl")
        assertTrue(previewNative.contains("bncam::tone::softHighlightTone(scene,reserve)"))
        assertTrue(previewNative.contains("bncam::tone::softHighlightGamut({r,g,b},tone)"))
        assertTrue(preview.contains("rgb = rawDisplayTone(rgb,reserve)"))
        assertTrue(preview.contains("rgb = rawOutputGamut(rgb,rendered)"))
        assertTrue(shoulder.contains("return vec3(target)+(rgb-vec3(y))*gain"))
    }

    @Test
    fun lensSwitchKeepsPersistentGlEndpointUntilTargetGenerationIsDisplayReady() {
        val camera = source("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        val view = source("src/main/java/com/bncam/ui/screens/capture/FocusPeakingView.kt")
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")

        assertTrue(camera.contains("val previewSurfaceOwnerKey = \"persistent_camera_viewfinder\""))
        assertTrue(camera.contains("remember(previewSurfaceOwnerKey) { mutableStateOf<SurfaceTexture?>(null) }"))
        assertFalse(camera.contains("remember(cameraId) { mutableStateOf<SurfaceTexture?>(null) }"))
        assertFalse(camera.contains("key(cameraId)"))
        val transition = camera.substringAfter("// 1B. CAMERA TARGET TRANSITION").substringBefore("// 2. SOFT RESET")
        assertFalse(transition.contains("clearPreviewForCameraTransition()"))
        assertTrue(manager.contains("FIRST_PRESENTED_RAW_FRAME"))
        assertTrue(manager.contains("FIRST_PRESENTED_YUV_FRAME"))
        assertTrue(view.contains("surfaceTexture?.updateTexImage()"))
        assertTrue(view.contains("onYuvFrameAvailable?.invoke(surfaceTimestampNs)"))
    }

    private fun source(relative: String): String = File(appDir, relative).readText()
}
