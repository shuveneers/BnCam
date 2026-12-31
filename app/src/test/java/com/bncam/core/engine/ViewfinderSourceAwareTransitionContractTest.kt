package com.bncam.core.engine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ViewfinderSourceAwareTransitionContractTest {
    private val appDir = File(requireNotNull(System.getProperty("user.dir")))

    @Test
    fun `producer readiness is source aware`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(manager.contains("pending.generation != generation || pending.source != source"))
        assertTrue(manager.contains("markViewfinderProducerFrameReady(source, generation, sensorTimestampNs)"))
        assertTrue(manager.contains("it.source == ViewfinderEffectiveSource.YUV"))
        assertTrue(manager.contains("if (pending.requiresProducerFrame && !pending.producerFrameReady) return false"))
    }

    @Test
    fun `raw completion cannot publish after target moved to yuv`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        val handoff = manager.substringAfter("if (frame.source == targetViewfinderSource) {").substringBefore("@Volatile")
        assertTrue(handoff != manager)
        assertTrue(handoff.substringBefore("} else {").contains("rawPreviewFrameListener?.invoke(frame)"))
        assertTrue(handoff.substringAfter("} else {").contains("frame.close()"))
    }

    @Test
    fun `config readiness immediately reoffers resident raw frame`() {
        val manager = source("src/main/java/com/bncam/core/engine/BnCameraManager.kt")
        assertTrue(manager.contains("offerLatestWarmRawFrameAfterConfig(source, generation, routeRevision)"))
        assertTrue(manager.contains("ringBuffer.latestImageTimestamp(generation) ?: return"))
        assertTrue(manager.contains("rawPreviewConfiguredGeneration == generation"))
    }

    private fun source(relative: String): String = File(appDir, relative).readText()
}
