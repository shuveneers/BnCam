package com.bncam.core.quality

import java.io.File
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class Phase3NoiseCalibrationSeparationSourceContractTest {
    @Test
    fun `spectra processing authority is separate from physical noise calibration`() {
        val isp = com.bncam.test.ProductionSource.native("IspCore.cpp")
        assertTrue(isp.contains("const bool physicalNoiseStatisticsActive = frozenPhysicalNoise.available;"))
        assertTrue(isp.contains("request.noiseModelValid = frozenPhysicalNoise.available;"))
        assertTrue(isp.contains("meta.calibration.spectraProcessingMode == 0"))
        assertTrue(isp.contains("executeSpectraRawFinalizeFromRawNormalize("))
    }
}
