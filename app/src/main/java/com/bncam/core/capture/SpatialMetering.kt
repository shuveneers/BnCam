package com.bncam.core.capture

import kotlin.math.*

/** Coordinates refer to the visible, unrotated stream. Camera2 and RAW each apply their crop once. */
data class MeteringIntent(
    val mode: MeteringMode,
    val target: NormalizedPoint? = null,
    val generation: Long = 0,
    val owner: Int = 0,
    val minEpoch: Long = 0,
    val acquiredNs: Long = 0,
    val tracked: Boolean = false,
    val face: Boolean = false,
    val zoom: Float = 1f,
    val changedNs: Long = acquiredNs
) {
    fun accepts(session: Int, epoch: Long) = owner == session && epoch >= minEpoch
    fun allowsSensorUpdate(session: Int, epoch: Long, aeLocked: Boolean, manual: Boolean) =
        accepts(session,epoch) && !aeLocked && !manual

    val touchSlope get() = .32
    val limit get() = when (mode) {
        MeteringMode.FRAME_AVERAGE -> .50
        MeteringMode.SPOT -> .70
        else -> .60
    }
}

data class SpatialReading(
    val intent: MeteringIntent, val samples: Int, val global: Double, val context: Double, val center: Double,
    val spot: Double, val local: Double, val nearClip: Double, val clipped: Double, val shadows: Double,
    val baselineEv: Double, val suggestionEv: Double, val confidence: Double,
    val highlightSafety: Double, val shadowSafety: Double, val additionalClip: Double,
    val correctionEv: Double, val subject: Double, val weightedHighlights: Double,
    val centerMix: Double, val peripheralHighlights: Double, val bodyConfidence: Double
) {
    val totalEv get() = baselineEv + correctionEv
    fun summary(contextEv: Double, actualEv: Double) = buildString {
        append("SPATIAL_METERING grid=64x48 samples=$samples generation=${intent.generation} mode=${intent.mode}")
        append(" subject=$subject weightedHighlights=$weightedHighlights zoom=${intent.zoom} tap=${intent.target}")
        append(" globalMean=$global environment=$context centerMix=$centerMix peripheralHighlights=$peripheralHighlights center=$center spot=$spot localMeasuredLuma=$local contextualMeasuredLuma=$context")
        append(" nearClip=$nearClip clipped=$clipped shadows=$shadows contextualSceneExposureEV=$contextEv")
        append(" baselineExposureEV=${contextEv+baselineEv} localExposureSuggestionEV=$suggestionEv")
        append(" localInfluence=${intent.touchSlope} measurementConfidence=$confidence")
        append(" highlightSafetyFactor=$highlightSafety shadowSafetyFactor=$shadowSafety predictedAdditionalClipping=$additionalClip")
        append(" rawTouchCorrectionEV=${suggestionEv*intent.touchSlope} boundedTouchCorrectionEV=$correctionEv")
        // Residual includes convergence and sensor limits. It is not proof of HAL influence.
        append(" realizedTouchCorrectionEV=${actualEv-contextEv-baselineEv} realization=residual")
        append(" correctionLimitingReason=" + when {
            intent.target == null -> "base"
            confidence < .5 -> "unreliable"
            abs(suggestionEv) < .15 -> "balanced"
            highlightSafety < .85 -> "highlights"
            shadowSafety < .85 -> "shadows"
            else -> "mode_bound"
        })
    }
}

/** Equal-area CFA cells or Y-plane samples. No display histogram or rendered RGB enters AE. */
object SpatialMetering {
    const val WIDTH = 64
    const val HEIGHT = 48
    const val SPOT = .158f
    // Camera Y is a processed brightness proxy. Decode only once, before creative rendering.
    fun yPlane(buffer: java.nio.ByteBuffer, width: Int, height: Int, stride: Int, step: Int,
        full: Boolean, srgb: Boolean, intent: MeteringIntent): SpatialReading? {
        if (width < WIDTH || height < HEIGHT || stride <= 0 || step <= 0) return null
        val samples = scratch.get()!!.luma
        for (i in samples.indices) {
            val x = ((i%WIDTH+.5)*width/WIDTH).toInt()
            val y = ((i/WIDTH+.5)*height/HEIGHT).toInt()
            val index = buffer.position() + y*stride+x*step
            if (index !in 0 until buffer.limit()) return null
            val code = buffer.get(index).toInt() and 255
            val v = if (full) code/255.0 else ((code-16)/219.0).coerceIn(0.0,1.0)
            samples[i] = if (srgb) {
                if (v <= .04045) v/12.92 else ((v+.055)/1.055).pow(2.4)
            } else if (v < .081) v/4.5 else ((v+.099)/1.099).pow(1/.45)
        }
        return evaluate(intent,samples)
    }

