package com.bncam.core.runners

import com.bncam.core.engine.ImageUtils
import kotlin.math.*

/** Compact native summary plus green patches. The leased plane is never retained. */
class RawQualityEvidence internal constructor(
    private val values: FloatArray, internal val domain: RawAnalysisDomain, internal val cfa: Int
) {
    internal operator fun get(i: Int) = values[i].toDouble()
    internal fun unit(i: Int) = get(i).coerceIn(0.0, 1.0)
    internal val distributed get() = values.size >= 5012 && values[5000] > 0
    internal val calibrated = values[0] == 1f
    internal val source = if (calibrated) domain.source else "EMPIRICAL"
    internal val channelMean = if (distributed) unit(26) else (16..19).sumOf { unit(it) } / 4
    internal inner class Region(private val base: Int) {
        val sharpness get() = unit(base+1)
        val confidence get() = unit(base+2)
        val structure get() = unit(base+4)
        val error get() = unit(base+7)
        val clipped get() = unit(base+8)
        val information get() = unit(base+9)
    }
    internal val global = Region(32)
    internal val center = Region(44)
    internal val rest = Region(56)
    internal val focus = if (values[68] > 0 && domain.roi != null) Region(68) else null
    internal fun region(enabled: Boolean, tracked: Boolean) =
        focus?.takeIf { enabled && (!domain.owner.startsWith("TRACK_") || tracked) } ?: global

    // A compact bright source confined to one tile has much less spatial
    // extent than an equally bright veil distributed over the photograph.
    internal fun clipping(region: Region): Double {
        val extent = (channelMean / max(unit(12), 1e-6)).coerceAtMost(1.0)
        val worst = (if (distributed) 28..31 else 16..19).maxOf { unit(it) }
        val globalLoss = (.45 * unit(if (distributed) 27 else 8) + .35 * channelMean + .20 * worst) * (.35 + .65 * extent)
        val loss = if (region === global) globalLoss else .3 * globalLoss + .7 * region.clipped
        return 1.0 / (1.0 + 5.0 * loss)
    }
    internal fun exposure(region: Region, product: Double, intent: Double): Double {
        // Information retained above the noise floor, not a preferred scene brightness.
        val info = if (region === global) global.information else .25 * global.information + .75 * region.information
        val error = if (product > 0 && intent > 0) abs(log2(product/intent)) else 0.0
        return info / (1.0 + error * error)
    }
    internal fun compare(other: RawQualityEvidence, productRatio: Double): FloatArray? {
        if (domain.view != other.domain.view || cfa != other.cfa || productRatio !in .92..1.08 ||
            (domain.flicker ?: 0) != 0 || (other.domain.flicker ?: 0) != 0 ||
            abs(get(22)-other[22]) > .12 * max(get(22),other[22]) ||
            abs(get(23)-other[23]) > .12 * max(get(23),other[23])) return null
        return ImageUtils.compareRaw(values, other.values)?.takeIf { it.size == 8 && it.all(Float::isFinite) }
    }
    internal fun describe(): String {
        fun range(first: Int, last: Int) = (first..last).joinToString("/") { values[it].toString() }
        return (if (distributed) "nativeClip/full/partial=${values[26]}/${values[27]}/${values[5002]} " else "") + "cfa=${listOf("RGGB","GRBG","GBRG","BGGR")[cfa]} n/channel=${values[3].toInt()} valid=${values[2]} " +
            "noise=$source raw/noise/corrected/contamination=${range(4,7)} fine/structure/coherence/edge=${range(35,38)} " +
            "global/conf=${range(33,34)} center/rest=${values[45]}/${values[57]} roi=${domain.owner}/${focus != null} " +
            "roiSharp=${focus?.sharpness} roiConfidence=${focus?.confidence} roiClip=${focus?.clipped} " +
            "x/y=${range(14,15)} roiX/Y=${range(78,79)} p01/10/50/90/99=${range(20,24)} " +
            "clipR/Gr/Gb/B=${range(16,19)} full/belowBlack/lowSNR/zero/peak/SNRinfo=${range(8,13)}"
    }
}

internal data class RawAssessment(
    val raw: RawQualityEvidence, val region: RawQualityEvidence.Region,
    val shake: ProjectedShake?, val prior: Double, val image: FloatArray? = null
) {
    val subject get() = region === raw.focus
    val imageConfidence get() = image?.get(if (subject) 4 else 0)?.toDouble() ?: 0.0
    val motion get() = shake?.stability ?: prior
    private val displacement get() = image?.let {
        when {
            it[0] <= .35 -> "uncertain_global"
            it[4] > .35 && (it[5] != it[1] || it[6] != it[2]) -> "local_differs"
            it[1] != 0f || it[2] != 0f -> "global_shift"
            else -> "stationary_global"
        }
    }
    val source get() = (if (shake == null) "metadata_prior" else "gyro_path") +
        (if (imageConfidence > 0.0) "+patches" else "")
    fun describe() = "motionSource=$source gyro=${shake != null} pathPx=${shake?.pathPixels} " +
        "gyroConfidence=${shake?.confidence} shift=$displacement imageConfidence=$imageConfidence global+roi[conf/dx/dy/n]=${image?.joinToString("/")}"
}

internal data class RawComparison(
    val advantage: Double = 0.0, val temporal: Double = 0.0, val uncertainty: Double = 0.0,
    val confidence: Double = 0.0, val dominant: String = "nearest", val reason: String = "reference",
    val contributions: Map<String,Double> = emptyMap()
) {
    val required get() = temporal + uncertainty
    val score get() = advantage - required
}

/** Compare with the closest eligible exposure in the best available Task 1 tier.
 * Scores are signed quality margins relative to this reference, never pool-normalized. */
