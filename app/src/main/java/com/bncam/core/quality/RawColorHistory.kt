package com.bncam.core.quality

import kotlin.math.abs

/**
 * Only raw Camera2 observations enter this cache. Neither developed gains nor an
 * asynchronously completed observer can replace a sensor result. A shutter snapshot
 * freezes the bounded history before work is handed to the processing queue.
 */
class RawColorHistory {
    data class Frame(
        val sensor: String, val generation: Int, val timestamp: Long,
        val iso: Int, val exposureNs: Long, val flash: Boolean = false
    ) {
        fun compatible(previous: Frame): Boolean {
            if (sensor.isBlank() || previous.sensor != sensor || generation != previous.generation ||
                flash || previous.flash || timestamp <= 0 || previous.timestamp <= 0 ||
                timestamp - previous.timestamp !in 0L..250_000_000L ||
                iso <= 0 || previous.iso <= 0 || exposureNs <= 0 || previous.exposureNs <= 0) return false
            val sensitivity = iso.toDouble() / previous.iso
            val duration = exposureNs.toDouble() / previous.exposureNs
            return sensitivity in 0.8..1.25 && duration in 0.8..1.25 &&
                sensitivity * duration in 0.8..1.25
        }
    }

    class Pair(val frame: Frame, gains: FloatArray, matrix: FloatArray) {
        private val wb = gains.copyOf()
        private val ccm = matrix.copyOf()
        fun gains() = wb.copyOf()
        fun matrix() = ccm.copyOf()
        fun consistent(current: FloatArray?) = current == null ||
            wb.indices.all { abs(current[it] / wb[it] - 1f) <= 0.04f }
    }

    data class Preview(
        val frame: Frame, val profile: String, val owner: String, val previous: String,
        val gains: FloatArray, val whitePoint: Float, val revision: Long, val colorTimestamp: Long, val midProbe: Float,
        val sceneFallback: FloatArray? = null,
        val startupTrace: String? = null
    )
    data class Snapshot(val generation: Int, val pairs: List<Pair>, val preview: Preview?, val selectedTimestamp: Long? = null) {
        fun forAnchor(generation: Int, timestamp: Long) =
            takeIf { generation == this.generation && timestamp > 0L }?.copy(selectedTimestamp = timestamp)
    }

    data class Decision(val owner: String, val timestamp: Long, val gains: FloatArray?,
                        val matrix: FloatArray?, val exactGains: Boolean, val exactMatrix: Boolean) {
        val paired get() = owner == "CAMERA2_EXACT" || owner == "CAMERA2_RECENT"
    }

    companion object {
        fun validGains(g: FloatArray?) = g != null && g.size == 4 &&
            g.all { it.isFinite() && it in 0.25f..6f } && g[1] / g[2] in 0.5f..2f
        fun validMatrix(m: FloatArray?) = m != null && m.size == 9 &&
            RawColorTransformEngine.validateExactFrameCamera2ColorTransform(m).valid

        fun resolve(frame: Frame, gains: FloatArray?, matrix: FloatArray?, history: Collection<Pair>): Decision {
            val g = gains?.takeIf(::validGains)
            val m = matrix?.takeIf(::validMatrix)
            if (g != null && m != null && frame.timestamp > 0L && frame.sensor.isNotBlank())
                return Decision("CAMERA2_EXACT", frame.timestamp, g, m, true, true)
            // Never search through a lighting transition for an older, better looking match.
            var last: Pair? = null
            for (p in history) {
                if (p.frame.sensor == frame.sensor && p.frame.generation == frame.generation &&
                    p.frame.timestamp <= frame.timestamp && (last == null || p.frame.timestamp > last.frame.timestamp))
                    last = p
            }
            if (last != null && frame.compatible(last.frame) && last.consistent(g))
                return Decision("CAMERA2_RECENT", last.frame.timestamp, last.gains(), last.matrix(), g != null, m != null)
            return Decision(if (g != null) "CAMERA2_GAINS" else "SCENE_FALLBACK",
                if (g != null) frame.timestamp else 0L, g, null, g != null, false)
        }
    }

    private val pairs = java.util.TreeMap<Long, Pair>()
    private var lastPreview: Preview? = null
    private var route: Frame? = null

    @Synchronized fun observe(frame: Frame, gains: FloatArray?, matrix: FloatArray?, trusted: Boolean) {
        if (frame.timestamp <= 0 || frame.sensor.isBlank()) return
        val old = route
        if (old != null && old.generation > frame.generation) return
        if (old?.generation != frame.generation || old.sensor != frame.sensor) {
            pairs.clear()
            lastPreview = null
            route = frame
        }
        if (!trusted || frame.flash || !validGains(gains) || !validMatrix(matrix)) return
        pairs[frame.timestamp] = Pair(frame, gains!!, matrix!!)
        while (pairs.size > 24) pairs.pollFirstEntry()
    }

    fun recent(frame: Frame, gains: FloatArray?, matrix: FloatArray?): Decision {
        val last = synchronized(this) { pairs.floorEntry(frame.timestamp)?.value }
        return resolve(frame, gains, matrix, listOfNotNull(last))
    }

    // Display only. The render configuration belongs to this sensor/route and has already
    // passed native validation. Never promote its developed pair to a Camera2 observation.
    internal fun forDisplay(camera: Decision, configuredGains: FloatArray, configuredMatrix: FloatArray,
                            staticMatrix: FloatArray?, manualMatrix: FloatArray?, hasObservation: Boolean): Decision {
        if (camera.paired) return camera
        val matrix = camera.matrix ?: staticMatrix ?: manualMatrix
        if (hasObservation && matrix != null) return camera.copy(matrix = matrix)
        return Decision("DISPLAY_CONFIG", 0L, configuredGains, configuredMatrix, false, false)
    }

    // A previous unanchored estimate is only a display approximation until the current
    // GPU grid completes. The next observer always receives the original unit prior.
    @Synchronized fun fallback(frame: Frame): FloatArray? = lastPreview?.takeIf {
        frame.compatible(it.frame) && frame.timestamp - it.frame.timestamp in 1L..100_000_000L
    }?.sceneFallback

    @Synchronized fun published(value: Preview) {
        val old = lastPreview
        if (value.frame.generation != route?.generation || value.frame.sensor != route?.sensor ||
            (old != null && old.frame.timestamp >= value.frame.timestamp)) return
        lastPreview = value.copy(previous = old?.owner ?: "START", gains = value.gains.copyOf())
    }

    @Synchronized fun snapshot(sensor: String, generation: Int): Snapshot? {
        if (sensor != route?.sensor || generation != route?.generation) return null
        return Snapshot(generation, pairs.values.toList(), lastPreview)
    }
}
