package com.bncam.core.capture

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class BnAutoMainsTest {
    private val frame = 33_333_333L
    private val limits = BnAutoSensorLimits(ExposureBounds(100, 6400, 100_000L, 500_000_000L),
        500_000_000L, frame, 30_000_000L, 800)
    private val mains = RawFlickerConstraint(RawFlickerFrequency.HZ_50)

    private fun simulate(rate: Int, sensor: BnAutoSensorLimits, flat: Boolean = false,
                         constraint: RawFlickerConstraint = mains): List<Long> {
        val engine = BnAutoExposureEngine()
        var decision = BnAutoExposureDecision(10_000_000L, 330, frame, "NONE", 1f, "seed")
        return List(72) { i ->
            val w = decision.warmAllocation(sensor, constraint)
            val t = 1_000_000_000L + i * sensor.minStreamFrameDurationNs
            val phase = PI * rate * w.exposureTimeNs / 1e9
            val light = 1.0 + .40 * sin(phase)/phase * cos(2 * PI * rate * t/1e9 + phase)
            val p = .09 * light * w.realizedExposureProduct / 1e9
            val o = BnAutoObservation(t, w.exposureTimeNs, w.sensitivityIso,
                p/2, p, 1.05*p, List(4) { 0.0 }, 3072, 0.0, noiseSlope=1e-6, noiseOffset=1e-9,
                sensorLumaSamples=DoubleArray(3072) { p * (if (flat) 1.0 else .6 + (it%23)/30.0) })
            decision = engine.observe("a", sensor, o, constraint, committedDecision=decision,
                continuousTransitions=true, observedFramePeriodNs=sensor.minStreamFrameDurationNs)
            val allocation = decision.warmAllocation(sensor, constraint)
            assertTrue(allocation.frameDurationNs <= sensor.minStreamFrameDurationNs)
            allocation.exposureTimeNs
        }
    }

    @Test fun flatSceneDoesNotLosePeriodAfterModulationStops() {
        val trace = simulate(100, limits.copy(fallbackHandheldNs=5_000_000L), true)
        assertTrue(trace.toString(), trace.takeLast(28).all { it == 10_000_000L })
    }

    @Test fun residualMainsPulseCanUseFullCycleWithinExistingBounds() {
        val trace = simulate(50, limits)
        assertTrue(trace.toString(), trace.takeLast(28).all { it == 20_000_000L })
    }

    @Test fun fastStreamNeverStretchesToFitFullCycle() {
        val trace = simulate(50, limits.copy(minStreamFrameDurationNs=16_666_667L))
        assertTrue(trace.toString(), trace.takeLast(28).all { it == 10_000_000L })
    }

    @Test fun normalMainsUsesAlignedShuttersAtBothFrequencies() {
        for (freq in listOf(RawFlickerFrequency.HZ_50,RawFlickerFrequency.HZ_60)) {
            val f=RawFlickerConstraint(freq)
            val trace=simulate(freq.lightPeriodsPerSecond!!.toInt(),limits,constraint=f)
            assertTrue(trace.toString(),trace.takeLast(28).all(f::isExposureAligned))
        }
    }

    @Test fun longStillCanKeepFullCycleAtPreviewRateWithoutExceedingIsoLimit() {
        val d = BnAutoExposureDecision(40_000_000L, 400, 40_000_000L, "NONE", 1f, "test",
            fullCycleFrequency=RawFlickerFrequency.HZ_50)
        val warm=d.warmAllocation(limits,mains)
        assertEquals(20_000_000L,warm.exposureTimeNs)
        assertEquals(800,warm.sensitivityIso)
        assertEquals(30_000_000L,d.copy(targetISO=4200).warmAllocation(limits,mains).exposureTimeNs)
        assertEquals(33_333_333L,d.warmAllocation(limits,RawFlickerConstraint()).exposureTimeNs)
        val sixty=RawFlickerConstraint(RawFlickerFrequency.HZ_60)
        assertEquals(25_000_000L,d.warmAllocation(limits.copy(minStreamFrameDurationNs=26_000_000L),sixty).exposureTimeNs)
    }

    @Test fun residualLockIsScopedToContinuousEvidence() {
        val pulse=BnAutoFlickerSafetyPolicy.ResidualPulse()
        fun sample(i: Int) = BnAutoObservation(1_000_000_000L+i*frame,10_000_000L,200,.1,
            if(i%2==0) .2 else .3,.5,List(4){0.0},3072,0.0)
        val mod=BnAutoMotionEvidence.Status.LIGHT_MODULATION
        assertFalse(pulse.observe(mains,null,sample(0),mod))
        assertFalse(pulse.observe(mains,sample(0),sample(1),mod))
        assertFalse(pulse.observe(mains,sample(1),sample(2),mod))
        assertTrue(pulse.observe(mains,sample(2),sample(3),mod))
        assertFalse(pulse.observe(mains,sample(3),sample(4),BnAutoMotionEvidence.Status.MOVING))
        assertFalse(pulse.observe(mains,sample(4),sample(5),mod))
        assertFalse(pulse.observe(mains,sample(5),sample(6),mod))
        assertFalse(pulse.observe(RawFlickerConstraint(),sample(6),sample(7),mod))
    }

    @Test fun brightSceneAndMotionDoNotGetForcedToTenMs() {
        for (bright in listOf(false,true)) {
            val e=BnAutoExposureEngine()
            val o=BnAutoObservation(1_000_000_000L, 5_000_000L, 100, .1, .5, .99,
                List(4) { if(bright) .05 else 0.0 },3072,.3,
                subjectMotionCeilingNs=if(bright) null else 3_000_000L,subjectMotionConfidence=.95f)
            val d=e.observe("b",limits,o,mains)
            assertTrue(d.summary(),d.targetExposureNs <= if(bright) 5_000_000L else 3_000_000L)
        }
    }
}
