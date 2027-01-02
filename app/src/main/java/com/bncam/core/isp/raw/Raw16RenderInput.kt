package com.bncam.core.isp.raw

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import com.bncam.core.capture.BlackLevelLockController
import com.bncam.core.engine.ImageUtils
import com.bncam.core.isp.raw10.DngWriter
import com.bncam.core.isp.raw10.RawCameraColorProfileRepository
import com.bncam.core.quality.FinalSensorCalibration
import com.bncam.core.quality.FocusConfidenceState
import com.bncam.core.quality.withPhysicalCaptureIdentity
import com.bncam.core.quality.withPhysicalNoiseAuthority
import com.bncam.core.quality.withPhysicalMergeStats
import com.bncam.core.quality.withSpectraNoiseAdapter
import com.bncam.core.quality.RenderQualityConfig

data class DemosaicAfHints(
    val focusScore: Float = 0f,
    val focusConfidence: Float = 0f,
    val confidenceState: FocusConfidenceState = FocusConfidenceState.INDETERMINATE,
    val afState: Int = CaptureResult.CONTROL_AF_STATE_INACTIVE,
    val lensState: Int = CaptureResult.LENS_STATE_STATIONARY,
    val lensFocusDistance: Float = 0f,
    val focusVelocityDioptersPerSec: Float = 0f,
    val predictiveConfidence: Float = 0f
) {
    val predictiveSignalAvailable: Boolean
        get() = predictiveConfidence > 0f
}

/** The immutable RAW16 contract consumed by the BnCam JPEG renderer. */
interface Raw16RenderInput : AutoCloseable {
    val lensId: String
    val source: RawInputSource
    val nativeRaw16Buffer: NativeRaw16Buffer
    val width: Int
    val height: Int
    val frameCount: Int
    val captureResult: CaptureResult?
    val characteristics: CameraCharacteristics
    val cfaPattern: Int
    val orientationDegrees: Int
    val dngMergeStats: String
    val finalCalibration: FinalSensorCalibration?
    val rawFrameInfo: RawFrameInfo
    /** Exact selected-frame Camera2 defect map transformed into cropped RAW16 coordinates. */
    val knownHotPixelMap: RawMappedHotPixelMap get() = RawMappedHotPixelMap.EMPTY
    val demosaicAfHints: DemosaicAfHints get() = DemosaicAfHints()
    val phoneAssistanceSensorsEnabled: Boolean get() = false
    val colorSensorReading: com.bncam.core.model.ColorSensorReading get() = com.bncam.core.model.ColorSensorReading()
    val colorSensorContributionWeight: Float get() = 0.0f
    val raw16ByteCount: Int get() = nativeRaw16Buffer.byteCount
    val managedMaterializationCount: Int get() = nativeRaw16Buffer.managedMaterializationCount
    val managedMaterializationBytes: Long get() = nativeRaw16Buffer.managedMaterializationBytes
    fun materializeRaw16ForDng(): ByteArray = nativeRaw16Buffer.materializeForDng()
    override fun close() = nativeRaw16Buffer.close()
}

/**
 * One selected capture in the shared JPEG/DNG RAW16 domain. The optional local
 * repair produces a derived mosaic without entering the multi-frame merge.
 */
class SingleRaw16Frame(
    override val lensId: String,
    override val source: RawInputSource,
    override val nativeRaw16Buffer: NativeRaw16Buffer,
    override val width: Int,
    override val height: Int,
    override val captureResult: CaptureResult?,
    override val characteristics: CameraCharacteristics,
    override val cfaPattern: Int,
    override val orientationDegrees: Int,
    override val dngMergeStats: String,
    override val finalCalibration: FinalSensorCalibration?,
    override val rawFrameInfo: RawFrameInfo,
    override val knownHotPixelMap: RawMappedHotPixelMap = RawMappedHotPixelMap.EMPTY,
    override val demosaicAfHints: DemosaicAfHints = DemosaicAfHints(),
    override val phoneAssistanceSensorsEnabled: Boolean = false,
    override val colorSensorReading: com.bncam.core.model.ColorSensorReading = com.bncam.core.model.ColorSensorReading(),
    override val colorSensorContributionWeight: Float = 0.0f
) : Raw16RenderInput {
    override val frameCount: Int = 1
}

