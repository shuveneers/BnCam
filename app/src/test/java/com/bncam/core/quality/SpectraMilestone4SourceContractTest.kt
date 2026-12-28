package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone4SourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")



    @Test
    fun schemaEightOrLaterExportsPrePostResidualsAndNestedTiming() {
        val app = appDir()
        val trace = File(app, "src/main/java/com/bncam/core/quality/NoiseModelTrace.kt").readText()
        val contract = File(app, "src/main/java/com/bncam/core/quality/SpectraVisibleChroma.kt").readText()
        val residual = File(app, "src/main/java/com/bncam/core/quality/ResidualNoiseState.kt").readText()

        val schemaVersion = Regex("CURRENT_SCHEMA_VERSION\\s*=\\s*(\\d+)")
            .find(trace)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue(schemaVersion >= 8)
        assertTrue(trace.contains("\"visibleChroma\" to visibleChroma.toTraceMap()"))
        assertTrue(trace.contains("spectraVisibleChromaTimingMode"))
        assertTrue(contract.contains("inputVarianceRG"))
        assertTrue(contract.contains("outputVarianceRG"))
        assertTrue(contract.contains("NESTED_IN_FINAL_OUTPUT_PASS_MS"))
        assertTrue(residual.contains("postVisibleChroma"))
        assertTrue(residual.contains("\"visibleChroma\" to transitionTraceMap"))
    }

}
