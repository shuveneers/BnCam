package com.bncam.core.runtime

import com.bncam.core.engine.CameraStreamGeometryPolicy
import com.bncam.core.engine.CameraStreamGeometryPolicy.Extent
import com.bncam.core.engine.CameraStreamGeometryPolicy.RawMode
import org.junit.Assert.*
import org.junit.Test

class RawPreviewResolutionPolicyTest {
    @Test fun defaultFavoursFpsAndKeepsExplicitPriority() {
        assertEquals(RawStreamPriority.FPS,RawStreamPriority.parse(null))
        assertEquals(RawStreamPriority.FPS,RawStreamPriority.parse("unknown"))
        for (priority in RawStreamPriority.entries)
            assertEquals(priority, RawStreamPriority.parse(priority.name))
    }

    @Test fun nativeTierNeverDecimatesNativePayload() {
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

    @Test fun previewMayTradeResolutionForCadenceWithoutChangingMaster() {
        val pixel = Extent(4096,3072)
        val active = Extent(4032,3024)
        val modes = listOf(RawMode(pixel,66_666_667L,true),RawMode(active,16_666_667L),
            RawMode(Extent(4096,2304),8_333_333L))
        val master = CameraStreamGeometryPolicy.selectRaw(modes,active,pixel)!!.size
        assertEquals(pixel, master)
        fun preview(priority: RawStreamPriority) = RawPreviewResolutionPolicy.outputDimensions(
            master.width, master.height, RawPreviewResolutionPolicy.tier(priority))
        assertEquals(1364 to 1024, preview(RawStreamPriority.FPS))
        assertEquals(4096 to 3072, preview(RawStreamPriority.RESOLUTION))
        val sizes = listOf(Extent(640,480),Extent(1280,960),Extent(1440,1080),Extent(1920,1440))
        fun display(fast: Boolean) = CameraStreamGeometryPolicy.selectDisplay(sizes,1440,fast) {
            if (it.width <= 1280) 16_666_667L else 33_333_333L
        }
        assertEquals(Extent(1280,960),display(true))
        assertEquals(Extent(1920,1440),display(false))
        assertEquals(pixel,CameraStreamGeometryPolicy.selectRaw(modes,active,pixel)!!.size)
    }
}
