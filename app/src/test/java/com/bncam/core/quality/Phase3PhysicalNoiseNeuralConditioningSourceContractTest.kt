package com.bncam.core.quality

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3PhysicalNoiseNeuralConditioningSourceContractTest {
    @Test
    fun `physical baseline dynamic iso and neural have one noise authority chain`() {
        val isp = com.bncam.test.ProductionSource.native("IspCore.cpp")
        for (binding in listOf("request", "neuralEvidence")) {
            assertTrue(isp.contains("$binding.effectiveS = frozenPhysicalNoise.shotS"))
            assertTrue(isp.contains("$binding.effectiveO = frozenPhysicalNoise.readO"))
        }
        assertTrue(isp.contains("neuralRequest.prepared.core.noise.valid()"))
        assertTrue(isp.contains("prepareNeuralProductionContext(neuralEvidence)"))
    }
}
