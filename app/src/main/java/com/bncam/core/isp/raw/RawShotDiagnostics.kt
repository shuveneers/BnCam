package com.bncam.core.isp.raw

import com.bncam.core.debug.ShotLogger

internal class RawShotDiagnostics(
    private val capture: String, private val generation: String, private val camera: String,
    private val timestamp: Long, private val logger: ShotLogger?
) {
    private val group = "RAW Master"
    private val builds = mutableListOf<RawMasterLineage>()
    private fun field(key: String, value: Any?) {
        logger?.recordPipelineEvent(group, key, value?.toString() ?: "unavailable")
    }

    fun bind(frame: Raw16RenderInput, purpose: String, requested: Int, available: Int,
             eligible: List<Long>, nativeWidth: Int, nativeHeight: Int,
             hdr: Boolean = false, sources: List<String> = emptyList()): RawMasterLineage {
        val owner = frame.nativeRaw16Buffer
        val info = frame.rawFrameInfo
        val stats = frame.dngMergeStats.split(';').associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
        val count = stats["framesMerged"]?.toIntOrNull()
        val inputs = eligible.takeLast(owner.selectedInputs)
        val sensor = info.physicalCameraId ?: frame.lensId
        val id = owner.masterId
        val lineage = RawMasterLineage(capture, id, "$sensor/$generation/$timestamp", inputs,
            contributingIndices(stats, inputs.size).map(inputs::get), count, hdr && (count ?: 0) > 1,
            "${info.sourceFormat}:${frame.width}x${frame.height}:${owner.sourceCropLeft},${owner.sourceCropTop}:${info.masterStorageContract}",owner.byteCount)
        if (purpose != "DEBUG_ANCHOR") builds += lineage
        val data = linkedMapOf(
            "rawCaptureId" to capture, "rawMasterId" to id, "rawAnchorId" to lineage.anchor,
            "rawMasterPurpose" to purpose, "rawCameraId" to camera, "rawPhysicalSensorId" to sensor,
            "rawPipelineGeneration" to generation, "rawSourceFormat" to info.sourceFormat.name,
            "nativeWidth" to nativeWidth, "nativeHeight" to nativeHeight,
            "width" to frame.width, "height" to frame.height, "rowStride" to frame.width * 2,
            "cropLeft" to owner.sourceCropLeft, "cropTop" to owner.sourceCropTop,
            "cfaOriginX" to info.cfaOriginX, "cfaOriginY" to info.cfaOriginY,
            "cfa" to info.cfaName, "orientationDegrees" to frame.orientationDegrees,
            "payloadBlack" to info.payloadBlackLevels, "payloadWhite" to info.payloadWhiteLevel,
            "blackAuthority" to info.chosenBlackLevelSource, "whiteAuthority" to info.chosenWhiteLevelSource,
            "developedBlack" to info.developedRawBlackLevels, "developedWhite" to info.developedRawWhiteLevel,
            "calibrationId" to frame.finalCalibration?.base?.calibrationProfileBinding?.calibrationProfileId,
            "rawFramesRequested" to requested, "rawFramesAvailable" to available,
            "rawFramesEligible" to eligible.size, "rawMasterFrameCount" to inputs.size, "rawNativeInputsIncludingObserver" to owner.selectedInputs,
            "rawMasterContributingFrameCount" to count, "rawMasterAnchorOnly" to count?.let { it == 1 },
            "rawMasterBackend" to (stats["fusionBackend"]?.takeIf { count != 1 } ?: stats["rawUnpackBackend"]),
            "rawMasterPayloadDomain" to if (lineage.hdr) "HDR_RECONSTRUCTED" else "SENSOR_CODES",
            "rawHdrRequested" to hdr, "rawHdrApplied" to lineage.hdr,
            "rawMasterQuantization" to info.masterStorageContract, "rawSelectedIds" to inputs,
            "rawContributingSupportIds" to lineage.contributingSupports,
            "rawInputTimestampExposureNsIso" to sources.takeLast(owner.selectedInputs),
            "type" to "uint16", "byteOrder" to "little", "normalized" to false,
            "stage" to if (count == 1) "canonical_anchor" else "computational_master"
        )
        val label = "$group $purpose $id"
        if (logger != null) {
            data.forEach { (k,v) -> logger.recordPipelineEvent(label,k,v?.toString() ?: "unavailable") }
            stats.filterKeys { it.startsWith("raw") || it.startsWith("vulkan") }.forEach { (k,v) ->
                logger.recordPipelineEvent(label,k,v)
            }
        }
        owner.spatialMap?.takeIf { it.isNotBlank() }?.let {
            logger?.recordPipelineEvent(label,"rawSpatialMap16x12",it)
        }
        com.bncam.core.debug.exportRawMaster(owner, data, stats)
        return lineage
    }

    fun rendered(frame: Raw16RenderInput, isp: String) {
        field("rawRenderedMasterId",frame.nativeRaw16Buffer.masterId)
        field("rawResidentOutputReused",isp.contains("rawResidentEntryUsed=true"))
        field("rawJpegInputVariant",isp.substringAfter("rawJpegInputVariant=","unavailable").substringBefore(';'))
        field("rawMasterIntegrityVerified",frame.nativeRaw16Buffer.integrityVerified)
        field("rawMasterPayloadPreserved",if (frame.nativeRaw16Buffer.integrityFailed) "false" else if (frame.nativeRaw16Buffer.integrityVerified) "true" else "unverified")
    }

    fun outputs(jpeg: RawMasterLineage?, dng: RawMasterLineage?) {
        field("rawCaptureId",capture)
        field("rawJpegMasterId",jpeg?.id)
        field("rawDngMasterId",dng?.id)
        field("rawMasterShared",jpeg != null && jpeg.id == dng?.id)
        val comparison = jpeg?.comparison(dng) ?: "NOT_COMPARABLE"
        val equal = comparison == "INDEPENDENT_MASTER" && jpeg != null && dng != null &&
            com.bncam.core.debug.exportedMastersEqual(jpeg, dng)
        field("rawMasterComparisonStatus",if (equal) "EQUIVALENT_SENSOR_PAYLOAD" else comparison)
        field("rawDngMasterKind",when (dng?.contributing) {
            null -> "UNKNOWN"
            1 -> "ANCHOR_ONLY_DNG"
            else -> "FUSED_DNG"
        })
        field("rawDuplicateMasterBuildCount",builds.size - builds.distinctBy { it.copy(id = "") }.size)
    }
}