    // Estimate the gap in the *unbiased projection*, never accumulate residuals
    // from a previous request. Fade out below usable indoor light and as the
    // natural curve already supplies sufficiently bright diffuse midtones.
    internal fun adaptiveEv(radiance: Double, confidence: Double): Double {
        val nominal = sqrt(radiance*1e9).coerceIn(.015,.65)
        val visibility = ((nominal-.018)/.045).coerceIn(0.0,1.0)
        val gap = log2(.16/nominal).coerceAtLeast(0.0)
        return (.52*gap).coerceAtMost(1.5)*visibility*visibility*(3-2*visibility)*confidence
    }

    private val middle = NormalizedPoint(.5f, .5f)
    internal fun smooth(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t*t*(3-2*t)
    }

    // Equal-area grid in visible coordinates. Zoom and binning change sample positions,
    // never these normalized kernels. A tap only invalidates the local kernel.
    private fun kernel(point: NormalizedPoint, gaussian: Boolean): DoubleArray {
        fun axis(n: Int, p: Float): DoubleArray {
            val size = n * SPOT.toDouble()
            val start = (p*n - size/2).coerceIn(0.0, n-size)
            return DoubleArray(n) { i ->
                if (gaussian) exp(-.5 * ((i+.5-p*n)/(n*.18)).pow(2))
                else (min(i+1.0, start+size)-max(i.toDouble(), start)).coerceAtLeast(0.0)
            }
        }
        val x = axis(WIDTH, point.x)
        val y = axis(HEIGHT, point.y)
        val norm = x.sum()*y.sum()
        return DoubleArray(WIDTH*HEIGHT) { x[it%WIDTH]*y[it/WIDTH]/norm }
    }
    private val centerWeights = kernel(middle,true)
    private val spotWeights = kernel(middle,false)
    private const val UNIFORM = 1.0/(WIDTH*HEIGHT)

    // Keep occupancy independent of signal quality. A clipped patch still counts for
    // protection even when it carries almost no information about diffuse radiance.
    private class Distribution {
        private val weights = DoubleArray(256)
        private val moments = DoubleArray(256)
        var mass = 0.0
        var sum = 0.0
        var trust = 0.0
        var highlights = 0.0
        fun reset() {
            weights.fill(0.0)
            moments.fill(0.0)
            mass = 0.0
            sum = 0.0
            trust = 0.0
            highlights = 0.0
        }
        fun add(w: Double, y: Double, ev: Double, bin: Int, quality: Double, high: Double) {
            if (w == 0.0) return
            val reliable = w*(.04 + .96*quality)
            weights[bin] += reliable
            moments[bin] += reliable*ev
            sum += w*y
            mass += w
            trust += w*quality
            highlights += w*high
        }
        val mean get() = sum/max(1e-9,mass)
        val confidence get() = trust/max(1e-9,mass)*smooth(mass/.75)
        // Estimate confidence *within* usable midtones. Otherwise each clipped
        // display pixel would suppress the indoor target before protection runs.
        val bodyConfidence get() = trust/max(.60,mass-.95*highlights)
        fun robust(reference: Double? = null): Double {
            val total = .04*mass + .96*trust
            if (total <= 0) return reference ?: 1.0/65536
            // Use an integrated central interval as a pilot, then reweight ALL bins.
            // A narrow bright tail loses influence with distance in stops. For Auto
            // the room supplies the pilot for the bright side of the central kernel.
            var cdf = 0.0
            var middle = 0.0
            for (i in weights.indices) {
                val w = weights[i]
                if (w <= 0) continue
                val included = min(cdf+w,.70*total)-max(cdf,.30*total)
                if (included>0) middle += moments[i]*(included/w)
                cdf += w
            }
            val pilot = middle/(.40*total)
            val upper = if (reference == null) pilot else min(pilot,log2(reference))
            var sumEv = 0.0
            var weight = 0.0
            for (i in weights.indices) {
                val w = weights[i]
                if (w <= 0) continue
                val ev = moments[i]/w
                val distance = if (ev > upper) (ev-upper)/2.15 else (upper-ev)/3.0
                val d2 = distance*distance
                val influence = 1/(1+d2*d2)
                weight += w*influence
                sumEv += moments[i]*influence
            }
            return 2.0.pow(sumEv/weight)
        }
    }

    private class Scratch {
        val luma = DoubleArray(WIDTH*HEIGHT)
        val peaks = DoubleArray(WIDTH*HEIGHT)
        val frame = Distribution()
        val center = Distribution()
        val spot = Distribution()
        val tap = Distribution()
        var anchor = middle
        var localWeights = spotWeights
    }
    private val scratch = ThreadLocal.withInitial { Scratch() }

