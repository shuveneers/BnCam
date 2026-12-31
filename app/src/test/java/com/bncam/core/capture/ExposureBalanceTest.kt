package com.bncam.core.capture

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log2

class ExposureBalanceTest {
    @Test fun oldThresholdsAndPhysicalProducts() {
        val b = ExposureBounds(50,6400,10000L,100000000L)
        val policy = DefaultRawShutterManualFallbackPolicy
        val initial = policy.initial(1e9,.18f,25000000L,b)!!
        for (f in listOf(.005f,.05f)) {
            val neighbors = (-1..1).map { policy.adapt(initial,.18f,f+it*.000001f,25000000L,b) }
            for ((before,after) in neighbors.zipWithNext()) {
                assertTrue(abs(after.lastCorrectionEv-before.lastCorrectionEv)<.01)
                assertTrue(abs(log2(after.exposureProduct/before.exposureProduct))<.01)
                assertEquals(after.exposureTimeNs.toDouble()*after.sensitivityIso,after.exposureProduct,0.0)
            }
        }
        assertTrue(DefaultRawExposureTargetModel.highlightPenaltyEv(.01f)<.10f)
        assertTrue(DefaultRawExposureTargetModel.highlightPenaltyEv(.02f)<.20f)
    }

    @Test fun coloredLightsAreNotWhiteAcrossBayerPhases() {
        for (red in 0..3) {
            val channels = Array(4) { doubleArrayOf(.02) }
            channels[red][0] = 1.0
            assertTrue(SpatialMetering.corroboratedPeak(channels,0,red)<.25)
            channels[red][0] = .02
            channels[red xor 1][0] = 1.0
            channels[red xor 2][0] = 1.0
            assertTrue(SpatialMetering.corroboratedPeak(channels,0,red)<.25)
            channels[red][0] = 1.0
            assertTrue(SpatialMetering.corroboratedPeak(channels,0,red)>.80)
            channels[red xor 3][0] = 1.0
            assertEquals(1.0,SpatialMetering.corroboratedPeak(channels,0,red),.00001)
        }
    }

    @Test fun historyReportsOnlyObservedPairsInCurrentSession() {
        val history = ExposureResultHistory()
        fun record(g: Int, ts: Long) = history.record(g,"main",1,1,1,2,ts,200,100,1,2,false,0,null,null)
        for (ts in 1L..60L) record(2,ts)
        fun text(sensor: String, ts: Long) = history.snapshot(2,sensor,ts,60,400,100)
        assertTrue(text("main",57).endsWith("selectedMinusRenderedEv=1.0"))
        assertTrue(text("main",1).endsWith("selectedMinusRenderedEv=null"))
        assertEquals("no_matching_results",text("tele",57))
        record(3,61)
        record(2,62)
        assertEquals("no_matching_results",text("main",57))
    }
}
