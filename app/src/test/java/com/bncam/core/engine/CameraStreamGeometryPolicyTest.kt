package com.bncam.core.engine

import com.bncam.core.engine.CameraStreamGeometryPolicy.Extent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraStreamGeometryPolicyTest {
    @Test fun yuvMasterUsesLargestFullFovEvenIfCroppedOrPreviewSizesAreAvailable() {
        val full = Extent(4000,3000)
        val sizes = listOf(Extent(1440,1080),Extent(5120,2880),full,Extent(1920,1080))
        assertEquals(full,CameraStreamGeometryPolicy.selectYuv(sizes,4000,3000))
        assertEquals(full,CameraStreamGeometryPolicy.selectYuv(sizes.reversed(),4000,3000))
    }

    @Test fun yuvFallsBackToLargestRealSizeOnlyWhenNoAspectMatches() {
        val size = Extent(1920,1080)
        val sizes = listOf(Extent(0,0),Extent(1280,720),size)
        assertEquals(size,CameraStreamGeometryPolicy.selectYuv(sizes,4000,3000))
        assertEquals(size,CameraStreamGeometryPolicy.selectYuv(sizes,0,0))
        assertEquals(null,CameraStreamGeometryPolicy.selectYuv(emptyList(),4000,3000))
    }

    @Test
    fun `orientation does not change full fov classification`() {
        val portrait = CameraStreamGeometryPolicy.fullFovCandidates(
            candidates = listOf(CameraStreamGeometryPolicy.Extent(1080, 1440)),
            sensorWidth = 4000,
            sensorHeight = 3000
        )
        assertTrue(portrait.isNotEmpty())
    }
}
