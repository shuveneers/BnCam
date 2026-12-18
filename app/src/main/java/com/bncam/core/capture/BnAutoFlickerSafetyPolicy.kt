package com.bncam.core.capture

/**
 * A flicker-safe shutter is a PHOTOGRAPHIC preference, never an unconditional lower bound.
 * Only relax the generic handheld fallback after sustained RAW evidence that changes are
 * coherent illumination (or stable texture), not subject motion. Preserve every actual
 * camera/subject motion ceiling and the real preview frame-period budget.
 *
 * An unresolved PWM frequency cannot be invented from 30-fps global luminance aliases.
 */
internal object BnAutoFlickerSafetyPolicy {
    // The usual 100/120 Hz component cancels in one light period. An
    // asymmetric lamp may still pulse at 50/60 Hz on odd period counts.
    // Require reversals on actual aligned RAW exposures, never guess a
    // frequency from the alias. This preference cannot raise the ceiling.
    class ResidualPulse {
        private var frequency = RawFlickerFrequency.NONE
        private var sign = 0
        private var reversals = 0
        private var lastPulseNs = 0L
        private var locked = false

        fun reset() {
            sign = 0
            reversals = 0
            lastPulseNs = 0L
            locked = false
        }

        fun observe(flicker: RawFlickerConstraint, previous: BnAutoObservation?,
                    current: BnAutoObservation, status: BnAutoMotionEvidence.Status): Boolean {
            val period = flicker.periodNs
            if (frequency != flicker.frequency || previous == null || period == null ||
                current.focusChanging || status == BnAutoMotionEvidence.Status.MOVING ||
                current.timestampNs - previous.timestampNs !in 1..500_000_000L) {
                frequency = flicker.frequency
                reset()
                return false
            }
            if (locked) return true
            if (current.timestampNs - lastPulseNs > 350_000_000L) reset()
            if (status != BnAutoMotionEvidence.Status.LIGHT_MODULATION) return false
            fun odd(o: BnAutoObservation) = flicker.isExposureAligned(o.exposureNs) &&
                ((o.exposureNs + period/2) / period) % 2L == 1L
            if (!odd(previous) || !odd(current)) return false
            val change = current.p80 * previous.exposureNs * previous.iso -
                previous.p80 * current.exposureNs * current.iso
            val direction = change.compareTo(0.0)
            if (direction == 0) return false
            if (sign != 0 && direction != sign) reversals++
            sign = direction
            lastPulseNs = current.timestampNs
            locked = reversals >= 2
            return locked
        }
    }

    fun ceilingNs(
        originalCeilingNs: Long,
        lightPeriodNs: Long?,
        minStreamFrameDurationNs: Long,
        maxFrameDurationNs: Long,
        sustainedNonMotionNs: Long,
        recentMotion: Boolean,
        measuredCameraCeilingNs: Long?,
        measuredSubjectCeilingNs: Long?
    ): Long {
        val lightPeriod = lightPeriodNs ?: return originalCeilingNs
        if (originalCeilingNs <= 0L || lightPeriod <= 0L || recentMotion ||
            sustainedNonMotionNs < 250_000_000L) return originalCeilingNs
        // Leave a little timing margin for imperfect HAL exposure-duration realization.
        val budgetNs = minOf(minStreamFrameDurationNs, maxFrameDurationNs) - 750_000L
        if (lightPeriod > budgetNs) return originalCeilingNs
        if (measuredCameraCeilingNs?.let { it < lightPeriod } == true ||
            measuredSubjectCeilingNs?.let { it < lightPeriod } == true) return originalCeilingNs
        return maxOf(originalCeilingNs, lightPeriod)
    }
}
