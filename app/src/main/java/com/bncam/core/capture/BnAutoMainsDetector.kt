package com.bncam.core.capture

import kotlin.math.*

/**
 * Auto mode only. Test the spatial AND temporal phase of the existing
 * 64x48 RAW meter. Frame-average brightness alone aliases at video rates.
 * Fit the difference of two box-integrated sinusoids, including actual
 * shutter, row readout and sensor timestamps. No probe shots or AE changes.
 */
internal class BnAutoMainsDetector {
    private val rows = DoubleArray(48)
    private var cleanPairNs = 0L
    private var prior: BnAutoObservation? = null
    private var skew = 0L
    private var key = ""
    private var candidate = RawFlickerFrequency.NONE
    private var count = 0
    private var lastHit = 0L
    private var lock = RawFlickerFrequency.NONE
    private var lastEvidence = 0L
    private var confirmedAt = 0L
    private var lastHal = RawFlickerFrequency.NONE
    // Full-wave drivers often pulse twice per mains period. Asymmetric
    // drivers can leave a strong fundamental even at a 10 ms shutter.
    private val fits = arrayOf(Fit(100), Fit(120), Fit(50), Fit(60))

    @Synchronized fun reset() {
        key = ""
        cleanPairNs = 0L
        prior = null
        fits.forEach { it.clear() }
        lastHit = 0L
        count = 0
        lastEvidence = 0L
        confirmedAt = 0L
        lastHal = RawFlickerFrequency.NONE
        candidate = RawFlickerFrequency.NONE
        lock = RawFlickerFrequency.NONE
    }

    private class Fit(val hz: Int) {
        private var xx = 0.0
        private var yy = 0.0
        private var xy = 0.0
        private var xz = 0.0
        private var yz = 0.0
        private var zz = 0.0
        fun clear() {
            xx = 0.0
            yy = 0.0
            xy = 0.0
            xz = 0.0
            yz = 0.0
            zz = 0.0
        }

        fun score(rows: DoubleArray, a: BnAutoObservation, b: BnAutoObservation, skew: Long): Double {
            val omega = 2.0 * PI * hz / 1e9
            val pa = omega * a.exposureNs * .5
            val pb = omega * b.exposureNs * .5
            val ta = omega * (a.timestampNs % 1_000_000_000L) + pa
            val tb = omega * (b.timestampNs % 1_000_000_000L) + pb
            val ga = sin(pa)/pa
            val gb = sin(pb)/pb
            var x = gb*cos(tb) - ga*cos(ta)
            var y = gb*sin(tb) - ga*sin(ta)
            val step = omega * skew / rows.size
            val cs = cos(step)
            val sn = sin(step)
            // Exponential memory requires a consistent phase across observations.
            xx *= .67; yy *= .67; xy *= .67; xz *= .67; yz *= .67; zz *= .67
            for (z in rows) {
                if (z.isFinite()) {
                    xx += x*x; yy += y*y; xy += x*y
                    xz += x*z; yz += y*z; zz += z*z
                }
                val next = x*cs - y*sn
                y = x*sn + y*cs
                x = next
            }
            val det = xx*yy - xy*xy
            if (det < 1e-7 || zz < .001) return 0.0
            val u = (yy*xz - xy*yz)/det
            val v = (xx*yz - xy*xz)/det
            if (u*u + v*v !in .0004..1.45) return 0.0
            return ((u*xz + v*yz)/zz).coerceIn(0.0,1.0)
        }
    }

    private fun bands(a: BnAutoObservation, b: BnAutoObservation, readoutNs: Long): RawFlickerFrequency {
        val old = a.sensorLumaSamples ?: return RawFlickerFrequency.NONE
        val now = b.sensorLumaSamples ?: return RawFlickerFrequency.NONE
        if (old.size != 3072 || now.size != old.size || a.focusChanging || b.focusChanging ||
            readoutNs !in 3_000_000L..150_000_000L || abs(readoutNs-skew) > readoutNs/50 ||
            b.timestampNs-a.timestampNs !in 1..250_000_000L) return RawFlickerFrequency.NONE
        val ratio = b.exposureNs.toDouble()*b.iso/(a.exposureNs.toDouble()*a.iso)
        if (ratio !in .5..2.0) return RawFlickerFrequency.NONE
        var valid = 0
        var energy = 0.0
        var sum = 0.0
        for (row in rows.indices) {
            var n = 0
            var mean = 0.0
            var square = 0.0
            for (i in row*64 until row*64+64) {
                val p = old[i]*ratio
                val q = now[i]
                if (p !in .015..0.88 || q !in .015..0.88 || old[i] > .88) continue
                val d = 2.0*(q-p)/(p+q)
                mean += d
                square += d*d
                n++
            }
            rows[row] = Double.NaN
            if (n < 24) continue
            mean /= n
            if (square/n - mean*mean > .01) continue
            rows[row] = mean
            sum += mean
            energy += mean*mean
            valid++
        }
        if (valid < 32 || energy/valid - (sum/valid).pow(2) < .000064) return RawFlickerFrequency.NONE
        val f50 = max(fits[0].score(rows,a,b,readoutNs), fits[2].score(rows,a,b,readoutNs))
        val f60 = max(fits[1].score(rows,a,b,readoutNs), fits[3].score(rows,a,b,readoutNs))
        if (max(f50,f60) < .86 || abs(f50-f60) < .09) return RawFlickerFrequency.NONE
        return if (f50 > f60) RawFlickerFrequency.HZ_50 else RawFlickerFrequency.HZ_60
    }