/** Retry only the optional two-input call. Release its lease before the singleton retry. */
internal fun <T : Any> materializeWithOptionalObserver(
    observe: Boolean, consumed: () -> Unit, render: (Boolean) -> T?
): T? {
    if (observe) {
        val result = try {
            render(true)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } finally {
            consumed()
        }
        if (result != null) return result
    } else consumed()
    return render(false)
}

object SingleRaw16FrameBuilder {
    private fun bootstrapCameraColorProfileBeforeFirstRender(
        nativeRaw16Buffer: NativeRaw16Buffer,
        width: Int,
        height: Int,
        sourceFormat: Int,
        captureResult: CaptureResult?,
        characteristics: CameraCharacteristics,
        calibration: FinalSensorCalibration?
    ) {
        val calibrationBinding = calibration?.base?.calibrationProfileBinding
        val profileId = calibrationBinding?.calibrationProfileId ?: "unknown"
        val effectiveCcm = calibration?.effectiveColorMatrix
        val bootstrapClaimed = captureResult != null && calibrationBinding != null &&
            calibrationBinding.safeForProfileBinding && effectiveCcm?.size == 9 &&
            RawCameraColorProfileRepository.shouldBootstrapBeforeFirstRender(calibrationBinding)
        try {
            if (bootstrapClaimed) {
                val discovered = nativeRaw16Buffer.withDirectBuffer { directRaw16 ->
                    DngWriter.discoverCameraColorProfileFromVirtualRaw16(
                        width = width,
                        height = height,
                        raw16Buffer = directRaw16,
                        metadata = captureResult!!,
                        characteristics = characteristics,
                        calibrationBinding = calibrationBinding!!,
                        discoveryEffectiveCcm = effectiveCcm!!
                    )
                }
                if (discovered != null) {
                    RawCameraColorProfileRepository.installBootstrapDiscoveredProfile(discovered)
                }
            }
        } finally {
            if (bootstrapClaimed) {
                RawCameraColorProfileRepository.completeBootstrapAttempt(profileId)
            }
            // The unpublished DNG bootstrap completes before this RAW16 object is exposed to the
            // JPEG renderer. The current process therefore sees one frozen physical-colour owner,
            // while JPEG-only remains JPEG-only at the publication boundary.
            if (calibrationBinding != null) {
                RawCameraColorProfileRepository.sealForRendering(
                    calibrationBinding = calibrationBinding,
                    source = if (sourceFormat == ImageFormat.RAW10) "SINGLE_RAW10" else "SINGLE_RAW_SENSOR"
                )
            }
        }
    }

