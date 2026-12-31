package com.bncam.ui.screens.capture

import com.bncam.core.quality.RawColorHistory
import kotlin.math.abs

/**
 * Display-only timeline. Image delivery can lead the Camera2 callback by more than
 * the pairing grace period, especially at startup. Choose a real, complete pair
 * from this stream without waiting for another buffer. Never use a future result,
 * write back to the shutter history or mix gains and matrices from different frames.
 */
internal class RawPreviewColorWindow {
    private class Sample(val time: Long, val gains: FloatArray, val matrix: FloatArray) {
        fun agrees(other: Sample): Boolean {
            val green = gains[1] + gains[2]
            val previousGreen = other.gains[1] + other.gains[2]
            fun matches(i: Int) =
                abs((gains[i] * previousGreen) / (other.gains[i] * green) - 1f) <= 0.04f
            return matches(0) && matches(3) &&
                matrix.indices.all { abs(matrix[it] - other.matrix[it]) <= 0.08f }
        }
    }

    private var route: RawColorHistory.Frame? = null
    private var source: ViewfinderEffectiveSource? = null
    private val timeline = java.util.TreeMap<Long, Sample?>()
    private var pending: Sample? = null
    private var confirmations = 0
    private var firstPublishedNs = 0L
    private var lastPublishedNs = 0L
    private var startupTrace = ""
    private var traceCount = 0

    @Synchronized fun clear() {
        route = null
        source = null
        timeline.clear()
        firstPublishedNs = 0L
        lastPublishedNs = 0L
        startupTrace = ""
        traceCount = 0
        pending = null
        confirmations = 0
    }

    @Synchronized fun record(frame: RawColorHistory.Frame, stream: ViewfinderEffectiveSource,
                             gains: FloatArray?, matrix: FloatArray?, trusted: Boolean) {
        val time = frame.timestamp
        if (time <= 0L || frame.sensor.isBlank() || stream == ViewfinderEffectiveSource.YUV) return
        val first = route
        if (first != null && first.generation > frame.generation) return
        if (first == null || first.generation != frame.generation ||
            first.sensor != frame.sensor || stream != source) {
            clear()
            route = frame
            source = stream
        }
        val last = timeline.lastEntry()
        if (last != null && time <= last.key) return
        val previous = last?.value?.takeIf { time - it.time <= MAX_AGE_NS }
        val current = if (frame.flash || !RawColorHistory.validGains(gains) ||
            !RawColorHistory.validMatrix(matrix)) null
            else Sample(time, gains!!.copyOf(), matrix!!.copyOf())

        // An abrupt change during sensor startup needs consecutive supporting
        // results. Track *observations*, not the number of images using a pair.
        val settling = time - checkNotNull(route).timestamp < STARTUP_NS || !trusted
        val chosen = if (current != null && previous != null && settling && !current.agrees(previous)) {
            val candidate = pending
            confirmations = if (candidate != null && candidate.agrees(current)) confirmations + 1 else 1
            pending = current
            if (confirmations < 3) previous else current
        } else current
        if (chosen === current) {
            pending = null
            confirmations = 0
        }
        // Null is a barrier. Never look through a flash or a partial pair.
        timeline[time] = chosen
        while (timeline.size > 24) timeline.pollFirstEntry()
    }

    @Synchronized fun select(frame: RawColorHistory.Frame, stream: ViewfinderEffectiveSource,
                             observed: Boolean, camera: RawColorHistory.Decision): RawColorHistory.Decision {
        if (frame.flash || frame.generation != route?.generation || frame.sensor != route?.sensor ||
            stream != source) return camera
        val entry = timeline.floorEntry(frame.timestamp) ?: return camera
        // Keep the existing rules for incomplete metadata and out-of-order exact callbacks.
        if (observed && (entry.key != frame.timestamp || !camera.paired || !camera.exactMatrix ||
                !camera.exactGains)) return camera
        val sample = entry.value ?: return camera
        if (frame.timestamp - sample.time !in 0L..MAX_AGE_NS || (observed && sample.time == frame.timestamp)) return camera
        return RawColorHistory.Decision(
            if (sample.time == entry.key) RECENT else SETTLING,
            sample.time, sample.gains.copyOf(), sample.matrix.copyOf(), false, false
        )
    }

    // Debug only. Keep the start of the actual rendered stream until a later
    // shutter snapshot. Use sensor time so pauses do not change playback order.
    @Synchronized fun startup(frame: RawColorHistory.Frame, stream: ViewfinderEffectiveSource,
                              owner: String, colorNs: Long, gains: FloatArray): String? {
        if (route?.sensor != frame.sensor || route?.generation != frame.generation ||
            stream != source || frame.timestamp <= 0L) return null
        if (firstPublishedNs == 0L) firstPublishedNs = frame.timestamp
        val dt = frame.timestamp - firstPublishedNs
        if (dt in 0L..STARTUP_NS && frame.timestamp > lastPublishedNs && traceCount < 96) {
            val age = if (colorNs > 0) (frame.timestamp - colorNs) / 1_000_000L else -1L
            val green = (gains[1] + gains[2]) * 0.5f
            val red = (1000f * gains[0] / green).toInt()
            val blue = (1000f * gains[3] / green).toInt()
            val kind = when (owner) {
                "CAMERA2_EXACT" -> "E"
                "CAMERA2_RECENT" -> "R"
                RECENT -> "D"
                SETTLING -> "H"
                "DISPLAY_CONFIG" -> "C"
                "LIVE_MANUAL" -> "M"
                "EXPLICIT_CALIBRATION" -> "P"
                else -> "?"
            }
            startupTrace += "${dt / 1_000_000L},$kind,$age,$red,$blue|"
            lastPublishedNs = frame.timestamp
            traceCount++
        }
        return startupTrace
    }

    companion object {
        const val RECENT = "DISPLAY_RECENT_PAIR"
        const val SETTLING = "DISPLAY_SETTLING_PAIR"
        private const val MAX_AGE_NS = 250_000_000L
        private const val STARTUP_NS = 2_500_000_000L
    }
}
