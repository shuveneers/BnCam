package com.bncam.core.capture

import org.junit.Assert.*
import org.junit.Test

class BnAutoNoiseRecoveryTest {
    private val limits = BnAutoSensorLimits(ExposureBounds(100, 32000, 100000L, 500000000L),
        500000000L, 33000000L, 40000000L, 1600)
    private val rng = java.util.Random(23)
    private fun noisy(i: Int) = BnAutoObservation(1L+i*66000000L, 30000000L, 6000,
        .004, .011, .023, List(4) { 0.0 }, 3072, 0.0, .0001, .000035,
        8000000L, 8000000L, .95f, diffuseP50=.008,
        sensorLumaSamples=DoubleArray(3072) { (.008+.003*rng.nextGaussian()).coerceAtLeast(0.0) })

    @Test fun noisyStaticThenMovingThenStopped() {
        val engine = BnAutoExposureEngine()
        fun step(o: BnAutoObservation) = engine.observe("main", limits, o)
        repeat(30) { step(noisy(it)) }
        val quiet = step(noisy(30))
        assertTrue(quiet.reason, quiet.targetExposureNs > limits.fallbackHandheldNs)
        val subject = noisy(31)
        subject.sensorLumaSamples!!.fill(.3, 0, 256)
        assertTrue(step(subject).targetExposureNs <= 8000000L)
        repeat(24) { step(noisy(32+it)) }
        assertTrue(step(noisy(56)).targetExposureNs > 8000000L)
    }

    @Test fun bothFrequenciesHaveAlternativesAndFixedHardwareHasOne() {
        for (f in listOf(RawFlickerFrequency.HZ_50, RawFlickerFrequency.HZ_60)) {
            val flicker = RawFlickerConstraint(f)
            val e = BnAutoExposureEngine()
            e.observe("a", limits, noisy(0), flicker)
            val d = e.observe("a", limits, noisy(1), flicker)
            assertTrue(d.reason, flicker.isExposureAligned(d.targetExposureNs))
            assertTrue(d.reason.substringAfter("candidateCount=").substringBefore(";").toInt() > 1)
        }
        val fixed = limits.copy(bounds=ExposureBounds(400,400,10000000L,10000000L))
        val d = BnAutoExposureEngine().observe("b",fixed,noisy(0))
        assertTrue(d.reason.contains("candidateCount=1;"))
    }
}
