package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone7SourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module")



    @Test
    fun `schema 11 exports complete downstream observability`() {
        val app = appDir()
        val trace = File(
            app,
            "src/main/java/com/bncam/core/quality/NoiseModelTrace.kt"
        ).readText()
        val downstream = File(
            app,
            "src/main/java/com/bncam/core/quality/SpectraDownstreamIsp.kt"
        ).readText()

        val schemaVersion = Regex("CURRENT_SCHEMA_VERSION\\s*=\\s*(\\d+)")
            .find(trace)?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue(schemaVersion >= 11)
        assertTrue(trace.contains("SpectraDownstreamIspTrace.fromNativeStats"))
        assertTrue(trace.contains("\"downstreamIsp\" to downstreamIsp.toTraceMap()"))
        assertTrue(trace.contains("spectraDownstreamPropagationMs"))
        assertTrue(downstream.contains("noiseRejectedPixelCount"))
        assertTrue(downstream.contains("maximumPredictedVarianceGain"))
        assertTrue(downstream.contains("localContrastApplied"))
    }

    @Test
    fun `milestone 7 does not add downstream processing to dng or jni`() {
        val app = appDir()
        val merger = File(app, "src/main/cpp/DngMerger.cpp").readText()
        val nativeBridge = File(app, "src/main/cpp/native-lib.cpp").readText()

        assertFalse(merger.contains("SpectraDownstreamIsp"))
        assertFalse(merger.contains("noiseAwareSharpen"))
        assertFalse(nativeBridge.contains("SpectraDownstreamIsp"))
    }
}
