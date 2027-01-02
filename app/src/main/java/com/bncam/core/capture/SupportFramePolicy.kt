package com.bncam.core.capture

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Support is opt-in. The original sensor exposure and RAW metadata stay authoritative. */
object SupportFramePolicy {
    fun activeBias(enabled: String?, bias: String?): String? {
        if (enabled != "Enabled") return null
        return bias?.takeIf { it in choices } ?: "Auto"
    }

    const val ENABLE = "support_frame_enabled"
    const val BIAS = "support_frame_bias"
    const val REQUEST = "SINGLE_RAW_SUPPORT"
    val choices = listOf("Auto", "Shadow", "Clipping", "+1")

    // Submit in request order. Each request keeps its own tag and lease.
    // Avoid waiting for the first RAW result before requesting the second.
    internal suspend fun collect(
        times: List<Long>, capacity: Int, capture: suspend (Long) -> String
    ): List<String> {
        require(times.size <= 2)
        if (times.size < 2 || capacity < 4) return times.map { capture(it) }
        return coroutineScope {
            times.map { time ->
                async(start = CoroutineStart.UNDISPATCHED) { capture(time) }
            }.awaitAll()
        }
    }

    fun durations(bias: String, ns: Long, min: Long, max: Long, dark: Double, clipped: Double,
                  flicker: RawFlickerConstraint): List<Long> {
        if (min <= 0 || ns !in min..max || ns > 250_000_000L) return emptyList()
        val short = (ns / 4).coerceAtLeast(min).takeIf { it <= ns*.71 }
        // Extra integration buys photons. Raising ISO alone does not.
        // Limit extra motion blur to about 20 ms on handheld captures.
        // Leave room for complete flicker periods after sensor rounding.
        val ceiling = minOf(max, 80_000_000L, ns + 20_001_000L)
        val long = if (ceiling > ns) flicker.constrainExposureNs(minOf(3*ns,ceiling),min,ceiling)
            .takeIf { it >= ns*1.35 } else null
        return when (bias) {
            "+1" -> listOfNotNull(short,long)
            "Shadow" -> listOfNotNull(long)
            "Clipping" -> listOfNotNull(short)
            else -> listOfNotNull(if (clipped > .015 + .10*dark) short ?: long else long ?: short)
        }
    }
}
