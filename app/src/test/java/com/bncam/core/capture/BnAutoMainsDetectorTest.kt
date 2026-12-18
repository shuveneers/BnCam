package com.bncam.core.capture

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class BnAutoMainsDetectorTest {
    private val none=RawFlickerFrequency.NONE
    private val fifty=RawFlickerFrequency.HZ_50
    private val sixty=RawFlickerFrequency.HZ_60
    private val readout=16_100_000L
    private fun sample(k: Int, hz: Int, shutter: Long=3_000_000L,
                       frame: Long=34_700_000L, phase: Double=.65): BnAutoObservation {
        val t=1_000_000_000L+k*frame
        val w=2*PI*hz/1e9
        val p=w*shutter/2
        val luma=DoubleArray(3072) { i ->
            val texture=.2 + .08*cos(i*.13)+.03*sin(i*.91)
            val band=if(hz==0) 0.0 else .19*sin(p)/p*cos(phase+w*(t+readout*(i/64)/48.0)+p)
            texture*(1+band)*shutter/3e6
        }
        return BnAutoObservation(t, shutter,100,.08,.2,.4,List(4){0.0},3072,0.0,sensorLumaSamples=luma)
    }

    @Test fun resolvesBothFrequenciesFromRowsAcrossRealFrameIntervals() {
        for (frame in listOf(34_700_000L,16_890_000L,40_900_000L)) for (hz in listOf(100,120)) {
            val detector=BnAutoMainsDetector()
            val out=(0..23).map {
                detector.observe("a",sample(it,hz,frame=frame),readout,none).frequency
            }
            assertTrue("$frame $hz $out",out.takeLast(4).all { it==if(hz==100) fifty else sixty })
        }
    }

    @Test fun noLockFromUniformPulseFocusOrStaticBands() {
        for (mode in 0..3) {
            val detector=BnAutoMainsDetector()
            repeat(32) { k ->
                val o=when (mode) {
                    0 -> sample(k,0).copy(sensorLumaSamples=DoubleArray(3072){.18+.08*cos(k*2.0)})
                    1 -> sample(k,100).copy(focusChanging=true)
                    2 -> sample(k,120,frame=33_333_333L)
                    else -> sample(k,100)
                }
                assertEquals(none,detector.observe("a",o,if(mode==3) 0L else readout,none).frequency)
            }
        }
    }

    @Test fun switchesAndNeverTransfersLockToAnotherSensor() {
        val detector=BnAutoMainsDetector()
        for ((index,hz) in listOf(100,120,100).withIndex()) {
            val trace=(0..31).map { detector.observe("main",sample(index*32+it,hz),readout,none).frequency }
            assertTrue(trace.toString(),trace.takeLast(6).all {it==if(hz==100) fifty else sixty})
        }
        assertEquals(none,detector.observe("tele",sample(100,0),readout,none).frequency)
    }

    @Test fun stableHalIsImmediateAndAlignedShutterDoesNotLoseIt() {
        val detector=BnAutoMainsDetector()
        assertEquals(fifty,detector.observe("a",sample(0,0),0,fifty).frequency)
        for(i in 1..160) assertEquals(fifty,
            detector.observe("a",sample(i,0,10_000_000L),0,none).frequency)
        assertEquals(sixty,detector.observe("a",sample(161,0),0,sixty).frequency)
        detector.reset()
        assertEquals(none,detector.observe("a",sample(162,0),0,none).frequency)
    }

    @Test fun ignoresStaleObservationsAndSingleWrongFrame() {
        val detector=BnAutoMainsDetector()
        assertEquals(fifty,detector.observe("a",sample(10,0),0,fifty).frequency)
        assertEquals(fifty,detector.observe("a",sample(9,0),0,sixty).frequency)
        val hits=(11..30).map { detector.observe("a",sample(it,if(it==15) 120 else 0),readout,fifty) }
        assertTrue(hits.all { it.frequency==fifty })
    }

    @Test fun onlyPureLightChangesCanSuppressFalseMotion() {
        val detector = BnAutoMainsDetector()
        fun frame(k: Int) = sample(k, 100).copy(noiseSlope = 1e-6, noiseOffset = 1e-9)
        for (k in 0..15) detector.observe("main", frame(k), readout, none)
        assertTrue(detector.illuminationOnly("main", frame(15).timestampNs))
        assertFalse(detector.illuminationOnly("tele", frame(15).timestampNs))
        assertFalse(detector.illuminationOnly("main", frame(14).timestampNs))
        val moving = frame(16)
        val cells = moving.sensorLumaSamples!!
        for (y in 5..8) for (x in 18..21) cells[y*64+x] += .1
        assertEquals(fifty, detector.observe("main", moving, readout, none).frequency)
        assertFalse(detector.illuminationOnly("main", moving.timestampNs))
    }

    @Test fun expiresUnalignedLockWithoutEvidenceAndRequiresNoiseForMotionOverride() {
        val detector = BnAutoMainsDetector()
        for (k in 0..15) detector.observe("main", sample(k, 120), readout, none)
        assertFalse(detector.illuminationOnly("main", sample(15, 120).timestampNs))
        assertEquals(none, detector.observe("main", sample(120, 0), readout, none).frequency)
    }

    @Test fun resolvesFundamentalFromAsymmetricLamps() {
        for (hz in listOf(50, 60)) {
            val detector = BnAutoMainsDetector()
            val trace = (0..30).map { k ->
                detector.observe("a", sample(k, hz, frame = 31_200_000L), readout, none).frequency
            }
            assertTrue(trace.toString(), trace.takeLast(6).all { it == if (hz == 50) fifty else sixty })
        }
    }

    @Test fun clippedMovingEdgeCannotClearMotion() {
        val detector = BnAutoMainsDetector()
        for (k in 0..16) {
            val o = sample(k, 100).copy(noiseSlope = 1e-6, noiseOffset = 1e-9)
            if (k == 16) for (i in 0..9) o.sensorLumaSamples!![120+i] = 1.0
            detector.observe("main", o, readout, none)
            if (k == 16) assertFalse(detector.illuminationOnly("main", o.timestampNs))
        }
    }

    @Test fun autoAndFixedConvergeToTheSameShutterGridWithoutExtendingFrames() {
        val duration = 34_700_000L
        val limits = BnAutoSensorLimits(ExposureBounds(100, 6400, 100_000L, 500_000_000L),
            500_000_000L, duration, 30_000_000L, 800)
        for (rate in listOf(100, 120)) for (auto in listOf(true, false)) {
            val fixed = RawFlickerConstraint(if (rate == 100) fifty else sixty)
            val detector = BnAutoMainsDetector()
            val engine = BnAutoExposureEngine()
            var decision = BnAutoExposureDecision(5_000_000L, 500, duration, "NONE", 1f, "seed")
            var shutter = decision.targetExposureNs
            var iso = decision.targetISO
            val trace = List(72) { k ->
                val base = sample(k, rate, shutter, duration)
                val values = base.sensorLumaSamples!!
                for (i in values.indices) values[i] *= iso / 1000.0
                val sorted = values.sortedArray()
                val o = base.copy(iso = iso, p20 = sorted[614], p80 = sorted[2457],
                    p98 = sorted[3010], noiseSlope = 1e-6, noiseOffset = 1e-9)
                val constraint = if (auto) detector.observe("main", o, readout, none) else fixed
                val measured = o.copy(confirmedRowModulation = detector.illuminationOnly("main", o.timestampNs))
                decision = engine.observe("main", limits, measured, constraint,
                    committedDecision = decision, continuousTransitions = true, observedFramePeriodNs = duration)
                val warm = decision.warmAllocation(limits, constraint)
                assertTrue(warm.frameDurationNs <= duration)
                shutter = warm.exposureTimeNs
                iso = warm.sensitivityIso
                constraint.frequency to shutter
            }
            assertTrue("rate=$rate auto=$auto $trace", trace.takeLast(16).all {
                it.first == fixed.frequency && fixed.isExposureAligned(it.second)
            })
        }
    }
}
