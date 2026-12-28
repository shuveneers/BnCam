package com.bncam.core.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemosaicNativeContractTest {
    private val appDir: File = sequenceOf(File("."), File("app"))
        .firstOrNull { File(it, "src/main/cpp/Demosaic.cpp").isFile }
        ?: error("Cannot locate app module from ${File(".").absolutePath}")

    @Test
    fun raw10AndRawSensorUseOneDemosaicResolverAndRenderer() {
        val kotlinSource = File(appDir, "src/main/java/com/bncam/core/engine/ImageUtils.kt").readText()
        val nativeSource = File(appDir, "src/main/cpp/native-lib.cpp").readText()
        val ispSource = File(appDir, "src/main/cpp/IspCore.cpp").readText()

        assertEquals(1, Regex("private external fun renderJpegFromMasterNative").findAll(kotlinSource).count())
        assertTrue(nativeSource.contains("RawSourceFormat::RAW10 : RawSourceFormat::RAW_SENSOR"))
        assertEquals(1, Regex("resolveDemosaicForFrame\\(").findAll(ispSource).count())
        assertEquals(1, Regex("demosaicMalvar2004ToRgb32f\\(").findAll(ispSource).count())
        assertEquals(1, Regex("demosaicMenon2007ToRgb32f\\(").findAll(ispSource).count())
    }

    @Test
    fun requiredDemosaicDebugFieldsAreExported() {
        val isp = File(appDir, "src/main/cpp/IspCore.cpp").readText()
        listOf("requestedDemosaicMode=", "resolvedDemosaicAlgorithm=", "phase16DemosaicFallback=",
            "phase16DemosaicMs=").forEach { assertTrue("Missing $it", isp.contains(it)) }
    }


    @Test
    fun rawBayerJpegPolicyKeepsDngAndYuvOutsideRenderer() {
        val ispSource = File(appDir, "src/main/cpp/IspCore.cpp").readText()
        val dngSource = File(appDir, "src/main/cpp/DngMerger.cpp").readText()
        assertTrue(ispSource.contains("yuvUntouched=true"))
        assertTrue(ispSource.contains("dngUntouched=true"))
        assertTrue(dngSource.contains("dngAppliedExposureGain=false"))
        assertTrue(dngSource.contains("dngAppliedToneCurve=false"))
        assertTrue(dngSource.contains("dngAppliedDenoise=false"))
        assertTrue(dngSource.contains("dngAppliedSharpen=false"))
    }


    @Test
    fun retiredAlgorithmsAreRedirectedBeforeDispatch() {
        val isp = File(appDir, "src/main/cpp/IspCore.cpp").readText()
        val dispatch = isp.substringBefore("DemosaicRunStats demosaicRunStats")
        assertTrue(dispatch.contains("demosaicResolution.algorithm = DemosaicAlgorithm::RcdInspired"))
        assertTrue(dispatch.contains("demosaicResolution.algorithm = DemosaicAlgorithm::AmazeInspired"))
        val native = File(appDir, "src/main/cpp/native-lib.cpp").readText()
        assertTrue(native.contains("cfaShiftOddXY"))
    }
}
