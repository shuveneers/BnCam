package com.bncam.core.runners

import android.graphics.ImageFormat
import android.hardware.camera2.CaptureResult
import com.bncam.core.buffer.ZslFramePair
import com.bncam.core.capture.CameraRequestSubmissionType
import com.bncam.core.engine.FrameCandidatePixelMetrics
import com.bncam.core.quality.SensorIdentity
import com.bncam.core.quality.NoiseModelCfaPattern
import com.bncam.core.quality.PhysicalNoiseSoContract
import com.bncam.data.settings.PhysicalNoiseModelRuntimeRegistry
import com.bncam.core.engine.ImageUtils
import com.bncam.core.engine.physicalCaptureResultOrNull
import android.graphics.Rect
import kotlin.math.roundToInt

internal data class RawBox(val x: Int, val y: Int, val w: Int, val h: Int) {
    // The active array may exclude margins present in the full RAW plane.
    fun map(rect: Rect, active: Rect, zoom: Float): RawBox? {
        val clipped = Rect(rect)
        if (!clipped.intersect(active) || active.isEmpty || zoom < 1f || !zoom.isFinite()) return null
        fun horizontal(v: Int) = x + (w * (.5 + ((v - active.left).toDouble() / active.width() - .5) / zoom)).roundToInt()
        fun vertical(v: Int) = y + (h * (.5 + ((v - active.top).toDouble() / active.height() - .5) / zoom)).roundToInt()
        val left = horizontal(clipped.left)
        val top = vertical(clipped.top)
        return RawBox(left, top, horizontal(clipped.right) - left, vertical(clipped.bottom) - top)
            .takeIf { it.w >= 18 && it.h >= 18 }
    }
}

internal data class RawAnalysisDomain(
    val view: RawBox, val roi: RawBox?, val owner: String, val noise: List<Double>,
    val source: String, val requestedProduct: Double?, val flicker: Int?
)