    suspend fun build(
        lensId: String,
        buffer: HardwareBuffer,
        geometry: com.bncam.core.runtime.RawFrameGeometry? = null,
        supportAnchor: com.bncam.core.buffer.ZslFramePair? = null,
        awaitSupport: (suspend () -> List<com.bncam.core.buffer.FrameLease>)? = null,
        supportReport: (String) -> Unit = {},
        observerBuffer: HardwareBuffer? = null,
        observerConsumed: () -> Unit = {},
        sourceFormat: Int,
        width: Int,
        height: Int,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        qualityConfig: RenderQualityConfig,
        orientationDegrees: Int,
        demosaicAfHints: DemosaicAfHints = DemosaicAfHints(),
        phoneAssistanceSensorsEnabled: Boolean = false,
        colorSensorReading: com.bncam.core.model.ColorSensorReading = com.bncam.core.model.ColorSensorReading(),
        colorSensorContributionWeight: Float = 0.0f
    ): SingleRaw16Frame? {
        require(sourceFormat == ImageFormat.RAW10 || sourceFormat == ImageFormat.RAW_SENSOR) {
            "SingleRaw16Frame only accepts RAW10 or RAW_SENSOR."
        }
        // Observe the exact selected frame. This is intentionally per-result truth: a pre-shutter
        // warm frame is covered only when its own original request requested the lock.
        (captureResult as? TotalCaptureResult)?.let {
            BlackLevelLockController.observeResult(lensId, it)
        }
        val initialContract = RawWhiteDomainBinding.bindForQualityConfig(
            contract = RawBlackDomainBinding.bindForQualityConfig(
                contract = RawDomainContractResolver.resolve(
                    lensId = lensId,
                    sourceFormat = sourceFormat,
                    width = width,
                    height = height,
                    characteristics = characteristics,
                    captureResult = captureResult,
                    qualityConfig = qualityConfig
                ),
                qualityConfig = qualityConfig
            ),
            qualityConfig = qualityConfig
        )
        val shutterCalibration = qualityConfig.finalCalibration?.withPhysicalCaptureIdentity(
            sourceFormat = RenderQualityConfig.formatLabel(sourceFormat),
            captureIso = captureResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
            exposureTimeNs = captureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
            postRawSensitivityBoost = captureResult?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST),
            cfaPattern = qualityConfig.cfaPattern
        )?.withPhysicalNoiseAuthority()
            ?.withSpectraNoiseAdapter()
        val observe = observerBuffer != null && observerBuffer !== buffer &&
            shutterCalibration?.spectraProcessingEnabled == true
        fun materialize(sourceBuffers: Array<HardwareBuffer>) = when (sourceFormat) {
            ImageFormat.RAW10 -> ImageUtils.mergeRaw10NativeRaw16Safe(
                lensId = lensId,
                buffers = sourceBuffers,
                characteristics = characteristics,
                payloadWhiteLevel = initialContract.payloadWhiteLevel,
                payloadBlackLevels = initialContract.payloadBlackLevelsIntArray(),
                developedWhiteLevel = initialContract.developedRawWhiteLevel,
                developedBlackLevels = RawBlackDomainBinding.developedMosaicRounded(initialContract).toIntArray(),
                maxFramesCap = sourceBuffers.size,
                maxShiftPixels = if (sourceBuffers.size > 1) 32 else 0,
                alignmentStrictness = 0.9f,
                finalCalibration = shutterCalibration,
                fuseSupportFrames = false
            )
            ImageFormat.RAW_SENSOR -> ImageUtils.mergeRawSensorNativeRaw16Safe(
                lensId = lensId,
                buffers = sourceBuffers,
                characteristics = characteristics,
                payloadWhiteLevel = initialContract.payloadWhiteLevel,
                payloadBlackLevels = initialContract.payloadBlackLevelsIntArray(),
                developedWhiteLevel = initialContract.developedRawWhiteLevel,
                developedBlackLevels = RawBlackDomainBinding.developedMosaicRounded(initialContract).toIntArray(),
                maxFramesCap = sourceBuffers.size,
                maxShiftPixels = if (sourceBuffers.size > 1) 32 else 0,
                alignmentStrictness = 0.9f,
                finalCalibration = shutterCalibration,
                fuseSupportFrames = false
            )
            else -> null
        }
        var observerFallback: String? = null
        val original = materializeWithOptionalObserver(observe, observerConsumed) { includeObserver ->
            if (includeObserver) {
                materialize(arrayOf(checkNotNull(observerBuffer), buffer)) // anchor last
            } else {
                if (observerBuffer != null) observerFallback =
                    if (observe) "observer_materialization_failed" else "adapter_or_buffer_rejected"
                materialize(arrayOf(buffer))
            }
        } ?: return null
        val nativeRaw16Buffer = if (supportAnchor != null && awaitSupport != null) {
            try {
                val start = System.nanoTime()
                SupportRecovery.prepare()
                val prepareUs = (System.nanoTime()-start)/1000L
                val leases = awaitSupport()
                if (leases.isEmpty()) original
                else SupportRecovery.apply(original, supportAnchor, leases, initialContract) {
                    supportReport("$it prepareUs=$prepareUs")
                }
            } catch (failure: Throwable) {
                original.close()
                throw failure
            }
        } else original
        val outputWidth = nativeRaw16Buffer.width
        val outputHeight = nativeRaw16Buffer.height
        val expectedByteCount = outputWidth.toLong() * outputHeight.toLong() * 2L
        if (geometry != null && (outputWidth != geometry.stream.cropWidth || outputHeight != geometry.stream.cropHeight)) {
            android.util.Log.e("SingleRaw16", "RAW_MASTER_REJECT sensor=${geometry.sensor} generation=${geometry.generation} " +
                "expected=${geometry.stream.cropWidth}x${geometry.stream.cropHeight} actual=${outputWidth}x$outputHeight bytes=${nativeRaw16Buffer.byteCount}")
            nativeRaw16Buffer.close()
            return null
        }
        if (expectedByteCount <= 0L || expectedByteCount > Int.MAX_VALUE ||
            nativeRaw16Buffer.byteCount.toLong() != expectedByteCount
        ) {
            nativeRaw16Buffer.close()
            return null
        }
        return try {
            val stats = nativeRaw16Buffer.mergeSnapshot +
                (observerFallback?.let { ";observerRejectReason=$it" } ?: "")
            val physicalNoiseCalibration = shutterCalibration
                ?.withPhysicalMergeStats(stats)
            val finalContract = RawWhiteDomainBinding.bindForQualityConfig(
                contract = RawBlackDomainBinding.bindForQualityConfig(
                    contract = RawDomainContractResolver.resolve(
                    lensId = lensId,
                    sourceFormat = sourceFormat,
                    width = outputWidth,
                    height = outputHeight,
                    characteristics = characteristics,
                    captureResult = captureResult,
                    qualityConfig = qualityConfig,
                    dngMergeStats = stats
                    ),
                    qualityConfig = qualityConfig
                ),
                qualityConfig = qualityConfig
            )
            val hotPixelMap = RawHotPixelMapMapper.fromCamera2(
                points = runCatching {
                    captureResult?.get(CaptureResult.STATISTICS_HOT_PIXEL_MAP)
                }.getOrNull(),
                characteristics = characteristics,
                sourceWidth = width,
                sourceHeight = height,
                sourceCropLeft = nativeRaw16Buffer.sourceCropLeft,
                sourceCropTop = nativeRaw16Buffer.sourceCropTop,
                outputWidth = outputWidth,
                outputHeight = outputHeight
            )
            bootstrapCameraColorProfileBeforeFirstRender(
                nativeRaw16Buffer = nativeRaw16Buffer,
                width = outputWidth,
                height = outputHeight,
                sourceFormat = sourceFormat,
                captureResult = captureResult,
                characteristics = characteristics,
                calibration = physicalNoiseCalibration
            )
            SingleRaw16Frame(
                lensId = lensId,
                source = if (sourceFormat == ImageFormat.RAW10) RawInputSource.RAW10 else RawInputSource.RAW_SENSOR,
                nativeRaw16Buffer = nativeRaw16Buffer,
                width = outputWidth,
                height = outputHeight,
                captureResult = captureResult,
                characteristics = characteristics,
                cfaPattern = qualityConfig.cfaPattern,
                orientationDegrees = orientationDegrees,
                dngMergeStats = stats,
                finalCalibration = physicalNoiseCalibration,
                rawFrameInfo = finalContract,
                knownHotPixelMap = hotPixelMap,
                demosaicAfHints = demosaicAfHints,
                phoneAssistanceSensorsEnabled = phoneAssistanceSensorsEnabled,
                colorSensorReading = colorSensorReading,
                colorSensorContributionWeight = colorSensorContributionWeight
            )
        } catch (failure: Throwable) {
            nativeRaw16Buffer.close()
            throw failure
        }
    }
}
