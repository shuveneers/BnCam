package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone8EVulkanSourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")




    @Test
    fun `m8e does not touch dng fusion jni or ui contracts`() {
        val app = appDir()
        val merger = File(app, "src/main/cpp/DngMerger.cpp").readText()
        val nativeBridge = File(app, "src/main/cpp/native-lib.cpp").readText()

        assertFalse(merger.contains("VulkanSpectraOpponentBackend"))
        assertFalse(merger.contains("SpectraVulkanOpponentQualification"))
        assertFalse(nativeBridge.contains("VulkanSpectraOpponentBackend"))
        assertFalse(nativeBridge.contains("SpectraVulkanOpponentQualification"))
    }
}