internal object RawQualityRanking {
    fun select(pool: List<CandidateSelectionScore>, weights: SingleFrameSelectionWeights,
               settings: SingleFrameSelectionSettings, window: Double, focusEnabled: Boolean): FrameSelectionResult {
        val nearest = pool.minBy { it.candidateAgeAbsMs }
        val ref = nearest.candidate
        val bias = settings.effectiveBias
        val recent = bias == SingleFrameSelectionBias.RECENCY
        val ranked = pool.map { row ->
            val a = ref.quality
            val b = row.candidate.quality
            val comparison = when {
                row === nearest -> RawComparison(confidence = a?.region?.confidence ?: 0.0)
                a == null || b == null || !row.candidate.validPixels || !ref.validPixels ->
                    RawComparison(reason = "missing_measurement")
                a.raw.domain.view != b.raw.domain.view || a.raw.cfa != b.raw.cfa ->
                    RawComparison(reason = "incompatible_view")
                a.subject != b.subject || (a.subject && a.raw.domain.owner != b.raw.domain.owner) ->
                    RawComparison(reason = "focus_region_changed")
                else -> compare(nearest, row, a, b, weights, window, focusEnabled, bias)
            }
            row.copy(overallScore = comparison.score, temporalBiasContribution = -comparison.temporal,
                comparison = comparison)
        }.sortedWith(compareByDescending<CandidateSelectionScore> { it.overallScore }.thenBy { it.candidateAgeAbsMs })
        val selected = if (recent || ranked.first().overallScore <= 0.0) ranked.first { it.candidate === ref } else ranked.first()
        val reason = when {
            recent -> "nearest_usable"
            selected.candidate !== ref -> "gain_${selected.comparison?.dominant}"
            else -> ranked.firstOrNull { it.candidate !== ref }?.comparison?.reason ?: "only_one_usable"
        }
        return FrameSelectionResult(selected, ranked, window, pool.size, 0, false, settings.effectiveBiasLabel,
            weights, reason, ref.quality?.raw?.domain?.requestedProduct ?: ref.exposureProduct)
    }

    private fun compare(base: CandidateSelectionScore, row: CandidateSelectionScore, a: RawAssessment,
                        b: RawAssessment, w: SingleFrameSelectionWeights, window: Double, focusEnabled: Boolean,
                        bias: SingleFrameSelectionBias): RawComparison {
        val x = base.candidate
        val y = row.candidate
        val confidence = min(a.region.confidence, b.region.confidence)
        val detail = (b.region.sharpness - a.region.sharpness) * confidence
        val signalConfidence = if (a.raw.calibrated && b.raw.calibrated) 1.0 else .55
        val measuredFocus = if (focusEnabled && x.measuredFocus != null && y.measuredFocus != null &&
            (!a.subject || (x.trackedRoi && y.trackedRoi))) (y.measuredFocus-x.measuredFocus) * .5 else 0.0
        // Displacement is context only. Spend part of the motion budget on
        // directional detail loss only for coherent motion along that axis.
        val patches = b.image
        var directional = 0.0
        var share = 0.0
        val offset = if (a.subject) 4 else 0
        if (patches != null && b.imageConfidence > .35 && (patches[offset+1] != 0f || patches[offset+2] != 0f)) {
            val horizontal = abs(patches[offset+1]) >= abs(patches[offset+2])
            val start = if (a.subject) 78 else 14
            val axis = if (horizontal) start else start+1
            val cross = if (horizontal) start+1 else start
            if (listOf(a.raw[axis],b.raw[axis],a.raw[cross],b.raw[cross]).all { it >= 0 }) {
                val difference = b.raw[axis]-a.raw[axis] - (b.raw[cross]-a.raw[cross])
                if (difference * detail > 0) {
                    share = .5 * b.imageConfidence
                    directional = difference.coerceIn(-1.0,1.0) * confidence
                }
            }
        }
        val path = if (a.shake != null && b.shake != null)
            (b.shake.stability - a.shake.stability) * min(a.shake.confidence,b.shake.confidence)
        else (b.prior - a.prior) * .15
        val transfer = if (bias == SingleFrameSelectionBias.SHARPNESS) w.freshness * .5 else 0.0
        val detailWeight = w.sharpness + transfer
        val terms = linkedMapOf(
            "detail" to (detailWeight * detail * (1-share) + w.motion * share * directional),
            "motion" to w.motion * (1-share) * path,
            "focus" to w.focus * measuredFocus,
            "exposure" to w.exposure * (y.evScore-x.evScore) * signalConfidence,
            "clipping" to w.clipping * (y.clippingScore-x.clippingScore),
            "ae" to w.ae * (row.aeScore - base.aeScore),
            "awb" to w.awb * (row.awbScore - base.awbScore)
        )
        val delta = terms.values.sum()
        val temporal = (w.freshness-transfer) * ((row.candidateAgeAbsMs-base.candidateAgeAbsMs)/window)
        val scatter = hypot(a.region.error,b.region.error)
        // Apply tile uncertainty only to the detail term. A noisy texture
        // estimate cannot veto independent evidence of widespread clipping.
        val floor = .004 + min(abs(terms.getValue("detail")), detailWeight * (scatter + .015*(1-confidence)))
        val reason = when {
            bias == SingleFrameSelectionBias.RECENCY -> "recency_preference"
            delta <= 0 -> "no_quality_gain"
            delta <= floor -> "within_uncertainty"
            delta <= temporal + floor -> "temporal_cost"
            else -> "positive_margin"
        }
        return RawComparison(delta, temporal, floor, confidence, terms.maxBy { abs(it.value) }.key, reason, terms)
    }
}
