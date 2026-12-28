package com.bncam.core.quality

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpectraMilestone8HEFResidentDemosaicColourSourceContractTest {
    private fun source(path: String): String {
        val roots = listOf(File("."), File("app"), File(".."))
        val file = roots.asSequence().map { File(it, path) }.firstOrNull { it.exists() }
            ?: error("Source not found: $path")
        return file.readText()
    }


    @Test
    fun successfulDemosaicStaysResidentThroughAwbCcm() {
        val core = source("app/src/main/cpp/IspCore.cpp")
        val backend = source("app/src/main/cpp/vulkan/VulkanSpectraResidentDemosaicBackend.cpp")
        assertTrue(core.contains("vulkanDemosaicResident = true"))
        assertTrue(core.contains("measureLinearResidualGpuCandidates"))
        assertTrue(core.contains("linearRgb.empty() ? nullptr : linearRgb.ptr<float>(0)"))
        assertTrue(core.contains("vulkanColorTransform.residentInputUsed"))
        assertTrue(core.contains("spectraDemosaicToAwbCcmFullRgbRoundtripAvoided"))
        assertTrue(backend.contains("result.fullReadbackDeferred = true"))
        assertTrue(backend.contains("push.mode = 3u"))
        assertFalse(backend.substringAfter("result.fullReadbackDeferred = true")
            .substringBefore("return result;").contains("result.outputRgb.resize"))
    }


    @Test
    fun compactResidualCandidatesReplaceIntermediateFullRgbCpuScan() {
        val shader = source("app/src/main/cpp/vulkan/shaders/spectra_demosaic_resident.comp")
        val header = source("app/src/main/cpp/vulkan/VulkanSpectraResidentDemosaicBackend.h")
        val core = source("app/src/main/cpp/IspCore.cpp")
        assertTrue(shader.contains("ResidualCandidates"))
        assertTrue(header.contains("std::vector<float> residualCandidates"))
        assertTrue(header.contains("bool fullReadbackDeferred = false"))
        assertTrue(core.contains("FLAT_REGION_CROSS_5_LINEAR_RGB_GPU_COMPACT_TILE_MEDIAN"))
        assertTrue(core.contains("vulkanDemosaic.fullReadbackDeferred"))
    }
}
