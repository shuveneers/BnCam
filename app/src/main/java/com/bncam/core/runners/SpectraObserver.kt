package com.bncam.core.runners

import com.bncam.core.buffer.FrameRingBuffer
import com.bncam.core.buffer.NearZslEligibilityPolicy
import com.bncam.core.buffer.ZslFramePair
import com.bncam.core.capture.CaptureSelectionSettings
import com.bncam.core.debug.CapturePerformanceTracker
import com.bncam.core.debug.ShotLogger
import com.bncam.core.isp.raw.Raw16RenderInput

internal fun recordRawSelection(
    decision: RawShutterDecision?, frame: ZslFramePair, elapsedShutter: Long?, exact: Boolean,
    settings: CaptureSelectionSettings, tracker: CapturePerformanceTracker, logger: ShotLogger?
) {
    if (decision != null) return decision.record(tracker, logger)
    val authority = if (exact) "exact_request" else "admission_fallback"
    mapOf(
        "rawSelectionMode" to authority, "rawAnchorSelectedBy" to authority,
        "rawAnchorSelectionReason" to authority, "rawExactAnchorRequired" to exact,
        "rawAnchorFrameVersion" to frame.frameVersion, "rawAnchorTimestampNs" to frame.timestamp,
        "rawAnchorAgeAtShutterMs" to elapsedShutter?.let { NearZslEligibilityPolicy.ageMs(frame, it) },
        "rawAgeReference" to if (frame.sensorTimestampComparableToElapsedRealtime) "exposure_end" else "pair_completion",
        "rawCandidatePoolSize" to 1, "rawEligibleCandidateCount" to 1,
        "rawQualityEvaluatedCandidateCount" to 0, "rawSelectionPreferenceApplied" to false,
        "rawSelectionPreferenceRequested" to settings.resolveBias().effectiveBiasLabel,
        "rawSelectionPreferenceEffective" to authority,
        "candidateLeaseCount" to 0, "candidateLeaseReleaseCount" to 0, "candidateLeaseOutstandingCount" to 0
    ).forEach { (k,v) ->
        tracker.setMetric(k,v)
        logger?.recordPipelineEvent("RAW selection", k, v?.toString() ?: "unavailable")
    }
}

/** Source pixels always belong to the independently pinned anchor. */
internal object SpectraObserver {
    inline fun <T> withObserver(
        ring: FrameRingBuffer, anchor: ZslFramePair, requested: Boolean, enabled: Boolean,
        tracker: CapturePerformanceTracker?, logger: ShotLogger?,
        crossinline domainOf: (ZslFramePair) -> RawFrameDomain? = { RawFrameDomain.from(it) },
        render: (ZslFramePair?, () -> Unit) -> T
    ): T {
        val metric = { key: String, value: Any ->
            tracker?.setMetric("spectraObserver$key", value)
            logger?.recordPipelineEvent("SPECTRA observer", key, value.toString())
        }
        metric("Requested", requested)
        val domain = if (requested && enabled) runCatching { domainOf(anchor) }.getOrNull() else null
        val leases = if (domain?.repeating == true) ring.leaseWarmWindow(
            0L, domain.generation, domain.format, RawShutterSelection.LIMIT,
            domain.version, domain.epoch, domain.timestamp
        ) else emptyList()
        try {
            var reason = when {
                !requested -> "disabled"
                !enabled -> "exact_request_or_no_model"
                domain?.repeating != true -> "anchor_provenance"
                else -> "no_matching_pair"
            }
            val eligible = leases.mapNotNull { c ->
                val key = runCatching { domainOf(c.frame) }.getOrNull()
                val reject = if (key == null || domain == null) "metadata" else domain.rejection(key, true)
                if (reject != null || !ring.stillCurrent(c)) {
                    reason = reject ?: "retired"
                    null
                } else c to checkNotNull(key)
            }
            val selected = eligible.firstOrNull()
            val observer = selected?.first
            leases.forEach { if (it !== observer) it.lease.release() }
            metric("EligibleCount", eligible.size)
            metric("Available", selected != null)
            metric("Leased", observer != null)
            if (selected == null || domain == null) metric("RejectReason", reason)
            else {
                val key = selected.second
                metric("TimestampDeltaMs", (key.timestamp - domain.timestamp) / 1e6)
                metric("ExposureRatio", key.exposure.toDouble() / domain.exposure)
                metric("IsoRatio", key.iso.toDouble() / domain.iso)
            }
            return render(observer?.frame) { observer?.lease?.release() }
        } finally {
            leases.forEach { it.lease.release() }
            metric("LeaseCount", leases.size)
            metric("LeaseReleaseCount", leases.count { it.lease.closed })
        }
    }

    fun recordNative(input: Raw16RenderInput, tracker: CapturePerformanceTracker, logger: ShotLogger?) {
        val fields = input.dngMergeStats.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        fun metric(key: String, value: Any?) {
            tracker.setMetric(key, value)
            logger?.recordPipelineEvent("SPECTRA observer", key, value?.toString() ?: "unavailable")
        }
        val executed = fields["spectraTemporalVulkanSucceededPairs"]?.toIntOrNull()?.let { it > 0 }
        val accepted = fields["spectraAcceptedFramePairs"]?.toIntOrNull()?.let { it > 0 }
        metric("spectraObserverExecuted", executed)
        metric("spectraObserverAccepted", accepted)
        if (executed == true) metric("spectraObserverAnalysisMs", fields["rawMultiFrameObserverGpuMs"])
        if (accepted == true) metric("spectraObserverConfidence", fields["spectraObserverConfidence"])
        fields["observerRejectReason"]?.takeUnless { it == "none" }?.let { metric("spectraObserverRejectReason", it) }
        metric("spectraObserverPixelsFused", fields["supportAccepted"]?.toIntOrNull()?.let { it > 0 })
        metric("singleFrameActualImageFrameCount", fields["framesMerged"]?.toIntOrNull())
        metric("singleFrameAnchorPayloadPreserved", fields["singleFrameAnchorPayloadPreserved"])
    }
}