    // A row-wise lighting fit alone never clears motion. After removing
    // the measured row gain, require the remaining per-cell differences
    // to be compatible with sensor noise across the whole field.
    private fun cleanPair(a: BnAutoObservation,b: BnAutoObservation): Boolean {
        val x=a.sensorLumaSamples ?: return false
        val y=b.sensorLumaSamples ?: return false
        val sa=a.noiseSlope ?: return false
        val sb=b.noiseSlope ?: return false
        val oa=a.noiseOffset ?: return false
        val ob=b.noiseOffset ?: return false
        val ratio=b.exposureNs.toDouble()*b.iso/(a.exposureNs.toDouble()*a.iso)
        var valid=0
        var changed=0
        for (row in rows.indices) {
            val d=rows[row]
            if (!d.isFinite() || abs(d)>.85) return false
            val gain=ratio*(2+d)/(2-d)
            var bad=0
            for (i in row*64 until row*64+64) {
                val expected=x[i]*gain
                if (expected !in .01..0.88 || y[i] !in .01..0.88) {
                    // A moving shadow or specular edge can leave the linear range.
                    // Never discard the transition as if both cells were clipped.
                    if ((expected in .01..0.88) != (y[i] in .01..0.88)) return false
                    continue
                }
                val variance=(sb*y[i]+ob+b.quantizationVariance +
                    gain*gain*(sa*x[i]+oa+a.quantizationVariance))*.25
                if (!(variance>0.0 && variance.isFinite())) return false
                val diff=y[i]-expected
                if (diff*diff>12.25*variance) {
                    if (++bad>3) return false
                    changed++
                }
                valid++
            }
        }
        return valid>=1536 && changed<=valid*.01
    }

    @Synchronized fun illuminationOnly(sensorKey: String,timestamp: Long) =
        key == sensorKey && timestamp > 0L && timestamp == cleanPairNs

    @Synchronized fun observe(sensorKey: String, o: BnAutoObservation, readoutNs: Long,
                              hal: RawFlickerFrequency): RawFlickerConstraint {
        if (key != sensorKey) { reset(); key = sensorKey }
        val t = o.timestampNs
        val a = prior
        if (a != null && t <= a.timestampNs) return current()
        if (a == null || t-a.timestampNs > 250_000_000L || t-lastHit > 600_000_000L && count > 0) {
            count = 0
            fits.forEach { it.clear() }
        }
        val hit = if (a == null) RawFlickerFrequency.NONE else bands(a,o,readoutNs)
        prior = o
        skew = readoutNs
        if (hal != RawFlickerFrequency.NONE && (hal != lastHal || lock == RawFlickerFrequency.NONE)) {
            lock = hal
            confirmedAt = 0L
            lastEvidence = t
        }
        lastHal = hal
        if (hal == lock && hal != RawFlickerFrequency.NONE) lastEvidence = t
        if (hit != RawFlickerFrequency.NONE) {
            count = if (candidate == hit && t-lastHit <= 250_000_000L) count+1 else 1
            candidate = hit
            lastHit = t
            if (count >= (if (hal != RawFlickerFrequency.NONE && hal != hit) 7 else 4)) {
                lock = hit
                lastEvidence = t
                confirmedAt = t
            }
        }
        // An aligned exposure can itself erase the evidence. Bridge HAL
        // gaps without carrying a stale lock into another sensor session.
        val stillAligned = lock != RawFlickerFrequency.NONE &&
            RawFlickerConstraint(lock).isExposureAligned(o.exposureNs) && !o.focusChanging &&
            a != null && t-a.timestampNs <= 250_000_000L
        if (t-lastEvidence > 3_000_000_000L && !stillAligned) {
            lock = hal
            confirmedAt = 0L
        }
        cleanPairNs = if (a != null && hit != RawFlickerFrequency.NONE && hit == lock &&
            cleanPair(a,o)) t else 0L
        return current()
    }

    private fun current() = RawFlickerConstraint(lock, when {
        lock == RawFlickerFrequency.NONE -> "AUTO_UNRESOLVED"
        confirmedAt > 0L -> "AUTO_RAW_ROW_PHASE"
        lastHal == lock -> "AUTO_STABLE_CAMERA2"
        else -> "AUTO_HELD_CAMERA2"
    }, lock != lastHal)
}
