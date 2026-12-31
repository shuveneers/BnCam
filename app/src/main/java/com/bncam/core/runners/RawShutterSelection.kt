package com.bncam.core.runners

import com.bncam.core.buffer.FrameRingBuffer
import com.bncam.core.buffer.FrameRingBuffer.LeasedCandidate
import com.bncam.core.buffer.NearZslEligibilityPolicy
import com.bncam.core.capture.*
import com.bncam.core.debug.CapturePerformanceTracker
import com.bncam.core.debug.ShotLogger
import com.bncam.core.engine.FocusCaptureContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal fun CaptureSelectionSettings.resolveBias() =
    SingleFrameSelectionSettingsResolver.resolve(baseBias, frameBias, acceptAll, useAlignableOnly, preferRecent)

/** Only the winner remains referenced after the temporary leases are closed. */
class RawShutterDecision internal constructor(
    internal val result: FrameSelectionResult,
    internal val analysis: AnalysisWrapper,
    internal val metrics: Map<String, Any?>,
    internal val selectedDomain: RawFrameDomain,
    private val comparison: String?
) {
    internal fun record(tracker: CapturePerformanceTracker, logger: ShotLogger?) {
        metrics.forEach { (k,v) ->
            tracker.setMetric(k,v)
            logger?.recordPipelineEvent("RAW selection", k, v?.toString() ?: "unavailable")
        }
        comparison?.let { logger?.recordPipelineEvent("RAW selection", "candidates", it) }
    }
}

internal object RawShutterSelection {
    const val LIMIT = ShutterCandidateCollectionPolicy.MAX_CANDIDATES
    private const val WINDOW = ShutterCandidateFreshnessPolicy.GENUINE_NEAR_ZSL_WINDOW_MS

    // The full rolling-exposure end defines admission. At UNKNOWN clock origins, pair
    // completion proves pre-shutter delivery, while sensor-to-sensor spacing still limits drift.
    fun nearby(age: Double, referenceAge: Double, deltaNs: Long): Boolean =
        age in 0.0..WINDOW && referenceAge in 0.0..WINDOW &&
            kotlin.math.abs(deltaNs) <= WINDOW * 1_000_000.0

    fun canCompare(warm: Boolean, repeating: Boolean, exact: Boolean, degraded: Boolean) =
        warm && repeating && !exact && !degraded

    // Confidence in softness is evidence against sharp focus. An indeterminate
    // or noise-dominated sample carries no directional information.
    fun focusEvidence(metrics: com.bncam.core.quality.FocusMetrics?): Double? {
        val m = metrics ?: return null
        if (m.isNoiseDominated || m.focusConfidence !in 0f..1f || !m.focusScore.isFinite()) return null
        return when (m.confidenceState) {
            com.bncam.core.quality.FocusConfidenceState.CONFIDENT_SHARP -> m.focusConfidence.toDouble()
            com.bncam.core.quality.FocusConfidenceState.CONFIDENT_SOFT -> -m.focusConfidence.toDouble()
            else -> null
        }
    }

    private data class Input(
        val owned: LeasedCandidate, val key: RawFrameDomain, val age: Double,
        val role: ZslCaptureCandidateEvidence
    )

