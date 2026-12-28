package com.bncam.core.quality

import java.io.File
import org.junit.Test
import org.junit.Assert.assertTrue

class Phase3StableWhiteBalanceWiringSourceContractTest {
    @Test
    fun stableGainsAndGreenRatioUseTheSameSnapshot() {
        val calibration = com.bncam.test.ProductionSource.kotlin("core/quality/SensorCalibration")
        assertTrue(calibration.contains("stablePhysicalSystemAutoPair = stableAutoWhiteBalance?.takeIf"))
        assertTrue(calibration.contains("stablePhysicalSystemAutoPair.copyGains()"))
        assertTrue(calibration.contains("stablePhysicalSystemAutoPair.greenEvenOddRatio"))
    }
}
