package com.bncam.core.capture

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded 64x48 CFA-cell sample, before demosaic, AWB and all rendering. */
object BnAutoRawMeter {
    // Only scratch buffers can be shared. Motion anchors retain observation arrays.
    private class Work {
        val luma = DoubleArray(3072)
        val maxima = DoubleArray(3072)
        val hist = IntArray(4096)
        val peakHist = IntArray(4096)
        val bright = BooleanArray(3072)
        val queue = IntArray(3072)
        val diffuse = DoubleArray(3072)
        val peaks = DoubleArray(3072)
        val regional = DoubleArray(3072)
    }
    private val scratch = ThreadLocal.withInitial { Work() }
    fun sample(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        packedRaw10: Boolean, blackLevels: DoubleArray, whiteLevel: Double,
        timestampNs: Long, exposureNs: Long, iso: Int,
        noiseSlope: Double? = null, noiseOffset: Double? = null,
        motion: RawMotionMeasurement? = null,
        intent: MeteringIntent? = null, cfa: Int = 0, zoom: Float = 1f,
        activeLeft: Int = 0, activeTop: Int = 0, activeRight: Int = width, activeBottom: Int = height, bufferOffset: Int = 0
    ): BnAutoObservation? {
        if (width < 8 || height < 8 || rowStride <= 0 || bufferOffset < 0 || blackLevels.size != 4 ||
            !whiteLevel.isFinite() || blackLevels.any { !it.isFinite() || it < 0 || it >= whiteLevel }) return null
        if (activeLeft < 0 || activeTop < 0 || activeRight > width || activeBottom > height ||
            activeRight-activeLeft < 8 || activeBottom-activeTop < 8 || !zoom.isFinite() || zoom < 1f) return null
        // Centre of each equal-area stratum, aligned to the Bayer phase with room for gradients.
        fun axis(n: Int, start: Int, end: Int) = IntArray(n) { k ->
            val t = .5 + ((k+.5)/n-.5)/zoom
            ((start+(end-start)*t).toInt() and -2).coerceIn((start+3) and -2,(end-4) and -2)
        }
        val xs = axis(64,activeLeft,activeRight)
        val ys = axis(48,activeTop,activeBottom)
        val work = scratch.get()!!
        val spatial = if (intent != null) work.luma else null
        val maxima = work.maxima
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val hist = work.hist.apply { fill(0) }
        val highlightHist = work.peakHist.apply { fill(0) }
        val clipped = IntArray(4)
        var brightCells = 0
        var cells = 0
        val signals = DoubleArray(64 * 48)
        val gradientsX = DoubleArray(signals.size)
        val gradientsY = DoubleArray(signals.size)
        val channelSignals = Array(4) { DoubleArray(signals.size) }
        fun read(x: Int, y: Int): Int {
            val offset = bufferOffset + y.toLong() * rowStride + if (packedRaw10) (x / 4L) * 5 else x.toLong() * pixelStride.coerceAtLeast(2)
            if (offset < 0 || offset + (if (packedRaw10) 4 else 1) >= view.limit()) return -1
            val at = offset.toInt()
            return if (packedRaw10) {
                ((view.get(at + (x and 3)).toInt() and 255) shl 2) or
                    ((view.get(at + 4).toInt() ushr ((x and 3) * 2)) and 3)
            } else view.getShort(at).toInt() and 65535
        }
        fun cellMean(x: Int, y: Int): Double {
            var mean = 0.0
            for (i in 0..3) {
                val code = read(x + i % 2, y + i / 2)
                if (code < 0) return Double.NaN
                mean += ((code - blackLevels[i]) / (whiteLevel - blackLevels[i])).coerceIn(0.0, 1.0) / 4
            }
            return mean
        }
        for (gy in 0 until 48) for (gx in 0 until 64) {
            val x = xs[gx]
            val y = ys[gy]
            var mean = 0.0
            var maximum = 0.0
            for (i in 0..3) {
                val code = read(x + (i and 1), y + (i shr 1))
                if (code < 0) return null
                val signal = ((code - blackLevels[i]) / (whiteLevel - blackLevels[i])).coerceIn(0.0, 1.0)
                channelSignals[i][cells] = signal
                if (signal >= 0.98) clipped[i]++
                mean += signal / 4
                maximum = maxOf(maximum, signal)
            }
            if (spatial != null) {
                // In Camera2 Bayer order the CFA enum is the red site, blue is diagonally opposite.
                spatial[cells] = if (cfa !in 0..3) mean else SpatialMetering.linearLuma(channelSignals,cells,cfa)
            }
            maxima[cells] = maximum
            hist[(mean * 4095).toInt()]++
            highlightHist[(maximum * 4095).toInt()]++
            signals[cells] = mean
            // Symmetric neighbors exclude the center sample: its noise must not correlate with
            // both the temporal difference and the gradient (which would mimic camera drift).
            gradientsX[cells] = (cellMean(x + 2, y) - cellMean(x - 2, y)) / 4
            gradientsY[cells] = (cellMean(x, y + 2) - cellMean(x, y - 2)) / 4
            if (maximum >= .80) brightCells++
            cells++
        }
        fun percentile(fraction: Double, histogram: IntArray = hist): Double {
            val target = ((cells - 1) * fraction).toInt()
            var count = 0
            for (i in histogram.indices) {
                count += histogram[i]
                if (count > target) return i / 4095.0
            }
            return 1.0
        }
        val broadBright = brightCells.toDouble()/cells
        // Brightness alone does not identify a lamp. Require a compact connected component,
        // strong contrast against the body of the scene and a small total spatial footprint.
        val noiseFloor = kotlin.math.sqrt(((noiseSlope ?: 0.0) * percentile(0.20) +
            (noiseOffset ?: 0.0)).coerceAtLeast(0.0))
        val brightThreshold = maxOf(percentile(0.50) * 8, percentile(0.80) * 4, noiseFloor * 6, 1.0 / 4095)
        val bright = work.bright
        for (i in 0 until cells) bright[i] = maxima[i] > brightThreshold
        val points = BooleanArray(cells)
        val queue = work.queue
        for (start in 0 until cells) {
            if (!bright[start]) continue
            var head = 0
            var size = 1
            queue[0] = start
            bright[start] = false
            var minX = 63; var maxX = 0; var minY = 47; var maxY = 0
            while (head < size) {
                val i = queue[head++]
                val x = i % 64; val y = i / 64
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0..63 || ny !in 0..47) continue
                    val next = ny * 64 + nx
                    if (bright[next]) { bright[next] = false; queue[size++] = next }
                }
            }
            if (size <= cells * 0.03 &&
                (maxX - minX + 1) * (maxY - minY + 1) <= cells * 0.06) {
                for (i in 0 until size) points[queue[i]] = true
            }
        }
        if (points.count { it } > cells * 0.05) points.fill(false)
        // Keep quantiles exact. A single primitive pass partitions the
        // diffuse samples, without per-cell boxing and 12 list rescans.
        val diffuse = work.diffuse
        val peaks = work.peaks
        val regional = work.regional
        val counts = IntArray(12)
        var count = 0
        for (i in 0 until cells) {
            if (points[i]) continue
            diffuse[count] = signals[i]
            peaks[count++] = maxOf(maxOf(channelSignals[0][i],channelSignals[1][i]),
                maxOf(channelSignals[2][i],channelSignals[3][i]))
            val region = (i / 1024)*4 + (i % 64)/16
            regional[region*256 + counts[region]++] = signals[i]
        }
        diffuse.sort(0,count)
        peaks.sort(0,count)
        val diffuse50 = if (count==0) Double.NaN else diffuse[(count-1)/2]
        val diffuse80 = if (count==0) Double.NaN else diffuse[((count-1)*.80).toInt()]
        val diffuse98 = if (count==0) Double.NaN else peaks[((count-1)*.98).toInt()]
        val medians = DoubleArray(12) { region ->
            val start = region*256
            val n = counts[region]
            regional.sort(start,start+n)
            if (n==0) Double.NaN else regional[start+(n-1)/2]
        }
        var shadows = 0
        while (shadows<count && diffuse[shadows]<diffuse80/8) shadows++
        // Keep exact per-channel clipping and the point-source mask above.
        // Reuse scratch for corroborated highlight evidence in the spatial pass.
        if (spatial != null && cfa in 0..3) for (i in 0 until cells) {
            maxima[i] = SpatialMetering.corroboratedPeak(channelSignals,i,cfa)
        }
        return BnAutoObservation(timestampNs, exposureNs, iso, percentile(0.20), percentile(0.80),
            percentile(0.98), clipped.map { it.toDouble() / cells }, cells, broadBright,
            noiseSlope, noiseOffset, motion?.cameraExposureCeilingNs, motion?.sceneExposureCeilingNs,
            if (motion?.ready == true) minOf(motion.cameraConfidence, motion.sceneConfidence) else 0f,
            cameraMotionConfidence = motion?.cameraConfidence ?: 0f,
            subjectMotionConfidence = motion?.sceneConfidence ?: 0f,
            sensorLumaSamples = signals, sensorGradientX = gradientsX, sensorGradientY = gradientsY,
            channelP98Maximum = percentile(0.98, highlightHist),
            quantizationVariance = blackLevels.map { 1.0 / (12 * (whiteLevel - it) * (whiteLevel - it)) }.average(),
            diffuseP50 = diffuse50, diffuseP80 = diffuse80,
            diffuseP98Maximum = diffuse98, regionMedians = medians,
            pointSourceFraction = points.count { it }.toDouble() / cells,
            shadowFraction = shadows.toDouble() / count.coerceAtLeast(1),
            channelSamples = channelSignals, pointSourceMask = points,
            cfa = cfa, meteringIntent = intent, spatial = if (intent != null && spatial != null)
                SpatialMetering.evaluate(intent, spatial, maxima, points, noiseFloor) else null)
    }
}