    // Max alone would classify one clipped red site (or both greens) as white.
    // Approximate a corroborated peak using the median of R, mean G and B.
    // Keep a small response to a single channel, full weight for neutral clipping.
    internal fun corroboratedPeak(ch: Array<DoubleArray>, i: Int, red: Int): Double {
        val r = ch[red][i]
        val b = ch[red xor 3][i]
        val g = .5 * (ch[red xor 1][i] + ch[red xor 2][i])
        val peak = max(r, max(g,b))
        val floor = min(r, min(g,b))
        val second = max(min(r,g), min(max(r,g),b))
        return .18 * peak + .64 * second + .18 * floor
    }

    /** Project the corroborated peak at the unprotected subject target. This retains protection
     * when a sky becomes unclipped, and releases it as soon as the evidence leaves the frame. */
    fun highlightEv(o: BnAutoObservation, reading: SpatialReading, ratio: Double): Double {
        val channels = o.channelSamples ?: return 0.0
        if (channels.size != 4 || channels.any { it.size != WIDTH*HEIGHT }) return 0.0
        val weights = if (reading.intent.mode == MeteringMode.SPOT) spotWeights else centerWeights
        val tap = reading.intent.target
        val work = scratch.get()!!
        val tapWeights = if (tap == null) null else if (work.anchor == tap) work.localWeights else kernel(tap,false)
        val mask = o.pointSourceMask?.takeIf { it.size == weights.size }
        var area = 0.0
        var overlap = 0.0
        var overrun = 0.0
        val red = o.cfa.takeIf { it in 0..3 } ?: 0
        for (i in weights.indices) {
            val peak = corroboratedPeak(channels, i, red)
            val projected = peak*ratio
            if (!projected.isFinite() || projected <= .74) continue
            val risk = smooth((projected-.74)/.26)
            area += risk
            val isolated = mask?.get(i) == true && reading.intent.mode == MeteringMode.AUTO_DEFAULT_AE
            val relevance = if (tapWeights == null) weights[i] else .75*weights[i] + .25*tapWeights[i]
            overlap += risk*relevance*if (isolated) .15 else 1.0
            overrun += risk*max(0.0,log2(projected/.88))
        }
        if (area <= 0) return 0.0
        val excess = overrun/area
        area *= UNIFORM
        // A single display at the edge should be allowed to clip. A compact
        // connected light source contributes to area but has little subject authority.
        val subjectArea = area+(overlap-area)*max(reading.centerMix, if (tap != null) .25 else 0.0)
        return protection(area,subjectArea,excess,reading.bodyConfidence)
    }

    private fun protection(area: Double, overlap: Double, excess: Double, trust: Double): Double {
        val peripheral = .14*smooth(area/.30)
        val subject = .48*smooth(overlap/.49)
        val shoulder = max(peripheral,subject)*tanh(excess/.42)
        // A sky can fill the upper half while the subject below is still
        // dark. Give recoverable bright detail room, but bound the cost to
        // the foreground until most of the sensor is genuinely at risk.
        val mixed = smooth((area-.21)/.25)
        val broad = smooth((area-.48)/.25)
        // Preserve the slope for a recoverable sky. A tanh starting at
        // zero can stall while the sky is still clipped, since a clipped
        // measurement is only a lower bound on the incident radiance.
        val knee = .72 + .28*trust + .24*smooth(overlap/.55)
        val limited = min(excess,knee) + .42*tanh(max(0.0,excess-knee)/.42)
        val balanced = shoulder + mixed*(limited-shoulder)
        return -(balanced + broad*(excess-balanced))
    }

    fun reweight(o: BnAutoObservation, intent: MeteringIntent): SpatialReading? {
        val channels = o.channelSamples ?: return null
        if (o.cfa !in 0..3 || channels.size != 4 || channels.any { it.size != WIDTH*HEIGHT }) return null
        val work = scratch.get()!!
        for (i in work.luma.indices) {
            work.luma[i] = linearLuma(channels,i,o.cfa)
            work.peaks[i] = corroboratedPeak(channels, i, o.cfa)
        }
        val floor = sqrt(((o.noiseSlope ?: 0.0)*o.p20 + (o.noiseOffset ?: 0.0)).coerceAtLeast(0.0))
        return evaluate(intent,work.luma,work.peaks,o.pointSourceMask,floor)
    }

    fun linearLuma(channels: Array<DoubleArray>, i: Int, red: Int) =
        .2126*channels[red][i] + .0722*channels[red xor 3][i] +
            .3576*(channels[red xor 1][i]+channels[red xor 2][i])

