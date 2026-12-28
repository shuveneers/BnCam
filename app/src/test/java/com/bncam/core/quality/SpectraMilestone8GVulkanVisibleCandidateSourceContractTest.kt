package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone8GVulkanVisibleCandidateSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")




    @Test
    fun `schema 18 exports candidate qualification without touching protected pipelines`() {
        val app = appDir()
        val noiseTrace = File(
            app,
            "src/main/java/com/bncam/core/quality/NoiseModelTrace.kt"
        ).readText()
        val merger = File(app, "src/main/cpp/DngMerger.cpp").readText()
        val nativeBridge = File(app, "src/main/cpp/native-lib.cpp").readText()
        val schemaVersion = Regex("CURRENT_SCHEMA_VERSION\\s*=\\s*(\\d+)")
            .find(noiseTrace)?.groupValues?.get(1)?.toInt() ?: 0

        assertTrue(schemaVersion >= 18)
        assertTrue(noiseTrace.contains("\"vulkanVisibleChromaCandidate\""))
        assertFalse(merger.contains("VulkanSpectraVisibleChromaBackend"))
        assertFalse(nativeBridge.contains("VulkanSpectraVisibleChromaBackend"))
        assertFalse(merger.contains("SpectraVulkanVisibleChromaQualification"))
        assertFalse(nativeBridge.contains("SpectraVulkanVisibleChromaQualification"))
    }
}
