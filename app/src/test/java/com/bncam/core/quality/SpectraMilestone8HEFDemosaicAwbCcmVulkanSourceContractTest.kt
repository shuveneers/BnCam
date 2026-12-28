package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone8HEFDemosaicAwbCcmVulkanSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")




    @Test
    fun `runtime and debug expose ef production authority and residency`() {
        val app = appDir()
        val runtime = File(app, "src/main/cpp/vulkan/VulkanRuntime.cpp").readText()
        val core = File(app, "src/main/cpp/IspCore.cpp").readText()

        assertTrue(runtime.contains("SPECTRA_FP32_DEMOSAIC_TO_AWB_CCM_RESIDENT"))
        assertTrue(runtime.contains("SPECTRA_FP32_AWB_CCM_GPU_PRIMARY"))
        assertTrue(runtime.contains("SPECTRA_FP32_LINEAR_RESIDUAL_COMPACT_GPU_OBSERVER"))
        assertTrue(core.contains("RAW_FINALIZE_DEMOSAIC_AWB_CCM_POST_DEMOSAIC"))
        assertTrue(core.contains("spectraDemosaicGpuPrimary="))
        assertTrue(core.contains("spectraAwbCcmGpuPrimary="))
        assertTrue(core.contains("vulkanDemosaicResidualKernelMs="))
        assertTrue(core.contains("vulkanAwbCcmResidualKernelMs="))
    }
}