    fun evaluate(intent: MeteringIntent, luma: DoubleArray, peaks: DoubleArray = luma,
        isolated: BooleanArray? = null, noiseFloor: Double = .001): SpatialReading? {
        if (luma.size != WIDTH*HEIGHT || peaks.size != luma.size ||
            (isolated != null && isolated.size != luma.size) || !noiseFloor.isFinite()) return null
        val point = intent.target ?: middle
        if (point.x !in 0f..1f || point.y !in 0f..1f) return null
        val work = scratch.get()!!
        if (point != work.anchor) {
            work.anchor = point
            work.localWeights = if (point == middle) spotWeights else kernel(point,false)
        }
        val frame = work.frame.apply { reset() }
        val center = work.center.apply { reset() }
        val baseSpot = work.spot.apply { reset() }
        val local = work.tap.apply { reset() }
        var n = 0
        var clip = 0.0
        var dark = 0.0
        var peripheral = 0.0
        for (i in luma.indices) {
            val y = luma[i]
            val peak = peaks[i]
            if (y !in 0.0..1.0 || peak !in 0.0..1.0) continue
            n++
            val high = smooth((peak-.78)/.22)
            val black = smooth(y/max(.009, 4*noiseFloor))
            val quality = black*(1-.95*high)*if (isolated?.get(i)==true) .15 else 1.0
            peripheral += high*max(0.0, UNIFORM-centerWeights[i])
            clip += smooth((peak-.965)/.035)
            dark += 1-smooth(y/.055)
            val ev = log2(max(1.0/65536,y))
            val bin = ((ev+16)*16).toInt().coerceIn(0,255)
            frame.add(UNIFORM,y,ev,bin,quality,high)
            center.add(centerWeights[i],y,ev,bin,quality,high)
            // An explicitly selected spot may itself be the light source.
            baseSpot.add(spotWeights[i],y,ev,bin,.75+.25*quality,high)
            local.add(work.localWeights[i],y,ev,bin,quality,high)
        }
        if (n < luma.size*3/4 || frame.sum <= 0 || clip >= n*.999) return null
        val global = frame.mean
        val context = frame.robust()
        val near = frame.highlights/frame.mass
        clip /= n
        dark /= n
        val region = if (intent.mode == MeteringMode.SPOT) baseSpot else center
        val localBody = region.robust(if (intent.mode == MeteringMode.AUTO_DEFAULT_AE) context else null)
        val separation = log2(context/localBody)
        val mix = when (intent.mode) {
            MeteringMode.FRAME_AVERAGE -> 0.0
            MeteringMode.AUTO_DEFAULT_AE -> .32+(.34+.11*smooth(abs(separation)/1.6))*center.confidence
            MeteringMode.CENTER_WEIGHTED -> .88
            MeteringMode.SPOT -> .96
        }
        val subject = context*2.0.pow(-mix*separation)
        val weighted = near+(region.highlights/max(1e-9,region.mass)-near)*mix
        // The target responds to scene radiance with a square-root curve. Anchor taps to
        // the simultaneous untapped estimate, independent of all previously submitted taps.
        val baseline = 1.6*tanh(.5*mix*separation/1.6)
        val suggestion = if (intent.mode == MeteringMode.SPOT && point == middle) 0.0
            else log2(subject/local.robust())
        val limit = intent.limit
        // A saturated tap still gives a direction when the surrounding scene is
        // well exposed. An isolated lamp in a dark room has very little authority.
        val confidence = max(local.confidence,
            .68*smooth((context-.035)/.06)*smooth(local.highlights/.85))
        val delta = if (intent.target == null) 0.0 else
            limit*tanh(suggestion*intent.touchSlope/limit)*confidence
        val gain = 2.0.pow(max(0.0, baseline+delta))
        var predicted = 0.0
        if (gain > 1) for (peak in peaks) if (peak in 0.0..1.0) {
            predicted += smooth((peak*gain-.94)/.06)-smooth((peak-.94)/.06)
        }
        predicted /= n
        val highlight = 1-.72*smooth((near+.8*predicted)/.36)
        val shadow = 1-.55*smooth(dark/.85)
        val correction = delta * if (delta > 0) highlight else shadow
        return SpatialReading(intent,n,global,context,center.mean,local.mean,local.mean,near,clip,dark,
            baseline,suggestion,confidence,if (delta>0) highlight else 1.0,
            if (delta<0) shadow else 1.0,predicted,correction,subject,weighted,mix,peripheral,frame.bodyConfidence.coerceIn(0.0,1.0))
    }
}
