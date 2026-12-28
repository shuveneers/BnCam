package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone8HJResidentSceneToneSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")


    @Test
    fun `awb ccm output can remain opaque resident until scene and tone processing`() {
        val app = appDir()
        val header = File(app, "src/main/cpp/vulkan/VulkanSpectraResidentDemosaicBackend.h").readText()
        val implementation = File(app, "src/main/cpp/vulkan/VulkanSpectraResidentDemosaicBackend.cpp").readText()
        val runtime = File(app, "src/main/cpp/vulkan/VulkanRuntime.cpp").readText()

        assertTrue(header.contains("bool deferFullReadback = false"))
        assertTrue(header.contains("residentColorGeneration"))
        assertTrue(header.contains("resolveResidentColorOutput"))
        assertTrue(implementation.contains("fullReadbackDeferred"))
        assertTrue(implementation.contains("residentColorGeneration_"))
        assertTrue(runtime.contains("executeSpectraResidentSceneObserverFromAwbCcm"))
        assertTrue(runtime.contains("resolveResidentColorOutput"))
        assertTrue(runtime.contains("executeSpectraResidentTone"))
        assertTrue(runtime.contains("SPECTRA_FP32_POST_CCM_SCENE_TONE_RESIDENT"))
    }

}
