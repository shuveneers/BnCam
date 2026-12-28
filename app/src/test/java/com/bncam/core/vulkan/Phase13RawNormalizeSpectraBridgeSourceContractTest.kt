package com.bncam.core.vulkan

import java.io.File
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class Phase13RawNormalizeSpectraBridgeSourceContractTest {
    private val appDir = File(System.getProperty("user.dir"))
    private fun source(path: String): String = File(appDir, path).readText()



    @Test
    fun externalResidentContractDoesNotExposeVulkanHandleThroughJni() {
        val imageUtils = source("src/main/java/com/bncam/core/engine/ImageUtils.kt")
        assertFalse(imageUtils.contains("VkBuffer"))
        assertFalse(imageUtils.contains("externalResidentInputBuffer"))
    }
}
