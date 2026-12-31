package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewLiveProcessingIsolationSourceContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/java/com/bncam/core/engine/BnCameraManager.kt").isFile }
        ?: error("Cannot locate app module")

    @Test
    fun `raw viewfinder has no capture or profile noise reduction transport`() {
        val manager = com.bncam.test.ProductionSource.kotlin("core/engine/BnCameraManager")
        val config = manager.substringAfter("private fun ensureRawPreviewConfig(")
            .substringBefore("private fun rawPreviewPhysicalGreenNoiseSo(")
        assertTrue(config.contains("profileDetailAmount = 0f"))
        assertTrue(config.contains("photographic = quality.photographic"))
        assertFalse(config.contains("quality.profileDetailTuning"))
        val render = com.bncam.test.ProductionSource.kotlin("ui/screens/capture/RawPreviewRenderer")
        assertFalse(render.contains("profileNrLuminance"))
        assertFalse(render.contains("profileNrColor"))
    }
}
