package com.bncam.core.isp.raw

import android.graphics.ImageFormat
import android.hardware.camera2.CaptureResult
import com.bncam.core.buffer.FrameLease
import com.bncam.core.buffer.ZslFramePair
import com.bncam.core.capture.BnAutoRawMeter
import com.bncam.core.capture.MeteringIntent
import com.bncam.core.capture.MeteringMode
import java.nio.ByteBuffer

/** Optional extra captures are never eligible for anchor selection or temporal fusion. */
@androidx.annotation.Keep
internal object SupportRecovery {
    external fun prepare()
    private external fun recover(anchor: ByteBuffer, first: ByteBuffer, second: ByteBuffer?,
        layout: IntArray, levels: FloatArray, stats: IntArray): ByteBuffer?

    fun meter(frame: ZslFramePair): Pair<Double, Double>? {
        val image = frame.image ?: return null
        val s = frame.sensorMetadataSnapshot ?: return null
        val plane = image.planes.firstOrNull() ?: return null
        val raw10 = frame.format == ImageFormat.RAW10
        val white = s.effectiveWhiteLevelField.value?.toDouble() ?: return null
        if (!(white > 0.0)) return null
        val scale = if (raw10) 1023.0/white else 1.0
        val black = s.effectiveBlackLevel.value?.takeIf { it.size >= 4 } ?: return null
        val grid = BnAutoRawMeter.sample(plane.buffer,image.width,image.height,plane.rowStride,
            plane.pixelStride,raw10,DoubleArray(4) { black[it]*scale },white*scale,
            frame.timestamp,frame.exposureTimeNs,s.sensitivityIso ?: return null,
            intent=MeteringIntent(MeteringMode.AUTO_DEFAULT_AE),cfa=s.cfa.value ?: 0,
            bufferOffset=plane.buffer.position()) ?: return null
        return (grid.spatial?.shadows ?: grid.shadowFraction) to grid.channelClipFractions.max()
    }

    fun apply(original: NativeRaw16Buffer, frame: ZslFramePair, extras: List<FrameLease>,
              domain: RawDomainContract, report: (String) -> Unit): NativeRaw16Buffer {
        val base = frame.sensorMetadataSnapshot ?: return original
        val baseNs = base.exposureTimeNs ?: return original
        val baseIso = base.sensitivityIso ?: return original
        val left = original.sourceCropLeft
        val top = original.sourceCropTop
        // Keep both leases alive for a single native transaction. Each exposure
        // is independently compared with the original sensor samples.
        val planes = arrayOfNulls<ByteBuffer>(2)
        val layout = IntArray(16)
        val levels = FloatArray(22)
        val stats = IntArray(12)
        var count = 0
        var derived: NativeRaw16Buffer? = null
        val trace = StringBuilder("policy=regional_v2 ")
        try {
            for (extra in extras) {
                if (count == 2) break
                val pair = extra.pair
                val meta = pair.sensorMetadataSnapshot ?: continue
                val image = pair.image ?: continue
                val a = frame.rawGeometry
                val b = pair.rawGeometry
                if (meta.route != base.route || pair.generationId != frame.generationId ||
                    pair.format != frame.format || pair.timestamp != meta.sensorTimestampNs ||
                    pair.timestamp-frame.timestamp !in 1..1_500_000_000L ||
                    meta.cfa.value != base.cfa.value || meta.flashFired || meta.foreignSensorMetadataUsed ||
                    meta.logicalMetadataFallbackUsed || pair.lensState == CaptureResult.LENS_STATE_MOVING ||
                    a?.sensor != b?.sensor || a?.stream?.visibleRawRect != b?.stream?.visibleRawRect ||
                    image.width != frame.image?.width || image.height != frame.image?.height) continue
                val ns = meta.exposureTimeNs ?: continue
                val iso = meta.sensitivityIso ?: continue
                val scale = ns.toDouble()*iso/(baseNs.toDouble()*baseIso)
                if (scale !in .15.. .75 && scale !in 1.30..3.5) continue
                if (count != 0 && (levels[10] > 1f) == (scale > 1.0)) continue
                val plane = image.planes.firstOrNull() ?: continue
                val raw10 = pair.format == ImageFormat.RAW10
                val white = meta.effectiveWhiteLevelField.value?.toFloat() ?: continue
                val black = meta.effectiveBlackLevel.value ?: continue
                if (black.size < 4 || !(white > 0) || (!raw10 && plane.pixelStride != 2)) continue
                val multiplier = if (raw10) 1023f/white else 1f
                val pixels = plane.buffer.slice()
                if (!pixels.isDirect) continue
                planes[count] = pixels
                val offset = count * 8
                layout[offset] = original.width
                layout[offset+1] = original.height
                layout[offset+2] = image.width
                layout[offset+3] = image.height
                layout[offset+4] = left
                layout[offset+5] = top
                layout[offset+6] = plane.rowStride
                layout[offset+7] = if (raw10) 0 else plane.pixelStride
                val index = count * 11
                for (i in 0..3) {
                    levels[index+i] = domain.payloadBlackLevels[i].toFloat()
                    levels[index+4+i] = black[i]*multiplier
                }
                levels[index+8] = domain.payloadWhiteLevel.toFloat()
                levels[index+9] = white*multiplier
                levels[index+10] = scale.toFloat()
                trace.append("frame=$count ts=${pair.timestamp} ns=$ns iso=$iso scale=$scale ")
                count++
            }
            if (count == 0) {
                report("rejected_geometry_or_metadata")
                return original
            }
            val start = System.nanoTime()
            val output = original.withDirectBuffer {
                recover(it,checkNotNull(planes[0]),planes[1],layout,levels,stats)
            }
            if (output != null) {
                derived = NativeRaw16Buffer(output,original.byteCount,original.width,original.height,
                    left,top,original.mergeSnapshot+";supportRecovered=true",original.spatialMap)
            }
            for (j in 0 until count) {
                val k = 4*j
                val coverage = stats[k+2]*40000L/(original.width.toLong()*original.height)
                val tile = if (levels[11*j+10]>1f) 16 else 32
                trace.append("frame=$j shift=${stats[k]},${stats[k+1]} cells=${stats[k+2]} status=${stats[k+3]} ")
                trace.append("windowPx=$tile changedBasisPoints=$coverage ")
            }
            val backend = if (stats[8] == 0) "VULKAN" else "CPU_FALLBACK"
            trace.append("supportBackend=$backend backendError=${stats[8]} uploadUs=${stats[9]} ")
            trace.append("gpuSyncUs=${stats[10]} readbackUs=${stats[11]} ")
            trace.append("nativeUs=${(System.nanoTime()-start)/1000L}")
            report(trace.toString())
        } catch (failure: Exception) {
            derived?.close()
            report("anchor_only=${failure.javaClass.simpleName}")
            return original
        }
        val master = derived ?: return original
        original.close()
        return master
    }
}
