package com.bncam.core.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Geometry-only policy for Camera2 output selection.
 *
 * Full sensor FOV is represented by the pre-correction/active-array aspect ratio. A preview- or
 * vendor-recommended stream list is allowed to win only when it contains that full-FOV aspect;
 * otherwise the standard stream list is preferred over silently accepting a cropped aspect.
 */
object CameraStreamGeometryPolicy {
    data class Extent(val width: Int, val height: Int) {
        val area: Long get() = width.toLong() * height.toLong()
        val valid: Boolean get() = width > 0 && height > 0
    }

    data class RawMode(val size: Extent, val durationNs: Long, val slowList: Boolean = false)

    /** Capture always uses the largest calibrated full-FOV mode. A preview
     * preference must never change the sensor payload sent to DNG or JPEG. */
    fun selectRaw(modes: List<RawMode>, active: Extent, pixel: Extent?): RawMode? {
        val valid = modes.filter { it.size.valid }
        val exact = valid.filter { it.size == active || it.size == pixel }
        val pool = exact.ifEmpty {
            val full = fullFovCandidates(valid.map { it.size }, active.width, active.height, .025)
            valid.filter { it.size in full }.ifEmpty { valid }
        }
        return pool.maxWithOrNull(compareBy<RawMode> { it.size.area }
            .thenBy { if (it.durationNs > 0) -it.durationNs else Long.MIN_VALUE })
    }

    /** SurfaceTexture is display-only. Retain the full field, with no benefit
     * from allocating a larger preview than the one that fills the display. */
    fun selectDisplay(candidates: List<Extent>, screenShortSide: Int, preferFps: Boolean,
                      minFrameNs: (Extent) -> Long): Extent? {
        val valid = candidates.filter { it.valid }
        val screen = screenShortSide.coerceAtLeast(1)
        val native = valid.filter { min(it.width,it.height) >= screen }.minByOrNull { it.area }
            ?: valid.maxByOrNull { it.area } ?: return null
        if (!preferFps) return native
        val target = min(screen,1080)
        val pool = valid.filter { min(it.width,it.height) in min(target,720)..target }
        return pool.maxWithOrNull(compareBy<Extent> {
            val ns = minFrameNs(it)
            if (ns > 0L) (1_000_000_000L + ns/2)/ns else 0L
        }.thenBy { it.area }) ?: native
    }

    const val DEFAULT_ASPECT_TOLERANCE = 0.03

    fun sensorAspect(sensorWidth: Int, sensorHeight: Int): Double? {
        if (sensorWidth <= 0 || sensorHeight <= 0) return null
        val longSide = max(sensorWidth, sensorHeight).toDouble()
        val shortSide = min(sensorWidth, sensorHeight).toDouble()
        return (longSide / shortSide).takeIf { it.isFinite() && it > 0.0 }
    }

    fun fullFovCandidates(
        candidates: Collection<Extent>,
        sensorWidth: Int,
        sensorHeight: Int,
        aspectTolerance: Double = DEFAULT_ASPECT_TOLERANCE
    ): List<Extent> {
        val targetAspect = sensorAspect(sensorWidth, sensorHeight) ?: return emptyList()
        val tolerance = aspectTolerance.coerceAtLeast(0.0)
        return candidates.asSequence()
            .filter { it.valid }
            .filter { extent ->
                val longSide = max(extent.width, extent.height).toDouble()
                val shortSide = min(extent.width, extent.height).toDouble()
                val streamAspect = longSide / shortSide
                abs(streamAspect - targetAspect) / targetAspect <= tolerance
            }
            .toList()
    }

    /** A smaller preview recommendation must not displace a JPEG master. */
    fun selectYuv(candidates: Collection<Extent>, sensorWidth: Int, sensorHeight: Int): Extent? =
        fullFovCandidates(candidates, sensorWidth, sensorHeight)
            .ifEmpty { candidates.filter { it.valid } }
            .maxByOrNull { it.area }
}
