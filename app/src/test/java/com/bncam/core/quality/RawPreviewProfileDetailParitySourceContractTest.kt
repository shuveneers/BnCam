package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewProfileDetailParitySourceContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/vulkan/VulkanRawPreviewBackend.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    private fun source(relative: String): String = File(appDir, relative).readText()



    @Test
    fun `raw preview detail preserves the 128 byte push constant contract`() {
        val backend = source("src/main/cpp/vulkan/VulkanRawPreviewBackend.cpp")
        assertTrue(backend.contains("static_assert(sizeof(PushConstants) == 128u"))
        assertFalse(backend.substringBefore("static_assert(sizeof(PushConstants)")
            .contains("profileDetailAmount"))
    }
}
