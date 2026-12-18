package com.bncam.core.performance

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Phase9RawPreviewMemorySourceContractTest {
    private val appDir = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .firstOrNull { File(it, "src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt").isFile }
        ?: error("Unable to locate app module")

    @Test
    fun `raw preview host rgba storage is lazy and slot owned during async output`() {
        val renderer = File(appDir, "src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt").readText()
        val slotDeclaration = renderer.substringAfter("private class OutputSlot").substringBefore("private val allOutputSlots")
        assertFalse(slotDeclaration.contains("val rgba: ByteBuffer = ByteBuffer.allocateDirect(MAX_OUTPUT_BYTES)"))
        assertTrue(slotDeclaration.contains("private var cpuRgba: ByteBuffer? = null"))
        assertTrue(slotDeclaration.contains("fun ensureCpuRgbaBuffer(bytes: Int): ByteBuffer"))
        assertTrue(slotDeclaration.contains("val gpuToken: ByteBuffer = ByteBuffer.allocateDirect(4)"))
        assertFalse(renderer.contains("gpuFallbackRgba"))
        assertTrue(renderer.contains("slot.gpuToken.apply { clear() }"))
        assertTrue(renderer.contains("slot.ensureCpuRgbaBuffer(bytes.toInt()).apply { clear() }"))
        val backend = File(appDir, "src/main/cpp/vulkan/VulkanRawPreviewBackend.cpp").readText()
        assertTrue(backend.contains("request.outputCapacityBytes >= rgbaBytes"))
        assertTrue(backend.contains("if (!gpuResidentOutput && !hasLegacyOutput)"))
        assertTrue(renderer.contains("transitionFrameDropped=true"))
    }

    @Test
    fun `memory optimization preserves fixed preview quality and releases inactive host references`() {
        val renderer = File(appDir, "src/main/java/com/bncam/ui/screens/capture/RawPreviewRenderer.kt").readText()
        assertTrue(renderer.contains("minOf(request.sourceWidth, tier.maxWidth)"))
        assertTrue(renderer.contains("minOf(request.sourceHeight, tier.maxHeight)"))
        assertTrue(renderer.contains("slot.releaseCpuBufferReferences()"))
        assertTrue(renderer.contains("outputSlotLedger.state(slot.id) == RawPreviewOutputSlotState.AVAILABLE"))
        assertTrue(renderer.contains("val analysisBuffer = if (polling) pending?.analysisNv21 else if (mlAnalysisRequested)"))
    }
}
