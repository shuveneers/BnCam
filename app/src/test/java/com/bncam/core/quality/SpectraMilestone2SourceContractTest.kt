package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraMilestone2SourceContractTest {
    private fun appDir(): File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/IspCore.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    @Test
    fun covariancePropagationIsImplementedForEveryRequestedIspStage() {
        val app = appDir()
        val propagation = File(app, "src/main/cpp/SpectraNoisePropagation.h").readText()
        val header = File(app, "src/main/cpp/IspCore.h").readText()
        val cpp = File(app, "src/main/cpp/IspCore.cpp").readText()

        assertTrue(propagation.contains("multiply("))
        assertTrue(propagation.contains("propagateAwb("))
        assertTrue(propagation.contains("propagateDemosaic("))
        assertTrue(propagation.contains("propagateOpponentGains("))
        assertTrue(propagation.contains("piecewiseLinearCurveDerivative("))
        assertTrue(propagation.contains("propagateColourMatrix("))
        assertTrue(propagation.contains("A_SIGMA_AT_PRE_NONNEGATIVE_CLAMP"))
        assertTrue(header.contains("SYMMETRIC_PSD_BOUNDED"))
        // Value-initialize all nine entries without a manually counted initializer list.
        assertTrue(header.contains("std::array<float, 9> covarianceRgb{};"))
        assertFalse(header.contains("std::array<float, 9> covarianceRgb{0.0f,"))

        assertTrue(header.contains("spectra2::NoiseState preDemosaic"))
        assertTrue(header.contains("spectra2::NoiseState postDemosaic"))
        assertTrue(header.contains("spectra2::NoiseState postAwb"))
        assertTrue(header.contains("spectra2::NoiseState postColourTransform"))
        assertTrue(header.contains("spectra2::NoiseState postTone"))

        assertTrue(cpp.contains("propagateDemosaic("))
        assertTrue(cpp.contains("propagateAwb("))
        assertTrue(cpp.contains("spectraPostDemosaic"))
        assertTrue(cpp.contains("spectraPostAwb"))
        assertTrue(cpp.contains("spectraPostColourTransform"))
        assertTrue(cpp.contains("spectraPostTone"))
        assertTrue(cpp.contains("spectraToneCurveDerivative"))
        assertTrue(cpp.contains("spectraSectionCurveDerivative"))
        assertTrue(cpp.contains("spectraGammaCurveDerivative"))
        assertTrue(cpp.contains("spectraTotalToneDerivative"))
    }

}
