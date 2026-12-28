package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone3ASourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")


    @Test
    fun traceSchemaSevenRetainsPerBandObservabilityAndNestedTiming() {
        val app = appDir()
        val trace = File(
            app,
            "src/main/java/com/bncam/core/quality/NoiseModelTrace.kt"
        ).readText()
        val contract = File(
            app,
            "src/main/java/com/bncam/core/quality/SpectraChromaBands.kt"
        ).readText()

        val schemaVersion = Regex("CURRENT_SCHEMA_VERSION\\s*=\\s*(\\d+)")
            .find(trace)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue(schemaVersion >= 7)
        assertTrue(trace.contains("\"multiscaleChroma\""))
        assertTrue(trace.contains("chromaFineProcessingMs"))
        assertTrue(contract.contains("BAND_SPLIT_AND_DEFAULT_AUTHORITY_PENDING_DEVICE_VALIDATION"))
        assertTrue(contract.contains("NESTED_IN_PASS2_PASS3_TOTALS"))
        assertTrue(contract.contains("noRegretMeanAcceptance"))
        assertTrue(contract.contains("maximumCorrectionScale"))
    }


}
