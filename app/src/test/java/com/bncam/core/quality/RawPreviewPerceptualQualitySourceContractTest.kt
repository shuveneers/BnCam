package com.bncam.core.quality

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RawPreviewPerceptualQualitySourceContractTest {
    private fun source(path: String): String {
        val roots = listOf(File("."), File("app"))
        return roots.asSequence().map { File(it, path) }.firstOrNull { it.isFile }?.readText()
            ?: error("Missing source file: $path")
    }

    @Test
    fun previewUsesSceneLuminanceWithoutCaptureSharpening() {
        val shader = com.bncam.test.ProductionSource.native("vulkan/shaders/raw_preview_image.comp")
        assertTrue(shader.contains("vec3 sensor = demosaicAt("))
        assertTrue(shader.contains("dot(rgb,vec3(0.2126,0.7152,0.0722))"))
        assertTrue(shader.contains("rawSceneColorGain("))
        assertTrue(shader.contains("rawOutputGamut("))
        assertFalse(shader.contains("profileDetailAmount"))
    }
}
