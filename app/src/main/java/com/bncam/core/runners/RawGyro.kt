package com.bncam.core.runners

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import kotlin.math.*

internal data class AngularRate(val ns: Long, val x: Double, val y: Double, val z: Double)
internal data class ProjectedShake(val pathPixels: Double, val confidence: Double) {
    val stability get() = 1.0 / (1.0 + pathPixels / 2.0)
}

internal class RawMotionContext(private val rates: List<AngularRate>, private val sensorWidthMm: Double) {
    // Gross angular path, not residual PSF. Integrate first/middle/last row exposures
    // independently. Rolling skew changes their start times, never their durations.
    fun project(realtime: Boolean, start: Long, duration: Long, skew: Long?, focalMm: Double?,
                width: Int, oisMode: Int?): ProjectedShake? {
        if (!realtime || rates.size < 2 || start <= 0 || duration <= 0 || width <= 0 ||
            focalMm == null || !focalMm.isFinite() || focalMm <= 0 ||
            !sensorWidthMm.isFinite() || sensorWidthMm <= 0 || (skew ?: 0) < 0) return null
        val scale = width * focalMm / sensorWidthMm
        val offset = skew ?: 0L
        if (start < rates.first().ns || rates.last().ns - start - offset < duration) return null
        var maxGap = 0L
        fun path(from: Long): Double? {
            val end = from + duration
            var total = 0.0
            for (i in 1 until rates.size) {
                val a = rates[i-1]
                val b = rates[i]
                if (b.ns <= from) continue
                if (a.ns >= end) break
                val gap = b.ns - a.ns
                if (gap !in 1..20_000_000L) return null
                maxGap = max(maxGap, gap)
                val left = max(from, a.ns)
                val right = min(end, b.ns)
                fun velocity(ns: Long): Double {
                    val t = (ns-a.ns).toDouble() / gap
                    val pan = hypot(a.x + (b.x-a.x)*t, a.y + (b.y-a.y)*t) * scale
                    val roll = abs(a.z + (b.z-a.z)*t) * width * .25
                    return hypot(pan, roll)
                }
                total += (velocity(left) + velocity(right)) * .5 * (right-left) * 1e-9
            }
            return total.takeIf { it.isFinite() }
        }
        val middle = path(start + offset/2) ?: return null
        val pixels = if (offset == 0L) middle else
            ((path(start) ?: return null) + 2*middle + (path(start+offset) ?: return null)) / 4
        val coverage = min(1.0, duration.toDouble() / maxGap.coerceAtLeast(1))
        return ProjectedShake(pixels, coverage * (if (oisMode == 0) .8 else .25) * (if (skew == null) .7 else 1.0))
    }
}

/** Only collect while phone assistance and a RAW session are both active. */
internal class RawGyro(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private var allowed = false
    private var handler: Handler? = null
    private var active = false
    private val rates = ArrayDeque<AngularRate>(256)
    @Synchronized fun enable(value: Boolean) { allowed = value; update() }
    @Synchronized fun session(value: Handler?) { handler = value; update() }
    private fun update() {
        if (active) manager?.unregisterListener(this)
        active = false
        rates.clear()
        if (!allowed || handler == null || manager == null) return
        active = try {
            val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
            manager.registerListener(this, gyro, 5000, handler)
        } catch (_: RuntimeException) { false }
    }
    @Synchronized override fun onSensorChanged(e: SensorEvent) {
        if (!active || e.accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE ||
            e.values.size < 3 || (0..2).any { !e.values[it].isFinite() } ||
            (rates.lastOrNull()?.ns ?: 0L) >= e.timestamp) return
        if (rates.size == 256) rates.removeFirst()
        rates.addLast(AngularRate(e.timestamp, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble()))
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    @Synchronized fun snapshot(widthMm: Float?): RawMotionContext? =
        if (active && widthMm != null && rates.size >= 2) RawMotionContext(rates.toList(), widthMm.toDouble()) else null
}
