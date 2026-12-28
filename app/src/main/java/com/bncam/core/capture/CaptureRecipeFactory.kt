package com.bncam.core.capture

import com.bncam.core.engine.CaptureStrategy
import com.bncam.core.quality.RenderQualityConfig
import com.bncam.core.tracing.StableJson
import com.bncam.core.runners.resolveBias
import com.bncam.data.settings.CaptureSettingKeys
import com.bncam.data.settings.SettingsRepository
import java.security.MessageDigest
import kotlinx.coroutines.flow.first

data class CaptureRecipeRequest(
    val applicationVersion: String,
    val profileId: String,
    val profileDefaultName: String,
    val captureStrategy: CaptureStrategy,
    val frameSourceFormat: Int,
    val frameOrigin: FrameOrigin,
    val outputPolicy: OutputPolicy,
    val logicalCameraId: String,
    val physicalCameraId: String?,
    val lensId: String,
    val pipelineGenerationId: Int,
    val runtimeSafeWarmBufferCapacity: Int,
    val thermalState: String,
    val captureTimestampEpochMs: Long,
    val capabilityResolutions: List<CapabilityResolutionRecord>,
    val computationalHdrRequested: Boolean = false,
    val computationalHdrRouteEnabled: Boolean = false,
    val computationalHdrResolutionReason: String = "not_requested",
    val requestedFrameCountOverride: Int? = null
)

