package com.bncam.core.capture

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow

/** Plans one continuous endpoint in EV space; sensor observations still determine that endpoint.
 * The published product is only the last point on the trajectory, never a photometric measurement.
 */
internal object BnAutoExposureTrajectory {
    fun urgency(error: Double, authority: Double) =
        authority.coerceIn(0.0,1.0)*SpatialMetering.smooth(-error/.05)

    fun nextProduct(publishedProduct: Double, physicalProduct: Double, goalProduct: Double,
        elapsedSensorNs: Long, framePeriodNs: Long, confidence: Double, urgentClipping: Boolean,
        touchActive: Boolean = false, clipAuthority: Double = if (urgentClipping) 1.0 else 0.0): Double {
        require(publishedProduct.isFinite() && publishedProduct > 0 &&
            physicalProduct.isFinite() && physicalProduct > 0 && goalProduct.isFinite() && goalProduct > 0)
        val frame = framePeriodNs.coerceIn(8_000_000L, 200_000_000L)
        // Dropped observations cannot accumulate a large visible jump.
        val seconds = elapsedSensorNs.coerceIn(1L, frame).toDouble() / 1e9
        val error = log2(goalProduct / publishedProduct)
        val trust = confidence.coerceIn(0.2, 1.0)
        val tau = if (touchActive) 0.145 else 0.22
        // A censored sky only proves a lower bound. Follow that bound promptly until
        // real signal returns, even if each individual step looks small.
        val urgency = urgency(error,clipAuthority)
        val normal = tau + .12*(1-trust)
        val response = normal + urgency*(.035-normal)
        val alpha = 1 - exp(-seconds / response)
        val speed = 3.0 + 9.0*urgency
        val change = (error * alpha).coerceIn(-speed * seconds, speed * seconds)
        // A faulty/unrealized HAL cannot take the trajectory arbitrarily far from truth.
        val lead = log2(publishedProduct / physicalProduct)
        if (abs(lead) > 2.0 && lead * change > 0) return publishedProduct
        return publishedProduct * 2.0.pow(change)
    }
}
