package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone8HIRawFinalizeVulkanSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")

    @Test
    fun `raw finalizer is a real vulkan correction and compact auto scene kernel`() {
        val app = appDir()
        val cmake = File(app, "src/main/cpp/CMakeLists.txt").readText()
        val shader = File(app, "src/main/cpp/vulkan/shaders/spectra_raw_finalize.comp").readText()
        val backend = File(app, "src/main/cpp/vulkan/VulkanSpectraRawFinalizeBackend.cpp").readText()

        assertTrue(cmake.contains("VulkanSpectraRawFinalizeBackend.cpp"))
        assertTrue(cmake.contains("spectra_raw_finalize.comp"))
        assertTrue(cmake.contains("getSpectraRawFinalizeSpirv"))
        val normalize = File(app, "src/main/cpp/vulkan/shaders/raw_jpeg_normalize.comp").readText()
        assertTrue(normalize.contains("correctSite("))
        assertFalse(shader.contains("defectCorrectedAt("))
        assertFalse(shader.contains("correctSite("))
        assertTrue(shader.contains("sceneClamp(value * gain)"))
        assertTrue(shader.contains("void sampleGreen()"))
        assertTrue(shader.contains("void sampleAutoScene()"))
        assertTrue(shader.contains("float lensGainAt"))
        assertTrue(shader.contains("atomicAdd(telemetry"))
        assertTrue(shader.contains("binding = 1) buffer OutputBuffer"))
        assertFalse(shader.contains("binding = 1) writeonly buffer OutputBuffer"))
        assertTrue(backend.contains("vkCmdDispatch"))
        assertTrue(backend.contains("executeFromResident"))
        assertTrue(backend.contains("autoSceneMetricsReady"))
        assertTrue(backend.contains("residentOutputGeneration_"))
    }

    @Test
    fun finalizerConsumesOpaqueNormalizationGeneration() {
        val runtime = File(appDir(), "src/main/cpp/vulkan/VulkanRuntime.cpp").readText()
        val start = runtime.indexOf("VulkanRuntime::executeSpectraRawFinalizeFromRawNormalize(")
        assertTrue(start >= 0)
        val finalize = runtime.substring(start).substringAfter("VulkanRuntime::").substringBefore("VulkanRuntime::")
        assertTrue(finalize.contains("rawJpegNormalizeBackend_.resolveResidentOutput"))
        assertTrue(finalize.contains("spectraRawFinalizeBackend_.executeFromResident"))
        assertFalse(finalize.contains("vkMapMemory"))
        assertTrue(runtime.contains("VulkanRuntime::executeSpectraResidentDemosaicFromRawFinalize("))
    }

    @Test
    fun `isp prefers gpu jpeg raw finalization and keeps old correction chain fallback only`() {
        val app = appDir()
        val core = File(app, "src/main/cpp/IspCore.cpp").readText()
        val block = core.substringAfter("bool rawFinalizeResident = false")
            .substringBefore("const auto demosaicStart")

        assertTrue(block.contains("const auto runCpuRawFinalize"))
        assertTrue(block.contains("executeSpectraRawFinalize"))
        assertTrue(block.contains("rawFinalizeResident = true"))
        assertTrue(block.contains("runCpuRawFinalize();"))
        assertTrue(block.indexOf("executeSpectraRawFinalize") < block.lastIndexOf("runCpuRawFinalize();"))
        assertTrue(core.contains("executeSpectraResidentDemosaicFromRawFinalize"))
        assertTrue(core.contains("executeSpectraRawFinalizeFromRawNormalize"))
        assertTrue(core.contains("rawFinalizeAutoSceneMetricsReady="))
    }

    @Test
    fun `auto demosaic consumes compact finalized gpu scene metrics`() {
        val app = appDir()
        val header = File(app, "src/main/cpp/Demosaic.h").readText()
        val implementation = File(app, "src/main/cpp/Demosaic.cpp").readText()
        val core = File(app, "src/main/cpp/IspCore.cpp").readText()

        assertTrue(header.contains("struct AutoDemosaicSceneMetrics"))
        assertTrue(header.contains("resolveDemosaicForSceneMetrics"))
        assertTrue(implementation.contains("resolveDemosaicForSceneMetrics"))
        assertTrue(core.contains("vulkanRawFinalize.autoSceneMetricsReady"))
        assertTrue(core.contains("resolveDemosaicForSceneMetrics"))
    }
}
