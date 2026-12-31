package com.bncam.core.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraControlPolicyTest {
    @Test
    fun standardMeteringModesUseContextAndDistinctRegions() {
        val auto = CameraMeteringPolicy.plan(MeteringMode.AUTO_DEFAULT_AE, maxAeRegions = 3)
        val center = CameraMeteringPolicy.plan(MeteringMode.CENTER_WEIGHTED, maxAeRegions = 3)
        val average = CameraMeteringPolicy.plan(MeteringMode.FRAME_AVERAGE, maxAeRegions = 3)
        val spot = CameraMeteringPolicy.plan(MeteringMode.SPOT, maxAeRegions = 3)

        assertFalse(auto.restoreInitialAeRegions)
        assertEquals(3, auto.regions.size)
        assertEquals(.30f, auto.regions.last().right - auto.regions.last().left, .0001f)

        assertEquals(3, center.regions.size)
        assertEquals(listOf(200, 300, 500), center.regions.map { it.weight })
        assertEquals(0.70f, center.regions[0].right - center.regions[0].left, 0.0001f)
        assertEquals(0.45f, center.regions[1].right - center.regions[1].left, 0.0001f)
        assertEquals(0.20f, center.regions[2].right - center.regions[2].left, 0.0001f)

        assertEquals(1, average.regions.size)
        assertEquals(NormalizedMeteringRegion(0f, 0f, 1f, 1f, 1000), average.regions.single())

        assertEquals(2, spot.regions.size)
        assertEquals(1f, spot.regions.first().right, 0f)
        assertEquals(1000, spot.regions.last().weight)
        assertEquals(0.158f, spot.regions.last().right - spot.regions.last().left, 0.0001f)
        assertEquals(0.158f, spot.regions.last().bottom - spot.regions.last().top, 0.0001f)
    }

    @Test
    fun autoIncludesContextWhileFavoringCenter() {
        for (limit in 1..5) {
            val plan = CameraMeteringPolicy.plan(MeteringMode.AUTO_DEFAULT_AE, limit)
            assertTrue(plan.supported)
            assertFalse(plan.restoreInitialAeRegions)
            assertEquals(minOf(limit, 3), plan.regions.size)
            for (region in plan.regions) {
                assertEquals(.5f, (region.left + region.right) / 2, .0001f)
                assertEquals(.5f, (region.top + region.bottom) / 2, .0001f)
            }
            // Camera2 weights add per pixel in overlapping rectangles.
            fun weightAt(x: Float, y: Float) = plan.regions.sumOf {
                if (x >= it.left && x < it.right && y >= it.top && y < it.bottom) it.weight else 0
            }
            var total = 0L
            var middle = 0L
            var upperRight = 0L
            for (x in 0 until 100) for (y in 0 until 100) {
                val weight = weightAt((x + .5f) / 100, (y + .5f) / 100)
                total += weight
                if (x in 35..64 && y in 35..64) middle += weight
                if (x >= 80 && y < 10) upperRight += weight
            }
            assertTrue(total > 0)
            assertTrue(middle.toDouble() / total in .12.. .30)
            assertTrue(upperRight <= .012 * total)
            if (limit > 1) assertTrue(upperRight > 0)
        }
    }

    @Test
    fun centerWeightedFallsBackToSingleSixtyPercentRegionBelowThreeRegionCapability() {
        val one = CameraMeteringPolicy.plan(MeteringMode.CENTER_WEIGHTED, maxAeRegions = 1)
        val two = CameraMeteringPolicy.plan(MeteringMode.CENTER_WEIGHTED, maxAeRegions = 2)

        listOf(one, two).forEach { plan ->
            assertTrue(plan.supported)
            assertEquals(1, plan.regions.size)
            assertEquals(1000, plan.regions.single().weight)
            assertEquals(0.60f, plan.regions.single().right - plan.regions.single().left, 0.0001f)
            assertEquals("center_weighted_60_fallback", plan.source)
        }
    }

    @Test
    fun unsupportedCustomMeteringFallsBackToInitialCameraAeState() {
        MeteringMode.entries.forEach { mode ->
            val plan = CameraMeteringPolicy.plan(mode, maxAeRegions = 0)
            assertFalse(plan.supported)
            assertTrue(plan.restoreInitialAeRegions)
            assertTrue(plan.regions.isEmpty())
        }
    }

    @Test
    fun touchKeepsContextAndMode() {
        for (tap in listOf(NormalizedPoint(.82f, .18f), NormalizedPoint(.99f, .01f),
            NormalizedPoint(0f, 1f), NormalizedPoint(.5f, .5f))) {
            for (mode in MeteringMode.entries) for (limit in 1..3) {
                val plan = CameraMeteringPolicy.plan(mode, limit, tap)
                assertEquals(mode, plan.mode)
                assertEquals(minOf(2, limit), plan.regions.size)
                val local = plan.regions.last()
                val size = if (limit > 1) SpatialMetering.SPOT else when (mode) {
                    MeteringMode.AUTO_DEFAULT_AE -> .60f
                    MeteringMode.FRAME_AVERAGE -> .80f
                    MeteringMode.CENTER_WEIGHTED -> .48f
                    MeteringMode.SPOT -> .28f
                }
                assertEquals(size, local.right - local.left, .0001f)
                assertEquals(size, local.bottom - local.top, .0001f)
                assertEquals(tap.x.coerceIn(size/2,1-size/2), (local.left + local.right)/2, .0001f)
                assertEquals(tap.y.coerceIn(size/2,1-size/2), (local.top + local.bottom)/2, .0001f)
                if (limit > 1) {
                    val mass = local.weight * size * size
                    assertTrue(mass / (mass + plan.regions.first().weight) in .19f.. .60f)
                }
            }
        }
    }

    @Test
    fun tappingACornerHighlightMovesTheDominantAreaUntilRelease() {
        val mode = MeteringMode.AUTO_DEFAULT_AE
        val highlight = NormalizedPoint(.94f, .05f)
        for (limit in 1..3) {
            fun weights(tap: NormalizedPoint?): Pair<Int, Int> {
                val regions = CameraMeteringPolicy.plan(mode, limit, tap).regions
                fun at(p: NormalizedPoint) = regions.filter {
                    p.x in it.left..it.right && p.y in it.top..it.bottom
                }.sumOf { it.weight }
                return at(NormalizedPoint(.5f, .5f)) to at(highlight)
            }
            val idle = weights(null)
            val tapped = weights(highlight)
            assertTrue(idle.first > 3 * idle.second)
            assertTrue(if (limit == 1) tapped.second == tapped.first else tapped.second > 10 * tapped.first)
            assertEquals(idle, weights(null))
        }
    }

    @Test
    fun exposureAutoHasNoManualSensorValues() {
        val plan = CameraExposurePolicy.resolve(null, null, 200, 10_000_000L, bounds())

        assertTrue(plan.autoExposure)
        assertTrue(plan.ready)
        assertNull(plan.sensitivityIso)
        assertNull(plan.exposureTimeNs)
    }

    @Test
    fun partialManualPreservesMeasuredProductBeforeFeedback() {
        val isoManual = CameraExposurePolicy.resolve(800, null, 125, 8_000_000L, bounds())
        val shutterManual = CameraExposurePolicy.resolve(null, 20_000_000L, 320, 5_000_000L, bounds())

        assertFalse(isoManual.autoExposure)
        assertTrue(isoManual.ready)
        assertEquals(800, isoManual.sensitivityIso)
        assertEquals(1_250_000L, isoManual.exposureTimeNs)
        assertEquals("camera_ae_auto_shutter", isoManual.exposureSource)

        assertTrue(shutterManual.ready)
        assertEquals(80, shutterManual.sensitivityIso)
        assertEquals(20_000_000L, shutterManual.exposureTimeNs)
        assertEquals("camera_ae_auto_iso", shutterManual.isoSource)
    }

    @Test
    fun partialManualWaitsWhenMeasuredCounterpartIsUnknown() {
        val plan = CameraExposurePolicy.resolve(400, null, null, null, bounds())

        assertFalse(plan.autoExposure)
        assertFalse(plan.ready)
        assertEquals("awaiting_measured_exposureTime", plan.pendingReason)
        assertNull(plan.exposureTimeNs)
    }

    @Test
    fun manualValuesAreClampedToReportedSensorBounds() {
        val plan = CameraExposurePolicy.resolve(99_999, 9_000_000_000L, null, null, bounds())

        assertTrue(plan.ready)
        assertEquals(6400, plan.sensitivityIso)
        assertEquals(1_000_000_000L, plan.exposureTimeNs)
        assertEquals(1_000_000_000L, plan.frameDurationNs)
    }

    private fun bounds() = ExposureBounds(
        minIso = 50,
        maxIso = 6400,
        minExposureNs = 100_000L,
        maxExposureNs = 1_000_000_000L
    )
}