object CaptureRecipeFactory {
    suspend fun create(
        repository: SettingsRepository,
        request: CaptureRecipeRequest
    ): CaptureRecipe {
        val captureMode = CaptureMode.from(request.captureStrategy)
        val hdrEnhancedFrameSetting = if (request.captureStrategy == CaptureStrategy.HDR_ENHANCED) {
            repository.hdrEnhancedFrameSettingFlow.first()
        } else {
            "Auto"
        }
        val requestedFrameCount = when {
            request.captureStrategy == CaptureStrategy.HDR_ENHANCED ->
                hdrEnhancedFrameSetting.toIntOrNull()?.takeIf { it > 0 } ?: 15
            request.computationalHdrRouteEnabled -> 3
            captureMode == CaptureMode.SINGLE -> 3
            request.requestedFrameCountOverride != null ->
                request.requestedFrameCountOverride.coerceAtLeast(1)
            else -> requestedMultiFrameCount(repository, request.profileId, request.frameOrigin)
        }
        val requestedDngMasterFrameCount =
            requestedDngMasterFrameCount(
                repository = repository,
                origin = request.frameOrigin,
                captureMode = captureMode,
                outputPolicy = request.outputPolicy,
                computationalHdrRouteEnabled = request.computationalHdrRouteEnabled
            )
        val warmResolution = FrameCapacityPolicy.resolveWarmBuffer(
            origin = request.frameOrigin,
            runtimeSafeMaximum = request.runtimeSafeWarmBufferCapacity,
            captureMode = captureMode
        )
        val candidateResolution = FrameCapacityPolicy.resolveSelectableCandidates(
            origin = request.frameOrigin,
            captureMode = captureMode,
            requestedValue = requestedFrameCount,
            runtimeSafeMaximum = warmResolution.effectiveValue
        )
        val processingResolution = FrameCapacityPolicy.resolveProcessingFrames(
            origin = request.frameOrigin,
            captureMode = captureMode,
            requestedValue = requestedFrameCount,
            runtimeSafeMaximum = warmResolution.effectiveValue
        )
        val dngResolution = FrameCapacityPolicy.resolveDngMasterFrames(
            origin = request.frameOrigin,
            captureMode = captureMode,
            requestedValue = requestedDngMasterFrameCount,
            runtimeSafeMaximum = warmResolution.effectiveValue,
            outputPolicy = request.outputPolicy
        )
        val dngSource = DngSourceResolver.planned(
            outputPolicy = request.outputPolicy,
            captureMode = captureMode,
            effectiveDngMasterFrameCount = dngResolution.effectiveValue
        )

        val profileName =
            repository.getProfileNameFlow(request.profileId, request.profileDefaultName).first()
        val phoneSensors = repository.phoneAssistanceSensorsFlow.first()
        val requestedAlignment = MultiFrameAlignmentRegistry.AUTO.id
        val requestedFusion = MultiFrameFusionRegistry.AUTO.id
        val alignment = if (captureMode == CaptureMode.MULTI) {
            MultiFrameAlignmentRegistry.resolve(requestedAlignment, request.frameOrigin)
        } else {
            notApplicableMethod("not_applicable_single_frame")
        }
        val fusion = if (request.captureStrategy == CaptureStrategy.HDR_ENHANCED) {
            MethodResolution(
                requestedId = MultiFrameFusionRegistry.HDR_ENHANCED_TEMPORAL.id,
                requestedAvailability = MultiFrameFusionRegistry.HDR_ENHANCED_TEMPORAL.availability,
                supported = request.frameOrigin != FrameOrigin.YUV,
                resolvedId = MultiFrameFusionRegistry.HDR_ENHANCED_TEMPORAL.id,
                fallback = false,
                reason = "hdr_enhanced_deliberate_raw_temporal_stack"
            )
        } else if (request.computationalHdrRouteEnabled) {
            MethodResolution(
                requestedId = MultiFrameFusionRegistry.BRACKETED_HDR.id,
                requestedAvailability = MultiFrameFusionRegistry.BRACKETED_HDR.availability,
                supported = true,
                resolvedId = MultiFrameFusionRegistry.BRACKETED_HDR.id,
                fallback = false,
                reason = "legacy_computational_hdr_route"
            )
        } else if (captureMode == CaptureMode.MULTI) {
            MultiFrameFusionRegistry.resolve(requestedFusion, request.frameOrigin)
        } else {
            MethodResolution(
                requestedId = "anchor_only",
                requestedAvailability = MethodAvailability.IMPLEMENTED,
                supported = true,
                resolvedId = MultiFrameFusionRegistry.ANCHOR_ONLY.id,
                fallback = false,
                reason = "single_frame_has_no_multi_frame_fusion"
            )
        }
        val lensHardware = repository.readLensHardwareSettingsSnapshot(request.lensId)
        val renderPreferences = RenderQualityConfig.snapshotPreferences(
            repo = repository,
            profileId = request.profileId,
            frameSourceFormat = request.frameSourceFormat,
            captureMode = request.captureStrategy
        )
        val demosaicSelection = renderPreferences.demosaic
        val demosaic = MethodResolution(
            requestedId = demosaicSelection.requestedMode.displayName,
            requestedAvailability = MethodAvailability.IMPLEMENTED,
            supported = true,
            resolvedId = demosaicSelection.resolvedDebugName,
            fallback = demosaicSelection.fallbackOccurred,
            reason = if (demosaicSelection.fallbackOccurred) {
                demosaicSelection.fallbackReason
            } else {
                demosaicSelection.resolveReason
            }
        )
        val exposureStrategy = "Auto" // Acquisition owns exposure. No separate fusion EV preference.
        val captureExposurePreferences = CaptureExposurePreferences.fromPersisted(
            priorityMode = null,
            shutterMultiplier = 1f,
            isoMultiplier = 1f,
            captureEvBias = repository.getProfileFloat(
                request.profileId, CaptureSettingKeys.CAPTURE_EV_BIAS, 0.0f
            ).first(),
            shotBiasExposure = repository.getProfileString(
                request.profileId, CaptureSettingKeys.SHOT_BIAS_EXPOSURE, "Auto"
            ).first(),
            exposureMode = repository.exposureControlFlow.first().name,
                maxFrameExposure = repository.getProfileString(
                request.profileId, CaptureSettingKeys.SHOT_BIAS_MAX_FRAME_EXPOSURE, "Max exposure time"
            ).first()
        )

        val rawPreferences = if (request.frameOrigin != FrameOrigin.YUV)
            repository.rawSelectionSnapshot(request.profileId) else null
        val executionSettings = CaptureExecutionSettings(
            profileName = profileName,
            cameraSoundEnabled = repository.cameraSoundsFlow.first(),
            flashMode = repository.flashModeFlow.first(),
            opticalStabilization = repository.opticalStabilizationFlow.first(),
            hotPixelMode = repository.hotPixelModeFlow.first(),
            noiseReductionHint = repository.noiseReductionHintFlow.first(),
            edgeModeHint = repository.edgeModeHintFlow.first(),
            tonemapHint = repository.tonemapHintFlow.first(),
            antiBanding = repository.antiBandingFlow.first(),
            debug = CaptureDebugSettings(
                shotLoggingEnabled = repository.enableShotLoggerFlow.first(),
                saveLocationData = repository.saveLocationDataFlow.first(),
                logSummary = repository.logSummaryFlow.first(),
                logActiveMode = repository.logActiveModeFlow.first(),
                logProfileSettings = repository.logProfileSettingsFlow.first(),
                logFrameAnalysis = repository.logFrameAnalysisFlow.first(),
                logWarnings = repository.logWarningsFlow.first(),
                logPipelineDebug = repository.logPipelineDebugFlow.first(),
                logVendorInjection = repository.logVendorInjectionFlow.first()
            ),
            output = CaptureOutputSettings(
                photoPrefix = repository.photoPrefixFlow.first(),
                saveLocation = repository.saveLocationFlow.first(),
                mirrorFrontPreview = repository.mirrorFrontPreviewFlow.first(),
                watermarkEnabled = repository.watermarkEnabledFlow.first(),
                watermarkStyle = repository.watermarkStyleFlow.first(),
                watermarkSignature = repository.watermarkSignatureFlow.first(),
                watermarkAuthor = repository.watermarkAddAuthorTopRightFlow.first(),
                exifSaveSignature = repository.exifSaveSignatureFlow.first(),
                exifExtraData = repository.exifExtraDataFlow.first()
            ),
            selection = CaptureSelectionSettings(
                basePosition = "Auto",
                baseCandidateCount = requestedFrameCount,
                baseIncludeInMerge = true,
                baseBias = rawPreferences?.baseBias ?: if (captureMode == CaptureMode.SINGLE) "Overall Best Score" else "Auto",
                baseTemporalBias = 0f,
                selectionRequestedFrames = 5,
                frameBias = rawPreferences?.frameBias ?: "Auto",
                acceptAll = false,
                rejectDuplicates = true,
                useAlignableOnly = true,
                discardFirst = true,
                preferRecent = rawPreferences?.preferRecent ?: false,
                ignoreStale = rawPreferences?.ignoreStale ?: true,
                focusSelection = rawPreferences?.focusSelection ?: true
            ),
            merge = CaptureMergeSettings(
                subPixel = true,
                linearInterpolation = true,
                strictness = 0.8f,
                maximumShiftPixels = 150
            ),
            lensHardwareSettings = lensHardware,
            renderPreferences = renderPreferences,
            captureExposurePreferences = captureExposurePreferences
        )

        val warmRaw = rawPreferences != null && !request.computationalHdrRouteEnabled &&
            request.captureStrategy != CaptureStrategy.HDR_ENHANCED
        val frameSelection = if (warmRaw) FrameSelectionRegistry.raw(executionSettings.selection.resolveBias().effectiveBiasLabel)
            else FrameSelectionRegistry.resolvedFor(captureMode)
        val anchorSelection = if (warmRaw) AnchorSelectionRegistry.WEIGHTED_QUALITY
            else AnchorSelectionRegistry.resolvedFor(captureMode)
        val profileHash = sha256(
            StableJson.encode(
                linkedMapOf(
                    "profileId" to request.profileId,
                    "profileName" to profileName,
                    "rawSelection" to rawPreferences?.toString(),
                    "frameOrigin" to request.frameOrigin.name,
                    "captureMode" to captureMode.name,
                    "outputPolicy" to request.outputPolicy.name,
                    "requestedFrameCount" to requestedFrameCount,
                    "requestedAlignment" to requestedAlignment,
                    "requestedFusion" to requestedFusion,
                    "exposureStrategy" to exposureStrategy,
                    "captureExposurePreferences" to captureExposurePreferences.debugMap(),
                    "computationalHdrRequested" to request.computationalHdrRequested,
                    "computationalHdrRouteEnabled" to request.computationalHdrRouteEnabled,
                    "computationalHdrResolutionReason" to request.computationalHdrResolutionReason,
                    "renderPreferences" to renderPreferences.profileVersionMap(),
                    "lensHardwareFingerprint" to lensHardware.fingerprint()
                )
            )
        )

        return CaptureRecipe.create(
            CaptureRecipeInput(
                applicationVersion = request.applicationVersion,
                activeProfileIdentifier = request.profileId,
                profileVersionHash = profileHash,
                logicalCameraId = request.logicalCameraId,
                physicalCameraId = request.physicalCameraId,
                lensIdentifier = request.lensId,
                frameSource = request.frameOrigin,
                captureMode = captureMode,
                outputPolicy = request.outputPolicy,
                pipelineGenerationId = request.pipelineGenerationId,
                requestedFrameCount = requestedFrameCount,
                warmBufferResolution = warmResolution,
                candidateCountResolution = candidateResolution,
                processingFrameResolution = processingResolution,
                dngMasterFrameResolution = dngResolution,
                dngSource = dngSource,
                frameSelectionMethod = frameSelection.asResolution(),
                anchorSelectionMethod = anchorSelection.asResolution(),
                alignmentMethod = alignment,
                fusionMethod = fusion,
                demosaicMethod = demosaic,
                exposureStrategy = exposureStrategy,
                computationalHdrRequested = request.computationalHdrRequested,
                computationalHdrRouteEnabled = request.computationalHdrRouteEnabled,
                computationalHdrResolutionReason = request.computationalHdrResolutionReason,
                hdrEnhancedFrameSetting = hdrEnhancedFrameSetting,
                phoneAssistanceSensorsEnabled = phoneSensors,
                computeBackendId =
                    com.bncam.core.compute.ComputeBackendRegistry
                        .activeCaptureBackend()
                        .id,
                hardwareOverrideFingerprint = lensHardware.fingerprint(),
                thermalState = request.thermalState,
                captureTimestampEpochMs = request.captureTimestampEpochMs,
                capabilityResolutions = request.capabilityResolutions.toList(),
                executionSettings = executionSettings
            )
        )
    }

