package com.bncam.ui.screens.capture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class QuickZoomPillContractTest {
    private fun source(path: String): String {
        val roots = listOf(File("."), File("app"))
        return roots.asSequence().map { File(it, path) }.firstOrNull { it.isFile }?.readText()
            ?: error("Missing source file: $path")
    }

    @Test
    fun quickZoomPillIsConnectedToLiveCameraZoom() {
        val camera = com.bncam.test.ProductionSource.kotlin("ui/screens/capture/CameraScreen")
        val pill = camera.substringAfter("QuickZoomPill(").substringBefore("AssignedViewfinderSlider(")
        assertTrue(pill.contains("currentZoom = { currentGlobalZoom }"))
        assertTrue(pill.contains("applyGlobalZoom(targetGlobalZoom = target"))
        assertTrue(pill.contains("onZoomScrubbed ="))
        assertTrue(camera.contains("bnCameraManager.setZoom("))
        assertTrue(camera.contains("onDoubleTap ="))
    }
}
