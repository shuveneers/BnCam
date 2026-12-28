package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone1SourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")



    @Test
    fun milestoneOneTraceContractsRemainWiredIntoBothCaptureRunners() {
        val app = appDir()
        val trace = File(app, "src/main/java/com/bncam/core/quality/NoiseModelTrace.kt").readText()
        val single = File(app, "src/main/java/com/bncam/core/runners/SingleFrameRunner.kt").readText()
        val multi = File(app, "src/main/java/com/bncam/core/runners/MultiFrameRunner.kt").readText()

        val schemaVersion = Regex("CURRENT_SCHEMA_VERSION\\s*=\\s*(\\d+)")
            .find(trace)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue(schemaVersion >= 7)
        assertFalse(trace.contains("\"captureNoiseState\""))
        assertTrue(trace.contains("\"residualNoiseState\""))
        assertTrue(trace.contains("\"noRegret\""))
        assertTrue(trace.contains("\"multiFrame\""))
        assertTrue(trace.contains("\"spectraUnattributedProcessingMs\""))
        assertTrue(trace.contains("runnerPerformance?.toTraceMap()"))
        val performance = File(
            app,
            "src/main/java/com/bncam/core/debug/CapturePerformanceTracker.kt"
        ).readText()
        assertTrue(performance.contains("put(\"schemaVersion\", 2)"))
        assertTrue(performance.contains("sequentialStageDurationsMs"))
        assertTrue(performance.contains("explicitNestedDurationsMs"))
        assertTrue(performance.contains("EXPLICIT_DURATIONS_MAY_OVERLAP"))
        assertTrue(single.contains("captureAttemptId = attemptId"))
        assertTrue(multi.contains("captureAttemptId = attemptId"))
        assertTrue(single.contains("recipe = recipe"))
        assertTrue(multi.contains("recipe = recipe"))
        assertTrue(single.contains("performanceTracker.traceSnapshot()"))
        assertTrue(multi.contains("performanceTracker.traceSnapshot()"))
    }
}