    private suspend fun requestedMultiFrameCount(
        repository: SettingsRepository,
        profileId: String,
        origin: FrameOrigin
    ): Int {
        return when (origin) {
            FrameOrigin.YUV -> repository.getProfileMultiFrameFusionFramesYuvFlow(profileId)
            FrameOrigin.RAW10 -> repository.getProfileMultiFrameFusionFramesRaw10Flow(profileId)
            FrameOrigin.RAW_SENSOR -> repository.getProfileMultiFrameFusionFramesRawSensorFlow(profileId)
        }.first()
    }

    private suspend fun requestedDngMasterFrameCount(
        repository: SettingsRepository,
        origin: FrameOrigin,
        captureMode: CaptureMode,
        outputPolicy: OutputPolicy,
        computationalHdrRouteEnabled: Boolean = false
    ): Int {
        if (!outputPolicy.producesRaw || origin == FrameOrigin.YUV) return 0
        if (computationalHdrRouteEnabled || captureMode == CaptureMode.SINGLE) return 1
        val outputDng = repository.getOutputModeSettingsFlow().first().getConfigForOutputPolicy(outputPolicy)
        if (outputDng.dngSourcePolicy == com.bncam.data.settings.DngSourcePolicy.ANCHOR_RAW) return 1
        return outputDng.dngMasterFrameCount.coerceIn(1, FrameCapacityPolicy.maximumDngMasterFrames(origin))
    }

    private fun MultiFrameAlgorithmDescriptor.asResolution() = MethodResolution(
        requestedId = id,
        requestedAvailability = availability,
        supported = true,
        resolvedId = id,
        fallback = false,
        reason = "current_capture_execution"
    )

    private fun notApplicableMethod(reason: String) = MethodResolution(
        requestedId = "not_applicable",
        requestedAvailability = null,
        supported = true,
        resolvedId = "not_applicable",
        fallback = false,
        reason = reason
    )

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

data class RawSelectionPreferences(
    val baseBias: String, val frameBias: String, val preferRecent: Boolean,
    val ignoreStale: Boolean, val focusSelection: Boolean
)