/** Immutable per-exposure identity. No Image, mutable crop or HardwareBuffer in the cache. */
internal data class RawFrameDomain(
    val version: Long, val timestamp: Long, val generation: Int, val epoch: Long,
    val sensor: SensorIdentity, val fingerprint: String?, val format: Int,
    val cfa: Int, val geometry: List<Int>, val white: Int, val black: List<Float>,
    val exposure: Long, val iso: Int, val boost: Int?, val aperture: Float?,
    val gains: List<Float>?, val flash: Int?, val repeating: Boolean,
    val frameNumber: Long, val awb: Int? = null, val ae: Int? = null,
    val neutral: List<Float>? = null, val analysis: RawAnalysisDomain? = null
) {
    fun rejection(other: RawFrameDomain, observer: Boolean): String? = when {
        timestamp == other.timestamp || version == other.version || frameNumber == other.frameNumber -> "duplicate"
        generation != other.generation -> "generation"
        sensor != other.sensor || fingerprint != other.fingerprint -> "sensor"
        !repeating || !other.repeating || epoch <= 0 || epoch != other.epoch -> "request"
        format != other.format || cfa != other.cfa -> "raw_domain"
        geometry != other.geometry -> "geometry"
        flash != other.flash || boost != other.boost || aperture != other.aperture -> "photometry"
        !observer -> null
        awb == CaptureResult.CONTROL_AWB_STATE_SEARCHING || other.awb == CaptureResult.CONTROL_AWB_STATE_SEARCHING ||
            ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE || other.ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE -> "photometric_transition"
        white != other.white || black != other.black -> "black_white"
        kotlin.math.abs(timestamp - other.timestamp) > OBSERVER_NS -> "time"
        !compatible(exposure.toDouble(), other.exposure.toDouble()) -> "exposure"
        !compatible(iso.toDouble(), other.iso.toDouble()) -> "iso"
        gains == null && other.gains == null && !matchingChannels(neutral, other.neutral, 3) -> "wb"
        (gains != null || other.gains != null) && !matchingChannels(gains, other.gains, 4) -> "wb"
        else -> null
    }

    private fun matchingChannels(a: List<Float>?, b: List<Float>?, count: Int) =
        a?.size == count && b?.size == count &&
            a.indices.all { compatible(a[it].toDouble(), b[it].toDouble()) }

    // Same 8% per-axis tolerance as the original observer. Do not compare products alone.
    private fun compatible(a: Double, b: Double) = a > 0 && b > 0 && kotlin.math.abs(b / a - 1) <= 0.08

    companion object {
        const val OBSERVER_NS = 500_000_000L

        fun from(p: ZslFramePair, quality: Boolean = false): RawFrameDomain? {
            val m = p.sensorMetadataSnapshot ?: return null
            val g = p.rawGeometry ?: return null
            val h = p.hardwareBuffer ?: return null
            val r = p.requestProvenance ?: return null
            val result = p.metadata ?: return null
            if (p.disposalRequested || !p.isLeased || p.frameVersion <= 0 || p.controlRequestEpoch <= 0 ||
                r.identity != r.snapshot.identity || r.identity.pipelineGeneration != p.generationId ||
                r.identity.controlRequestEpoch != p.controlRequestEpoch ||
                !m.coreRawMetadataValid || !m.frameIdentityForRaw(p.timestamp).safeForRawProcessing ||
                m.sensorTimestampNs != p.timestamp || p.image?.timestamp != p.timestamp ||
                result.get(CaptureResult.SENSOR_TIMESTAMP) != p.timestamp ||
                !g.accepts(h.width, h.height, p.format, p.generationId, p.timestamp) ||
                g.sensor != m.sensorIdentity.sourceId || !m.cfa.isValid ||
                !m.effectiveWhiteLevelField.isValid || !m.effectiveBlackLevel.isValid) return null
            val white = m.effectiveWhiteLevelField.value ?: return null
            val black = m.effectiveBlackLevel.value ?: return null
            if (white !in 1..65535 || black.size != 4 || black.any { !it.isFinite() || it < 0 || it >= white }) return null
            val crop = result.get(CaptureResult.SCALER_CROP_REGION)
            val bounds = with(g.stream) {
                listOf(bufferWidth, bufferHeight, cropLeft, cropTop, cropWidth, cropHeight, cfaPhaseX, cfaPhaseY,
                    g.left, g.top, g.right, g.bottom) +
                    (crop?.let { listOf(it.left, it.top, it.right, it.bottom) } ?: emptyList())
            }
            val analysis = if (!quality) null else {
                val pattern = NoiseModelCfaPattern.entries.getOrNull(m.cfa.value ?: -1) ?: return null
                val camera = if (m.hasPhysicalNoiseModel) runCatching {
                    pattern.canonicalizeSensorNoiseProfile(checkNotNull(m.noiseProfileSo).toDoubleArray())
                }.getOrNull() else null
                val s = camera?.s ?: doubleArrayOf()
                val o = camera?.o ?: doubleArrayOf()
                val physical = PhysicalNoiseModelRuntimeRegistry.forSelection(g.sensor, m.sensitivityIso ?: 0, pattern, s, o)
                val so = when {
                    physical != null -> PhysicalNoiseSoContract.pack(physical.effectiveS, physical.effectiveO)
                    camera != null -> PhysicalNoiseSoContract.pack(s, o)
                    else -> doubleArrayOf()
                }
                val child = m.sensorIdentity.physicalCameraId
                val actual = if (child == null) result else physicalCaptureResultOrNull(result, child)
                val owner = r.snapshot.focusOwner
                val full = with(g.stream) { RawBox(cropLeft, cropTop, cropWidth, cropHeight) }
                val active = g.stream.activeArrayRect
                val zoom = if (android.os.Build.VERSION.SDK_INT >= 30)
                    actual?.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f else 1f
                val region = actual?.get(CaptureResult.SCALER_CROP_REGION) ?: active
                val view = full.map(region, active, zoom) ?: full
                val intentional = owner.startsWith("TRACK_") || owner == "TAP" || owner == "AE_AF_LOCK" || owner == "FACE_PRIORITY"
                val roi = if (!intentional) null else actual?.get(CaptureResult.CONTROL_AF_REGIONS)
                    ?.filter { it.meteringWeight > 0 }?.maxByOrNull { it.meteringWeight }
                    ?.let { Rect(it.rect) }?.takeIf { it.intersect(region) && it != region }
                    ?.let { full.map(it, active, zoom) }
                val target = with(r.snapshot.state) {
                    if (aeMode == CaptureResult.CONTROL_AE_MODE_OFF && sensorExposureTimeNs != null && sensorSensitivityIso != null)
                        (sensorExposureTimeNs.toDouble() * sensorSensitivityIso).takeIf { it > 0 } else null
                }
                RawAnalysisDomain(view, roi, owner, so.toList(),
                    physical?.source?.name ?: if (camera != null) "OEM" else "EMPIRICAL", target, m.sceneFlicker)
            }
            return RawFrameDomain(p.frameVersion, p.timestamp, p.generationId, p.controlRequestEpoch,
                m.sensorIdentity, m.staticFingerprint, p.format, m.cfa.value ?: return null, bounds, white,
                black.toList(), m.exposureTimeNs?.takeIf { it > 0 } ?: return null,
                m.sensitivityIso?.takeIf { it > 0 } ?: return null, m.postRawSensitivityBoost,
                m.aperture, m.colorCorrectionGains?.toList(), result.get(CaptureResult.FLASH_STATE),
                r.snapshot.submissionType == CameraRequestSubmissionType.REPEATING, m.frameNumber, m.awbState, m.aeState, m.neutralColorPoint?.toList(), analysis)
        }
    }

    fun sample(p: ZslFramePair): FrameCandidatePixelMetrics {
        val nativeWhite = if (format == ImageFormat.RAW10) 1023 else white
        val scale = nativeWhite.toFloat() / white
        val start = System.nanoTime()
        fun missing() = FrameCandidatePixelMetrics(false, 0.0, 0.0, 0.0, 0.0, 0.0,
            (System.nanoTime() - start) / 1e6, "raw_plane_unavailable")
        val d = analysis ?: return missing()
        val g = p.rawGeometry ?: return missing()
        val plane = p.image?.planes?.firstOrNull() ?: return missing()
        val bytes = plane.buffer
        val l = g.layout
        if (plane.rowStride != l.row || plane.pixelStride != l.pixel || bytes.position() != l.position ||
            bytes.limit() != l.limit || l.packed10 != (format == ImageFormat.RAW10)) return missing()
        val phase = with(g.stream) {
            (cfaPhaseX xor (cropLeft and 1)) or ((cfaPhaseY xor (cropTop and 1)) shl 1)
        }
        val roi = d.roi ?: RawBox(0,0,0,0)
        val layout = intArrayOf(l.width, l.height, l.row, l.pixel, if (l.packed10) 1 else 0,
            cfa, phase, nativeWhite, d.view.x, d.view.y, d.view.w, d.view.h, roi.x, roi.y, roi.w, roi.h)
        val cal = FloatArray(12) { if (it < 4) black[it] * scale else d.noise.getOrNull(it-4)?.toFloat() ?: 0f }
        val values = ImageUtils.measureRaw(bytes.slice(), layout, cal) ?: return missing()
        if (values.size != 5012 || (0 until 80).any { !values[it].isFinite() }) return missing()
        val raw = RawQualityEvidence(values, d, cfa)
        return FrameCandidatePixelMetrics(true, raw.global.sharpness, raw.unit(1), raw.unit(11),
            raw.channelMean, raw.global.structure, (System.nanoTime() - start) / 1e6, "raw_bayer_tiles", raw)
    }
}

internal data class RawSample(val key: RawFrameDomain, val pixels: FrameCandidatePixelMetrics, val measuredNs: Long) {
    val valid = pixels.valid && with(pixels) {
        sharpnessScore in 0.0..1.0 && meanNormalized in 0.0..1.0 && textureScore in 0.0..1.0 &&
            lowClippedFraction in 0.0..1.0 && highClippedFraction in 0.0..1.0 &&
            analysisTimeMs.isFinite() && analysisTimeMs >= 0
    }
}

internal class RawQualityCache {
    private var sample: RawSample? = null
    @Synchronized fun clear() { sample = null }

    // Per-slot monitor only. The caller must own a lease across the entire sample.
    @Synchronized fun read(key: RawFrameDomain, measure: () -> FrameCandidatePixelMetrics): Pair<RawSample, Boolean> {
        sample?.takeIf { it.key == key }?.let { return it to true }
        val fresh = RawSample(key, measure(), System.nanoTime())
        if (fresh.valid) sample = fresh
        return fresh to false
    }
}
