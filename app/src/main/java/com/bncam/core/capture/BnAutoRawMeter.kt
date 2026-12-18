package com.bncam.core.capture

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded 64x48 CFA-cell sample, before demosaic, AWB and all rendering. */
object BnAutoRawMeter {
    fun sample(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        packedRaw10: Boolean, blackLevels: DoubleArray, whiteLevel: Double,
        timestampNs: Long, exposureNs: Long, iso: Int,
        noiseSlope: Double? = null, noiseOffset: Double? = null,
        motion: RawMotionMeasurement? = null
    ): BnAutoObservation? {
        if (width < 8 || height < 8 || rowStride <= 0 || blackLevels.size != 4 ||
            !whiteLevel.isFinite() || blackLevels.any { !it.isFinite() || it < 0 || it >= whiteLevel }) return null
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val hist = IntArray(4096)
        val highlightHist = IntArray(4096)
        val clipped = IntArray(4)
        val regionCount = IntArray(12)
        val regionBright = IntArray(12)
        var cells = 0
        val signals = DoubleArray(64 * 48)
        val gradientsX = DoubleArray(signals.size)
        val gradientsY = DoubleArray(signals.size)
        val channelSignals = Array(4) { DoubleArray(signals.size) }
        fun read(x: Int, y: Int): Int {
            val offset = y.toLong() * rowStride + if (packedRaw10) (x / 4L) * 5 else x.toLong() * pixelStride.coerceAtLeast(2)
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
            val x = 2 + (gx * ((width - 4) / 2) / 64) * 2
            val y = 2 + (gy * ((height - 4) / 2) / 48) * 2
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
            hist[(mean * 4095).toInt()]++
            highlightHist[(maximum * 4095).toInt()]++
            signals[cells] = mean
            // Symmetric neighbors exclude the center sample: its noise must not correlate with
            // both the temporal difference and the gradient (which would mimic camera drift).
            gradientsX[cells] = (cellMean(x + 2, y) - cellMean(x - 2, y)) / 4
            gradientsY[cells] = (cellMean(x, y + 2) - cellMean(x, y - 2)) / 4
            val region = (gy / 16) * 4 + gx / 16
            regionCount[region]++
            if (maximum >= 0.80) regionBright[region]++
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
        // Isolated point sources occupy few cells/regions; a broad bright wall/window does not.
        val broadBright = regionBright.indices.count { regionBright[it] >= regionCount[it] / 8.0 } / 12.0
        // Brightness alone does not identify a lamp. Require a compact connected component,
        // strong contrast against the body of the scene and a small total spatial footprint.
        val noiseFloor = kotlin.math.sqrt(((noiseSlope ?: 0.0) * percentile(0.50) +
            (noiseOffset ?: 0.0)).coerceAtLeast(0.0))
        val brightThreshold = maxOf(percentile(0.50) * 8, percentile(0.80) * 4, noiseFloor * 6, 1.0 / 4095)
        val bright = BooleanArray(cells) { i -> channelSignals.maxOf { it[i] } > brightThreshold }
        val visited = BooleanArray(cells)
        val points = BooleanArray(cells)
        for (start in 0 until cells) {
            if (!bright[start] || visited[start]) continue
            val component = ArrayList<Int>()
            val queue = java.util.ArrayDeque<Int>()
            queue.add(start); visited[start] = true
            var minX = 63; var maxX = 0; var minY = 47; var maxY = 0
            while (queue.isNotEmpty()) {
                val i = queue.removeFirst(); component.add(i)
                val x = i % 64; val y = i / 64
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0..63 || ny !in 0..47) continue
                    val next = ny * 64 + nx
                    if (bright[next] && !visited[next]) { visited[next] = true; queue.add(next) }
                }
            }
            if (component.size <= cells * 0.03 &&
                (maxX - minX + 1) * (maxY - minY + 1) <= cells * 0.06) {
                component.forEach { points[it] = true }
            }
        }
        if (points.count { it } > cells * 0.05) points.fill(false)
        // Keep quantiles exact. A single primitive pass partitions the
        // diffuse samples, without per-cell boxing and 12 list rescans.
        val diffuse = DoubleArray(cells)
        val peaks = DoubleArray(cells)
        val regional = DoubleArray(3072)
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
            channelSamples = channelSignals, pointSourceMask = points)
    }
}
