package com.bncam.ui.screens.capture

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewPhase3SourceContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/CMakeLists.txt").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    private fun source(relative: String): String = File(appDir, relative).readText()

    @Test
    fun camera2RepeatingCallbackNamesBufferLossTargetsAndPersistsFailureTruth() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(manager.contains("override fun onCaptureBufferLost("))
        assertTrue(manager.contains("CANONICAL_RAW_RING"))
        assertTrue(manager.contains("CUSTOM_RAW_PREVIEW"))
        assertTrue(manager.contains("CAMERA2_CAPTURE_BUFFER_LOST"))
        assertTrue(manager.contains("wasImageCaptured=${'$'}{failure.wasImageCaptured()}"))
    }

    @Test
    fun customRawReaderIsNotPhysicallyClosedWhileActiveSessionMayOwnItsSurface() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val retirement = manager.substringAfter("private fun closeRetiredImageReader(")
            .substringBefore("private fun closeCustomRawPreviewReader(")
        assertTrue(retirement.contains("readerOwningSessions[reader]"))
        assertTrue(retirement.contains("retiringImageReaders[reader] = reason"))
        assertTrue(retirement.contains("owners?.remove(session)"))
        assertTrue(retirement.contains("if (owners.isNullOrEmpty())"))
        val closed = manager.substringAfter("override fun onClosed(session: CameraCaptureSession)")
        assertTrue(closed.contains("releaseSessionOutputOwnership(session)"))
    }

    @Test
    fun stalledCustomProducerRelinquishesDisplay() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val watchdog = manager.substringAfter("val freshCompleteFrames = ringBuffer.freshMetadataCompleteFrameCount(")
        assertTrue(watchdog.contains("!isCustomRawPreviewFresh(sessionGeneration, watchdogNowNs)"))
        assertTrue(watchdog.contains("disableCustomRawPreviewForGeneration("))
        assertTrue(watchdog.contains("custom_stream_stalled_after_ready"))
    }
}