    /** Caller owns the admission pin. On success ownership moves to the returned winner.
     * Additional leases never escape on cancellation, generation changes or native errors. */
    suspend fun choose(
        ring: FrameRingBuffer, pinned: LeasedCandidate, shutterNs: Long,
        settings: CaptureSelectionSettings, context: FocusCaptureContext, logging: Boolean,
        role: (LeasedCandidate, Double) -> ZslCaptureCandidateEvidence,
        domainOf: (com.bncam.core.buffer.ZslFramePair) -> RawFrameDomain? = { RawFrameDomain.from(it, quality = true) },
        measure: (RawFrameDomain, com.bncam.core.buffer.ZslFramePair) -> com.bncam.core.engine.FrameCandidatePixelMetrics =
            { domain, pair -> domain.sample(pair) },
        motionContext: RawMotionContext? = null
    ): Pair<LeasedCandidate, RawShutterDecision?> {
        val start = System.nanoTime()
        fun trustedDomain(frame: com.bncam.core.buffer.ZslFramePair): RawFrameDomain? = try {
            domainOf(frame)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: RuntimeException) {
            null
        }
        val key = trustedDomain(pinned.frame) ?: return pinned to null
        val age = NearZslEligibilityPolicy.ageMs(pinned.frame, shutterNs) ?: return pinned to null
        if (!key.repeating || age !in 0.0..WINDOW) return pinned to null
        val extras = ring.leaseWarmWindow(shutterNs, key.generation, key.format, LIMIT - 1, key.version, key.epoch)
        var keep: LeasedCandidate? = null
        try {
            val pool = listOf(pinned) + extras
            val rejected = mutableMapOf<Long,String>()
            val inputs = pool.mapNotNull { c ->
                val domain = if (c === pinned) key else trustedDomain(c.frame)
                val ageMs = NearZslEligibilityPolicy.ageMs(c.frame, shutterNs)
                val reason = when {
                    domain == null -> "provenance_or_geometry"
                    ageMs == null || !nearby(ageMs, age, c.timestampNs - key.timestamp) -> "outside_window"
                    c === pinned -> null
                    else -> key.rejection(domain, observer = false)
                }
                if (reason != null) {
                    rejected[c.frameVersion] = reason
                    null
                } else Input(c, checkNotNull(domain), checkNotNull(ageMs), role(c, ageMs))
            }
            val safe = ZslCaptureCandidateRolePolicy.selectBest(inputs.map { it.role }) ?: return pinned to null
            val usable = inputs.filter {
                // Keep all candidates in the best available tier. If AF/AE has not settled
                // anywhere, measured quality can still distinguish two transitional frames.
                val ok = it.role.state == safe.state
                if (!ok) rejected[it.key.version] = it.role.reason()
                ok
            }.sortedWith(compareBy<Input> { it.age }.thenByDescending { it.key.version })
            val bias = settings.resolveBias()
            val analysisStart = System.nanoTime()
            val samples = coroutineScope {
                usable.map { input ->
                    async(Dispatchers.Default) {
                        val frame = input.owned.frame
                        frame.qualityEvidence.read(input.key) {
                            try {
                                measure(input.key, frame)
                            } catch (cancel: kotlinx.coroutines.CancellationException) {
                                throw cancel
                            } catch (_: RuntimeException) {
                                com.bncam.core.engine.FrameCandidatePixelMetrics(false, 0.0, 0.0,
                                    0.0, 0.0, 0.0, 0.0, "sample_unavailable")
                            }
                        }
                    }
                }.awaitAll()
            }
            val analysisMs = (System.nanoTime() - analysisStart) / 1e6
            val referenceProduct = usable.first().key.run { exposure.toDouble() * iso }
            val target = ring.selectionExposureConstraintSnapshot().takeIf {
                it.active && it.pipelineGeneration == key.generation && it.expectedFormat == key.format
            }
            val targetProduct = target?.requestedExposureTargetNs?.toDouble()?.let { ns ->
                target.requestedIsoTarget?.let { ns * it }
            }
            val intent = targetProduct ?: usable.first().key.analysis?.requestedProduct ?: referenceProduct
            val candidates = usable.mapIndexed { i, input ->
                val p = input.owned.frame
                val m = checkNotNull(p.sensorMetadataSnapshot)
                val sample = samples[i].first
                val motion = FrameMotionScorer.score(input.key.exposure, null, m.lensState, m.afState)
                val product = input.key.exposure.toDouble() * input.key.iso
                val assessment = sample.pixels.raw?.takeIf { sample.valid }?.let { raw ->
                    val region = raw.region(settings.focusSelection, context.reliableTrackedSubject)
                    val shake = motionContext?.project(p.sensorTimestampComparableToElapsedRealtime,
                        input.key.timestamp, input.key.exposure, m.rollingShutterSkewNs, m.focalLengthMm?.toDouble(),
                        p.rawGeometry?.stream?.pixelArrayRect?.width() ?: 0, m.oisMode)
                    val patches = if (i == 0) null else samples.first().first.pixels.raw?.let { first ->
                        if (first.domain.roi == raw.domain.roi) first.compare(raw, product / referenceProduct) else null
                    }
                    RawAssessment(raw, region, shake, motion.score, patches)
                }
                val focus = p.measuredFocus?.takeIf { it.timestamp == input.key.timestamp && it.focusConfidence in 0f..1f }
                val measured = focusEvidence(focus)
                val roi = measured != null && focus?.subjectRoiUsed == true && focus.afRegion != null &&
                    p.requestProvenance?.snapshot?.focusOwner?.startsWith("TRACK_") == true
                HeuristicCandidate(p, i, input.key.timestamp, -input.age,
                    assessment?.region?.sharpness ?: sample.pixels.sharpnessScore,
                    assessment?.motion ?: motion.score, motion.exposureDurationScore,
                    assessment?.source ?: motion.diagnosticSummary(),
                    assessment?.let { it.raw.exposure(it.region, product, intent) } ?: sample.pixels.exposureScore,
                    (1.0 - input.age / WINDOW).coerceIn(0.0, 1.0),
                    assessment?.let { it.raw.clipping(it.region) } ?: sample.pixels.clippingScore,
                    input.role.state == ZslCaptureCandidateState.USABLE, true,
                    m.aeState ?: -1, m.awbState ?: -1, m.afState ?: -1,
                    input.key.exposure.toDouble() * input.key.iso,
                    measured, roi, sample.valid, assessment)
            }
            val ranking = FrameSelectionEngine.selectBestCandidate(candidates, WINDOW, rawShutter = true,
                nearZslFocusSelectionEnabled = settings.focusSelection, focusCaptureContext = context, settings = bias).copy(exposureReference = intent)
            val chosen = ranking.selected.candidate
            val first = candidates.first()
            val winner = usable[chosen.index].owned
            val sample = samples[chosen.index].first
            val pixels = sample.pixels
            val fallback = when {
                candidates.size == 1 -> "only_one_usable"
                !first.validPixels -> "missing_reference_pixels"
                candidates.count { it.validPixels } < 2 -> "insufficient_pixels"
                else -> null
            }
            val transitional = safe.state == ZslCaptureCandidateState.TRANSITIONING
            val reason = fallback ?: when {
                bias.effectiveBias == SingleFrameSelectionBias.RECENCY -> "nearest_usable"
                chosen === first && ranking.selected.comparison == null -> "no_weighted_gain_over_nearest"
                else -> ranking.anchorSelectionReason
            }
            val scores = ranking.ranked.associateBy { it.candidate.frame.frameVersion }
            val comparison = if (logging) pool.joinToString("\n", prefix = "\n") { c ->
                val score = scores[c.frameVersion]
                val why = rejected[c.frameVersion] ?: when {
                    c === winner -> "selected"
                    score?.candidate?.validPixels != true -> "invalid_pixels"
                    fallback != null -> fallback
                    bias.effectiveBias == SingleFrameSelectionBias.RECENCY -> "older"
                    score.comparison?.reason == "positive_margin" -> "lower_margin"
                    else -> score.comparison?.reason ?: "lower_score_or_tie"
                }
                val candidate = score?.candidate
                val photo = candidate?.quality
                val cost = score?.comparison
                "v=${c.frameVersion} ts=${c.timestampNs} ageMs=${score?.candidateAgeAbsMs} score=${score?.overallScore} $why " +
                    if (photo == null) "sharp=${candidate?.takeIf { it.validPixels }?.sharpnessScore}" else
                    "expNs=${c.frame.sensorMetadataSnapshot?.exposureTimeNs} iso=${c.frame.sensorMetadataSnapshot?.sensitivityIso} " +
                    "sharp=${candidate.sharpnessScore} focus=${candidate.measuredFocus} af=${candidate.focusState} " +
                    "lens=${c.frame.sensorMetadataSnapshot?.lensState} motion=${candidate.motionScore} " +
                    "ev=${candidate.evScore} clipPenalty=${1-candidate.clippingScore} " +
                    "weightedGain=${cost?.advantage} temporal=${cost?.temporal} required=${cost?.required} " +
                    "terms=${cost?.contributions} ${photo.describe()} ${photo.raw.describe()}"
            } else null
            val reference = scores.getValue(first.frame.frameVersion)
            val cost = ranking.selected.comparison
            val alternative = ranking.ranked.firstOrNull { it.candidate !== chosen && it.candidate !== first }?.comparison
            val metrics = linkedMapOf<String, Any?>(
                "rawExposureIntentProduct" to intent,
                "rawExposureIntentSource" to when {
                    targetProduct != null -> "selection_constraint"
                    usable.first().key.analysis?.requestedProduct != null -> "sensor_request"
                    else -> "nearest_realized"
                },
                "rawScoreBasis" to if (cost != null) "margin_vs_nearest" else "legacy_or_unavailable",
                "rawNewestEligibleScore" to reference.overallScore,
                "rawSelectedScore" to ranking.selected.overallScore,
                "rawSelectedNoiseSource" to chosen.quality?.raw?.source,
                "rawSelectedMotionSource" to chosen.quality?.source,
                "rawSelectedGyroPathPx" to chosen.quality?.shake?.pathPixels,
                "rawSelectedQualityAdvantage" to cost?.advantage,
                "rawSelectedTemporalCost" to cost?.temporal,
                "rawMinimumRequiredAdvantage" to (if (chosen === first) alternative else cost)?.required,
                "rawBestAlternativeQualityAdvantage" to alternative?.advantage,
                "rawDominantFactor" to if (chosen === first) reason else cost?.dominant,
                "rawAlternativeRejectionReason" to (if (alternative?.reason == "positive_margin") "lower_margin" else alternative?.reason),
                "rawQualityMeasurementConfidence" to cost?.confidence,
                "rawCandidatePoolSize" to pool.size, "rawEligibleCandidateCount" to inputs.size,
                "rawQualityEvaluatedCandidateCount" to candidates.size,
                "rawQualityEvidenceAvailableCount" to candidates.count { it.validPixels },
                "rawQualityCacheHits" to samples.count { it.second }, "rawQualityCacheMisses" to samples.count { !it.second },
                "rawQualityEvidenceSource" to pixels.source,
                "rawQualityEvidenceAgeMs" to if (sample.valid) (System.nanoTime() - sample.measuredNs) / 1e6 else null,
                "rawSelectionMode" to "bounded_pre_shutter", "rawExactAnchorRequired" to false,
                "rawSelectionPreferenceRequested" to "${settings.baseBias}/${settings.frameBias}/recent=${settings.preferRecent}",
                "rawSelectionPreferenceEffective" to bias.effectiveBiasLabel,
                "rawSelectionPreferenceApplied" to (fallback == null),
                "rawAnchorSelectedBy" to if (fallback == null) bias.effectiveBiasLabel else "temporal_fallback",
                "rawAnchorSelectionReason" to reason, "rawAnchorFrameVersion" to winner.frameVersion,
                "rawAnchorTimestampNs" to winner.timestampNs, "rawAnchorAgeAtShutterMs" to -chosen.deltaMs,
                "rawAgeReference" to if (winner.frame.sensorTimestampComparableToElapsedRealtime) "exposure_end" else "pair_completion",
                "rawNewestEligibleTimestampNs" to first.timestampNs,
                "rawNewestEligibleSharpness" to first.sharpnessScore.takeIf { first.validPixels },
                "rawSelectedSharpness" to chosen.sharpnessScore.takeIf { sample.valid },
                "rawSelectedFocusConfidence" to chosen.measuredFocus?.let { kotlin.math.abs(it) },
                "rawSelectedFocusEvidence" to chosen.measuredFocus,
                "rawSelectedTrackedRoi" to chosen.trackedRoi,
                "rawFocusSelection" to settings.focusSelection,
                "rawIgnoreStale" to settings.ignoreStale,
                "rawSelectedMotionScore" to chosen.motionScore, "rawSelectedExposureScore" to chosen.evScore.takeIf { sample.valid },
                "rawSelectedClippingScore" to chosen.clippingScore.takeIf { sample.valid },
                "rawQualityImprovementOverNewest" to (ranking.selected.overallScore - reference.overallScore).takeIf { fallback == null },
                "rawTemporalSelectionPenaltyMs" to (first.deltaMs - chosen.deltaMs),
                "rawAnchorState" to safe.state.name,
                "rawAnchorTransitionReason" to usable[chosen.index].role.reason().takeIf { transitional },
                "rawSelectionFallbackReason" to (fallback ?: "all_transitioning".takeIf { transitional }), "rawSelectionElapsedMs" to (System.nanoTime() - start) / 1e6,
                "rawCandidateAnalysisElapsedMs" to analysisMs,
                "rawControlEpoch" to key.epoch, "rawSensorId" to key.sensor.sourceId,
                "rawCandidateSampleTimeSumMs" to samples.filterNot { it.second }.sumOf { it.first.pixels.analysisTimeMs }
            )
            if (logging) {
                val raw = chosen.quality?.raw
                val stream = winner.frame.rawGeometry?.stream
                // Keep scalar evidence from before the non-winning leases are released.
                metrics["rawOldestScoredAgeMs"] = usable.last().age
                metrics["rawNewestScoredAgeMs"] = usable.first().age
                metrics["rawSelectedQualityRank"] = ranking.ranked.indexOfFirst { it.candidate === chosen } + 1
                metrics["rawStatisticsVersion"] = 4
                if (raw != null && stream != null) {
                    val n = raw[3].toInt()
                    metrics["rawStatisticsDomain"] = "native_to_linear"
                    metrics["rawStatisticsSamplingStrategy"] = "48x9x9_bayer_cells_detail"
                    if (raw.distributed) {
                        metrics["rawHighlightSamplingStrategy"] = "area_weighted_128x96_cells_local_refinement"
                        metrics["rawHighlightGlobalSampleCount"] = raw[5000].toInt()
                        metrics["rawHighlightAdaptiveSampleCount"] = raw[5001].toInt()
                        metrics["rawHighlightSamplingElapsedMs"] = raw[5010]
                        metrics["rawHighlightPartialCellFraction"] = raw[5002]
                        metrics["rawHighlightSpatialCoverage"] = raw[5008].toInt()
                        metrics["rawHighlightNearWhiteOccupiedBlockFraction"] = raw[5003]
                        metrics["rawHighlightPeakNearWhiteBlockDensity"] = raw[12]
                        metrics["rawHighlightPilotHitCells"] = raw[5004].toInt()
                        metrics["rawHighlightLocalClippedSites"] = raw[5005].toInt()
                        metrics["rawHighlightDetailPatchHits"] = raw[5011].toInt()
                        metrics["rawHighlightPresentInSamples"] = raw[5004]+raw[5005]+raw[5011] > 0
                        metrics["rawHighlightMaxStratumWeight"] = raw[5006]
                        metrics["rawHighlightEstimateUncertainty"] = raw[5007]
                        metrics["rawHighlightMeasurementConfidence"] = when {
                            raw[5007] == 0.0 -> "complete_cells"
                            raw[5004] < 5 -> "sparse_few_hits"
                            else -> "sampled_cell_scale_proxy"
                        }
                        metrics["rawHighlightEstimatedSaturationFraction"] = raw[26]
                        metrics["rawHighlightEstimatedFullCellFraction"] = raw[27]
                        for ((k, channel) in listOf("R","Gr","Gb","B").withIndex())
                            metrics["rawHighlightSaturation$channel"] = raw[28+k]
                    }
                    metrics["rawStatisticsCfaPattern"] = raw.cfa
                    metrics["rawStatisticsCfaOffsetX"] = stream.cfaPhaseX
                    metrics["rawStatisticsCfaOffsetY"] = stream.cfaPhaseY
                    metrics["rawStatisticsEffectiveCfaPattern"] = raw.cfa xor stream.cfaPhaseX xor (stream.cfaPhaseY shl 1)
                    metrics["rawStatisticsSampleBudget"] = n*4
                    metrics["rawStatisticsCoverageBalanced"] = true
                    metrics["rawStatisticsSpatialCoverage"] = raw[32].toInt()
                    metrics["rawStatisticsConfidence"] = raw.global.confidence
                    metrics["rawStatisticsNativeNearWhiteFraction"] = raw[25]
                    metrics["rawStatisticsNativeSaturationFraction"] = raw[26]
                    metrics["rawStatisticsNativeFullCellSaturation"] = raw[27]
                    for ((i, channel) in listOf("R","Gr","Gb","B").withIndex()) {
                        metrics["rawStatisticsSampleCount$channel"] = n
                        metrics["rawStatisticsNativeSaturation$channel"] = raw[28+i]
                    }
                } else metrics["rawStatisticsFallbackReason"] = "measurement_unavailable"
            }
            val analysis = AnalysisWrapper(winner.frame, chosen.sharpnessScore, chosen.evScore,
                chosen.alignabilityScore, chosen.clippingScore, pixels.lowClippedFraction,
                pixels.highClippedFraction, pixels.source, if (samples[chosen.index].second) 0.0 else pixels.analysisTimeMs)
            val decision = RawShutterDecision(ranking.copy(ranked = listOf(ranking.selected), anchorSelectionReason = reason),
                analysis, metrics, sample.key, comparison)
            check(ring.stillCurrent(winner)) { "RAW shutter generation or controls changed during selection" }
            keep = winner
            if (winner !== pinned) pinned.lease.release()
            extras.forEach { if (it !== winner) it.lease.release() }
            // Count temporary candidate pins separately from the one long-lived output owner.
            metrics["candidateLeaseCount"] = pool.size - 1
            metrics["candidateLeaseReleaseCount"] = pool.count { it.lease.closed }
            metrics["candidateLeaseOutstandingCount"] = pool.count { it !== winner && !it.lease.closed }
            return winner to decision
        } finally {
            extras.forEach { if (it !== keep && !it.lease.closed) it.lease.release() }
        }
    }
}
