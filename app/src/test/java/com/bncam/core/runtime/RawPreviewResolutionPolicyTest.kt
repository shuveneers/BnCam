package com.bncam.core.runtime

import com.bncam.core.engine.CameraStreamGeometryPolicy
import com.bncam.core.engine.CameraStreamGeometryPolicy.Extent
import com.bncam.core.engine.CameraStreamGeometryPolicy.RawMode
import org.junit.Assert.*
import org.junit.Test

class RawPreviewResolutionPolicyTest {
    @Test fun defaultNeverDecimatesNativePayload() {
        assertEquals(RawStreamPriority.RESOLUTION,RawStreamPriority.parse(null))
        for ((w,h) in listOf(4096 to 3072,4080 to 3060,8192 to 6144,4000 to 3000,4032 to 3024)) {
            assertEquals(1,RawPreviewResolutionPolicy.cfaCellDecimation(w,h))
            assertEquals(w to h,RawPreviewResolutionPolicy.outputDimensions(w,h))
        }
        assertEquals(4080 to 3072,RawPreviewResolutionPolicy.outputDimensions(4081,3073))
    }

    @Test fun explicitFpsKeepsFullFieldAndBoundsAuxiliaryAnalysis() {
        assertEquals(1360 to 1024,RawPreviewResolutionPolicy.outputDimensions(4080,3072,
            RawPreviewResolutionPolicy.tier(RawStreamPriority.FPS)))
        for (w in listOf(1440,2048,4080,8192,16384)) {
            assertTrue(w / RawPreviewResolutionPolicy.analysisStride(w,1080) <= 512)
        }
    }

    @Test fun largestCalibratedOutputIncludesHighListAndFastestBreaksTiesBySize() {
        val pixel=Extent(4096,3072)
        val active=Extent(4032,3024)
        val modes=listOf(RawMode(pixel,66_666_667L,true),RawMode(active,16_666_667L),
            RawMode(Extent(4096,2304),8_333_333L))
        fun select(fast:Boolean, list:List<RawMode> = modes) =
            CameraStreamGeometryPolicy.selectRaw(list,active,pixel,fast)?.size
        assertEquals(pixel,select(false))
        assertEquals(active,select(true))
        assertEquals(pixel,select(true,listOf(modes[0].copy(durationNs=16_666_668L),modes[1])))
        assertEquals(active,select(true,listOf(modes[0].copy(durationNs=0L),modes[1])))
    }
}
