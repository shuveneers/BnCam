package com.bncam.ui.screens.capture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExposureDialRingContractTest {
    private fun source(path: String): String {
        val roots = listOf(File("."), File("app"))
        return roots.asSequence().map { File(it, path) }.firstOrNull { it.isFile }?.readText()
            ?: error("Missing source file: $path")
    }

    @Test
    fun dedicatedExposureControlsUseDialRingAndKeepLiveCallbacks() {
        val camera = source("src/main/java/com/bncam/ui/screens/capture/CameraScreen.kt")
        for (parser in listOf("parseShutterString(label)", "parseIsoString(label)")) {
            val dial = camera.substringAfter("= $parser").substringBefore("onReset =")
            assertTrue(dial != camera && dial.trimStart().startsWith("submitExposurePair()"))
        }
        val pair = camera.substringAfter("fun submitExposurePair()").substringBefore("LaunchedEffect")
        assertTrue(pair.contains("bnCameraManager.setManualIsoAndShutter("))
        assertTrue(pair.contains("assignedIsoValue.takeIf { isoAssignmentActive }"))
        assertTrue(pair.contains("assignedShutterNs.takeIf { shutterAssignmentActive }"))
    }
}
