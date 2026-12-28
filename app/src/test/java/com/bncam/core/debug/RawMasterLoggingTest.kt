package com.bncam.core.debug

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawMasterLoggingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun queuedShotsPreserveSeparateMastersAndAnUnwrappedMap() {
        val ui = ShotLogger(folder.root)
        ui.startNewShot("wide","MultiFrame")
        val worker = ui.forkForDeferredWork()
        ui.startNewShot("tele","SingleFrame")
        ui.recordPipelineEvent("RAW Master", "rawCaptureId", "foreign")
        worker.recordPipelineEvent("RAW Master JPEG uuidA", "rawFramesContributing", "8")
        worker.recordPipelineEvent("RAW Master DNG uuidB", "rawFramesContributing", "1")
        val grid = "1,1,0,1,-,0|".repeat(192)
        worker.recordPipelineEvent("RAW Master JPEG uuidA","rawSpatialMap16x12",grid)
        val render = ShotLogger::class.java.getDeclaredMethod("buildIspFile", DiagnosticPayload::class.java)
        render.isAccessible = true
        val report = render.invoke(worker, null as Any?) as String
        assertTrue(report.contains("uuidA",true) && report.contains("uuidB",true))
        assertEquals(2,report.split("rawFramesContributing").size-1)
        assertTrue(report.contains("rawSpatialMap16x12=$grid"))
        assertFalse(report.contains("foreign"))
    }
}
