package com.bncam.core.capture

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.ln

data class BnAutoSensorLimits(
    val bounds: ExposureBounds,
    val maxFrameDurationNs: Long,
    val minStreamFrameDurationNs: Long,
    val fallbackHandheldNs: Long,
    val analogLimitIso: Int
) {
    init {
        require(bounds.minIso > 0 && bounds.maxIso >= bounds.minIso)
        require(bounds.minExposureNs > 0 && bounds.maxExposureNs >= bounds.minExposureNs)
        require(maxFrameDurationNs >= bounds.minExposureNs)
        require(minStreamFrameDurationNs in 1..maxFrameDurationNs)
    }
    val physicalBounds: ExposureBounds get() = bounds.copy(
        maxExposureNs = minOf(bounds.maxExposureNs, maxFrameDurationNs)
    )
}

/** All values are black-subtracted, white-normalized sensor measurements from ONE exact pair. */
data class BnAutoObservation(
    val timestampNs: Long,
    val exposureNs: Long,
    val iso: Int,
    val p20: Double,
    val p80: Double,
    val p98: Double,
    val channelClipFractions: List<Double>,
    val sampleCount: Int,
    val spatialHighlightFraction: Double,
    val noiseSlope: Double? = null,
    val noiseOffset: Double? = null,
    val cameraMotionCeilingNs: Long? = null,
    val subjectMotionCeilingNs: Long? = null,
    val motionConfidence: Float = 0f,
    val cameraMotionConfidence: Float = motionConfidence,
    val subjectMotionConfidence: Float = motionConfidence,
    val sensorLumaSamples: DoubleArray? = null,
    val sensorGradientX: DoubleArray? = null,
    val sensorGradientY: DoubleArray? = null,
    val channelP98Maximum: Double = Double.NaN,
    val quantizationVariance: Double = 1.0 / (12 * 1023 * 1023),
    val diffuseP50: Double = Double.NaN,
    val diffuseP80: Double = Double.NaN,
    val diffuseP98Maximum: Double = Double.NaN,
    val regionMedians: DoubleArray? = null,
    val pointSourceFraction: Double = 0.0,
    val shadowFraction: Double = 0.0,
    val channelSamples: Array<DoubleArray>? = null,
    val pointSourceMask: BooleanArray? = null,
    val candidateModel: ((Int) -> DoubleArray?)? = null,
    val measuredSo: DoubleArray? = null,
    val colorMatrixWb: DoubleArray? = null,
    val focusChanging: Boolean = false,
    val flowAgeNs: Long = 0,
    val confirmedRowModulation: Boolean = false,
    val spatial: SpatialReading? = null, val cfa: Int = 0,
    // Preserve the request revision even if the whole sensor is black or saturated.
    val meteringIntent: MeteringIntent? = spatial?.intent
) {
    fun valid(): Boolean = timestampNs > 0 && exposureNs > 0 && iso > 0 && sampleCount >= 128 &&
        listOf(p20, p80, p98, spatialHighlightFraction).all { it.isFinite() && it in 0.0..1.0 } &&
        p20 <= p80 && p80 <= p98 && channelClipFractions.size == 4 &&
        channelClipFractions.all { it.isFinite() && it in 0.0..1.0 } &&
        quantizationVariance.isFinite() && quantizationVariance >= 0
}

data class BnAutoExposureDecision(
    val targetExposureNs: Long,
    val targetISO: Int,
    val frameDurationNs: Long,
    val limitingConstraint: String,
    val meteringConfidence: Float,
    val reason: String,
    val fullCycleFrequency: RawFlickerFrequency = RawFlickerFrequency.NONE,
    val meteringRevision: Long = -1L
) {
    val exposureProduct: Double get() = targetExposureNs.toDouble() * targetISO
    fun warmAllocation(limits: BnAutoSensorLimits, flicker: RawFlickerConstraint): DefaultRawExposureAllocation {
        val ceiling = minOf(targetExposureNs, limits.minStreamFrameDurationNs)
        val period = flicker.periodNs
        // A long still may not fit the stream. Prefer an even period count
        // only if ISO can carry the product without slowing the producer.
        val warmCeiling = if (period != null && fullCycleFrequency == flicker.frequency) {
            val periods = (ceiling + 100_000L) / period
            val even = flicker.constrainExposureNs((periods / 2) * 2 * period,
                limits.bounds.minExposureNs, ceiling)
            if (periods >= 2 && flicker.isExposureAligned(even) &&
                exposureProduct <= even.toDouble() * limits.bounds.maxIso) even else ceiling
        } else ceiling
        return requireNotNull(DefaultRawExposureAllocator.allocate(exposureProduct,
            warmCeiling, limits.physicalBounds, flicker, preferHeldFlickerShutter = false))
    }

    /** Only approximate an actual stream shortfall. Never mask a rejected sensor request. */
    fun previewRatio(limits: BnAutoSensorLimits, revision: Long, requestedNs: Long, requestedIso: Int,
        realizedNs: Long, realizedIso: Int): Float {
        if (revision != meteringRevision || targetExposureNs <= limits.minStreamFrameDurationNs ||
            realizedNs <= 0 || realizedIso <= 0 || requestedNs <= 0 || requestedIso <= 0 ||
            abs(realizedNs-requestedNs) > maxOf(100_000L,requestedNs/50) ||
            abs(realizedIso-requestedIso) > maxOf(2,requestedIso/50)) return 1f
        val requested = requestedNs.toDouble()*requestedIso
        if (requested >= exposureProduct*.98 || requestedIso < limits.bounds.maxIso*.98) return 1f
        return (exposureProduct/(realizedNs.toDouble()*realizedIso)).coerceIn(1.0,4.0).toFloat()
    }

    fun summary(): String = "targetExposureNs=$targetExposureNs;targetISO=$targetISO;" +
        "frameDurationNs=$frameDurationNs;limitingConstraint=$limitingConstraint;" +
        "meteringConfidence=$meteringConfidence;reason=$reason"
}

/** No HAL exposure reference or display-domain target enters this controller. */
internal fun analogPenalty(excessEv: Double, calibrated: Boolean): Double {
    val ev = maxOf(0.0, excessEv)
    return (if (calibrated) .055 else .12)*ev*ev/(1+ev*ev)
}

class BnAutoExposureEngine {
    private data class State(var decision: BnAutoExposureDecision, var lastTimestamp: Long = 0L,
        var observation: BnAutoObservation? = null, var stableSinceNs: Long = 0L,
        var lastMovingNs: Long = 0L, var movingCameraCeilingNs: Long? = null,
        var movingSubjectCeilingNs: Long? = null, var stabilityAnchor: BnAutoObservation? = null,
        var stabilitySecondaryAnchor: BnAutoObservation? = null,
        var weakRegions: Int = 0, var quietFrames: Int = 0,
        var quietSinceNs: Long = 0, var lastStableNs: Long? = null,
        var nonMotionSinceNs: Long = 0L,
        val residualPulse: BnAutoFlickerSafetyPolicy.ResidualPulse = BnAutoFlickerSafetyPolicy.ResidualPulse(),
        var meteringRevision: Long = -1L,
        var zoom: Float = 1f,
        val isoSamples: java.util.TreeMap<Int, DoubleArray> = java.util.TreeMap(),
        val recentSceneRadiance: java.util.ArrayDeque<Double> = java.util.ArrayDeque())
    private val states = linkedMapOf<String, State>()

    @Synchronized
    fun reset() = states.clear()

    @Synchronized
    fun current(key: String, limits: BnAutoSensorLimits): BnAutoExposureDecision =
        states.getOrPut(key) {
            // A physically valid independent seed, never a Camera2 AE product.
            val exposure = 10_000_000L.coerceIn(limits.physicalBounds.minExposureNs,
                limits.physicalBounds.maxExposureNs)
            State(BnAutoExposureDecision(exposure, limits.bounds.minIso,
                maxOf(exposure, limits.minStreamFrameDurationNs), "BOOTSTRAP", 0f,
                "independent_manual_sensor_seed"))
        }.decision.also {
            // Pipeline generations are independent; bound retained diagnostic history.
            while (states.size > 8) states.remove(states.keys.first())
        }

    private fun subjectProduct(radiance: Double, baselineEv: Double, adaptive: Double) =
        sqrt(radiance*1e9).coerceIn(.015,.65)/radiance * 2.0.pow(baselineEv+adaptive)

    /** First step only. Reuse an exact recent grid without adding a fake frame to motion,
     * flicker or noise history. Never extend the last safe shutter on recycled evidence. */
    @Synchronized
    fun retarget(key: String, intent: MeteringIntent, ageNs: Long, periodNs: Long,
        previous: BnAutoExposureDecision, limits: BnAutoSensorLimits, flicker: RawFlickerConstraint,
        userEv: Float, profileEv: Float = 0f): BnAutoExposureDecision? {
        val o = states[key]?.observation ?: return null
        val prior = o.spatial?.intent ?: return null
        if (prior.owner != intent.owner || prior.generation+1 != intent.generation ||
            prior.zoom != intent.zoom || ageNs !in 0L..minOf(150_000_000L,2*periodNs) ||
            o.focusChanging || o.confirmedRowModulation || !userEv.isFinite() || !profileEv.isFinite()) return null
        val reading = SpatialMetering.reweight(o,intent) ?: return null
        val actual = o.exposureNs.toDouble()*o.iso
        val radiance = reading.context/actual
        val adaptive = SpatialMetering.adaptiveEv(radiance,reading.bodyConfidence)
        val subject = subjectProduct(radiance,reading.baselineEv,adaptive)
        val protection = SpatialMetering.highlightEv(o,reading,subject/actual)
        val desired = subject*2.0.pow(protection+reading.correctionEv+(userEv+profileEv).coerceIn(-4f,4f))
        val product = BnAutoExposureTrajectory.nextProduct(previous.exposureProduct,actual,desired,
            periodNs,periodNs,previous.meteringConfidence.toDouble(),reading.clipped >= .25,intent.target != null,
            SpatialMetering.smooth((reading.clipped-.20)/.30))
        val allocation = DefaultRawExposureAllocator.allocate(product,previous.targetExposureNs,
            limits.physicalBounds,flicker,preferHeldFlickerShutter = false) ?: return null
        return previous.copy(targetISO=allocation.sensitivityIso,targetExposureNs=allocation.exposureTimeNs,
            frameDurationNs=maxOf(allocation.frameDurationNs,limits.minStreamFrameDurationNs),
            meteringRevision=intent.generation, limitingConstraint="REWEIGHT_SAFE_SHUTTER",
            reason=reading.summary(log2(desired)-reading.totalEv,log2(actual)) +
                ";subjectTarget=$subject;highlightEv=$protection;adaptiveEv=$adaptive;userEv=$userEv;profileEv=$profileEv;targetProduct=$desired;gridAgeNs=$ageNs")
    }

    @Synchronized
    fun observe(
        key: String,
        limits: BnAutoSensorLimits,
        observation: BnAutoObservation?,
        flicker: RawFlickerConstraint = RawFlickerConstraint(),
        evBias: Float = 0f,
        committedDecision: BnAutoExposureDecision? = null,
        continuousTransitions: Boolean = false,
        observedFramePeriodNs: Long = limits.minStreamFrameDurationNs,
        profileEv: Float = 0f
    ): BnAutoExposureDecision {
        current(key, limits)
        val state = states.getValue(key)
        // The caller may suppress proposals to avoid Camera2 request churn. Never integrate
        // those *unsubmitted* proposals as real feedback: the latest request is authoritative.
        // The sensor observation itself remains the source of photometric and motion evidence.
        if (committedDecision != null) state.decision = committedDecision
        val previous = state.decision
        val o = observation
        if (o == null || !o.valid() || o.timestampNs <= state.lastTimestamp) {
            state.observation = null
            state.quietFrames = 0
            state.quietSinceNs = 0
            state.weakRegions = 0
            state.nonMotionSinceNs = 0L
            state.residualPulse.reset()
            state.recentSceneRadiance.clear()
            state.stableSinceNs = 0L
            state.stabilityAnchor = null
            state.stabilitySecondaryAnchor = null
            val safe = requireNotNull(DefaultRawExposureAllocator.allocate(previous.exposureProduct,
                minOf(previous.targetExposureNs, limits.fallbackHandheldNs), limits.physicalBounds, flicker,
                preferHeldFlickerShutter = false))
            return previous.copy(targetExposureNs = safe.exposureTimeNs, targetISO = safe.sensitivityIso,
                frameDurationNs = maxOf(safe.frameDurationNs, limits.minStreamFrameDurationNs).coerceAtMost(limits.maxFrameDurationNs),
                fullCycleFrequency = RawFlickerFrequency.NONE,
                meteringConfidence = 0f, limitingConstraint = "MISSING_STABILITY_EVIDENCE",
                reason = "missing_invalid_or_duplicate_sensor_observation").also { state.decision = it }
        }
        val feedbackIntervalNs = if (state.lastTimestamp > 0L) o.timestampNs - state.lastTimestamp
            else observedFramePeriodNs
        state.lastTimestamp = o.timestampNs
        val intent = o.spatial?.intent ?: o.meteringIntent
        // Prefer reusing this exact frame's CFA samples over switching estimators.
        val spatial = o.spatial ?: intent?.let { SpatialMetering.reweight(o,it) }
        val fallback = when {
            o.spatial != null -> "none"
            spatial != null -> "rebuilt_grid"
            o.channelClipFractions.max() >= .95 -> "saturated"
            o.p80 == 0.0 -> "black"
            else -> "diffuse_only"
        }
        val revised = intent != null && intent.generation != state.meteringRevision
        if (revised) {
            state.recentSceneRadiance.clear()
            state.meteringRevision = intent.generation
            if (state.zoom != intent.zoom) {
                state.observation = null
                state.stabilityAnchor = null
                state.stabilitySecondaryAnchor = null
                state.lastStableNs = null
                state.quietFrames = 0
                state.quietSinceNs = 0
                state.residualPulse.reset()
                state.zoom = intent.zoom
            }
        }
        val priorObservation = state.observation
        val evidence = BnAutoMotionEvidence.Measurement()
        val motionEvidence = if (o.confirmedRowModulation && flicker.periodNs != null &&
            !o.focusChanging && priorObservation != null && !priorObservation.focusChanging)
            BnAutoMotionEvidence.Status.LIGHT_MODULATION
        else BnAutoMotionEvidence.evaluate(priorObservation, o, evidence)
        val fullCycle = state.residualPulse.observe(flicker, priorObservation, o, motionEvidence)
        val repeated = evidence.regions and state.weakRegions != 0
        state.weakRegions = evidence.regions
        val uncertainMotion = if (repeated) evidence.strength else 0.0
        val quiet = motionEvidence == BnAutoMotionEvidence.Status.NOISE_DOMINATED &&
            evidence.regions == 0 && !o.focusChanging && priorObservation != null &&
            abs(log2(((spatial?.context ?: o.p80) + 1e-6) /
                ((priorObservation.spatial?.context ?: priorObservation.p80) + 1e-6) *
                priorObservation.iso / o.iso * priorObservation.exposureNs / o.exposureNs)) < .30
        state.quietFrames = if (quiet) minOf(100, state.quietFrames + 1) else 0
        state.quietSinceNs = if (quiet) state.quietSinceNs.takeIf { it > 0 } ?: o.timestampNs else 0
        state.observation = o
        // Consistent illumination pulses are not subject movement. They can support a
        // conservative flicker-period preference, but not long tripod exposures.
        // Once the pulse vanishes a flat wall has no texture to prove
        // STABLE. Do not lose one safe period just because it worked.
        val quietFlat = quiet && o.sensorLumaSamples?.size == 3072 && evidence.driftNs == null
        state.nonMotionSinceNs = if (motionEvidence == BnAutoMotionEvidence.Status.STABLE ||
            motionEvidence == BnAutoMotionEvidence.Status.LIGHT_MODULATION || quietFlat) {
            state.nonMotionSinceNs.takeIf { it > 0L } ?: o.timestampNs
        } else 0L
        if (motionEvidence == BnAutoMotionEvidence.Status.MOVING) {
            state.lastMovingNs = o.timestampNs
            state.movingCameraCeilingNs = o.cameraMotionCeilingNs.takeIf { o.cameraMotionConfidence >= 0.18f }
            state.movingSubjectCeilingNs = o.subjectMotionCeilingNs.takeIf { o.subjectMotionConfidence >= 0.18f }
            if (state.movingSubjectCeilingNs == null && state.movingCameraCeilingNs == null)
                state.movingSubjectCeilingNs = minOf(limits.fallbackHandheldNs / 2, feedbackIntervalNs / 2)
        }
        // A subject reversing direction can look stationary for a frame. Release the short
        // shutter only after half a second without significant physical scene change.
        val holdMoving = state.lastMovingNs > 0 && o.timestampNs - state.lastMovingNs <= 500_000_000L
        var detailEvidence = "unavailable"
        var recentDrift = false
        val adjacentStability = BnAutoMotionEvidence.detailSafeCeiling(priorObservation, o,
            onSignificantDrift = { recentDrift = true }) { detailEvidence = it }
        // This interval is only a candidate baseline; it grants no exposure authority by itself.
        // The long-baseline, two-axis detail test below must independently succeed on the current
        // frame. Requiring every noisy adjacent pair to pass would discard valid temporal evidence.
        state.stableSinceNs = if (motionEvidence == BnAutoMotionEvidence.Status.STABLE) {
            state.stableSinceNs.takeIf { it > 0L } ?: o.timestampNs
        } else 0L
        if (state.stableSinceNs == 0L) {
            state.stabilityAnchor = null
            state.stabilitySecondaryAnchor = null
        } else {
            if (state.stabilityAnchor == null) state.stabilityAnchor = o
            val anchorAge = o.timestampNs - state.stabilityAnchor!!.timestampNs
            if (anchorAge >= 750_000_000L && state.stabilitySecondaryAnchor == null) state.stabilitySecondaryAnchor = o
            if (anchorAge >= 1_500_000_000L) {
                state.stabilityAnchor = state.stabilitySecondaryAnchor
                state.stabilitySecondaryAnchor = null
            }
        }
        // Longer shutter requires a sustained, noise-qualified stability interval. A mathematical
        // flow confidence alone is insufficient when the RAW texture is dominated by sensor noise.
        val stabilitySpan = if (state.stableSinceNs > 0) o.timestampNs - state.stableSinceNs else 0L
        val product = o.exposureNs.toDouble() * o.iso
        // Median of physical scene radiance, not display brightness. A brief LED/PWM
        // phase pulse must not immediately drive ISO/shutter in the opposite direction.
        val upper = o.diffuseP80.takeIf { it.isFinite() && it > 0 } ?: o.p80
        // Remove the noise contribution to the upper quantile only in low-contrast regions.
        // The 80th percentile of Gaussian noise is 0.842 sigma above its median.
        val body = o.diffuseP50.takeIf { it.isFinite() && it in 0.0..upper } ?: upper
        val spread = upper - body
        val sigma = sqrt((maxOf(o.noiseOffset ?: 0.0, o.quantizationVariance) +
            (o.noiseSlope ?: 0.0) * body).coerceAtLeast(0.0) / 4).takeIf { it.isFinite() } ?: 0.0
        val measuredScene80 = upper - minOf(.35 * upper,
            spread - sqrt(maxOf(0.0, spread * spread - (.842 * sigma).pow(2))))
        val diffuseFallback = spatial == null && (intent != null ||
            o.spatialHighlightFraction > 0 && o.diffuseP50.isFinite())
        val sceneBody = spatial?.context ?: if (diffuseFallback) body else measuredScene80
        val radiance = sceneBody / product
        if (radiance.isFinite() && radiance > 0) {
            val history = state.recentSceneRadiance.toList().sorted()
            val baseline = history.getOrNull(history.size / 2)
            val last = state.recentSceneRadiance.peekLast()
            val sustainedStep = baseline != null && last != null &&
                abs(log2(radiance / baseline)) > 0.60 &&
                abs(log2(last / baseline)) > 0.60 &&
                (radiance > baseline) == (last > baseline) && abs(log2(radiance / last)) < 0.25
            if (sustainedStep || (spatial?.clipped ?: 0.0) > .25) state.recentSceneRadiance.clear()
            state.recentSceneRadiance.addLast(radiance)
            while (state.recentSceneRadiance.size > 6) state.recentSceneRadiance.removeFirst()
        }
        val sortedRadiance = state.recentSceneRadiance.toList().sorted()
        // An odd median follows the majority phase of an alternating LED pulse and flips
        // every sample. Use the central interval of an even window in log-radiance space.
        // The sustained-step detector above retires this history after two agreeing changes.
        val medianRadiance = if (sortedRadiance.size >= 3)
            sqrt(sortedRadiance[(sortedRadiance.size - 1) / 2] * sortedRadiance[sortedRadiance.size / 2])
            else radiance
        val noiseS = o.noiseSlope?.takeIf { it.isFinite() && it >= 0 }
        val noiseO = o.noiseOffset?.takeIf { it.isFinite() && it >= 0 }
        val diffuse80 = (medianRadiance * product).takeIf { spatial == null && it.isFinite() && it > 0 }
            ?: sceneBody
        val diffuse50 = o.diffuseP50.takeIf { it.isFinite() && it > 0 } ?: sceneBody
        val diffuse98 = o.diffuseP98Maximum.takeIf { it.isFinite() && it > 0 }
            ?: o.channelP98Maximum
        val sceneKey = (diffuse80 * 1_000_000_000.0 / product).coerceIn(0.000001, 4.0)
        val midNoise = if (noiseS != null && noiseO != null)
            sqrt((noiseS * diffuse50 + noiseO + o.quantizationVariance) / 4) else null
        val midSnr = midNoise?.takeIf { it > 0 }?.let { diffuse50 / it }
        val confidence = midSnr?.let { (it / (it + 3)).coerceIn(0.2, 0.95) } ?: 0.7
        var brightRegions = 0
        var validRegions = 0
        o.regionMedians?.let { regions ->
            for (value in regions) if (value.isFinite() && value > 0) {
                validRegions++
                if (value > diffuse50*4) brightRegions++
            }
        }
        val brightRegionFraction = brightRegions.toDouble()/maxOf(1,validRegions)
        val contrastEv = log2((diffuse80 / maxOf(o.p20, midNoise ?: 0.0, 1.0 / 65536)).coerceAtLeast(1.0))
        // A continuous distribution-aware radiance curve, never a display luma/gray target.
        // Deep shadows receive no SNR-driven brightness lift. Broad backlight and shadow occupancy
        // instead retain the scene's low-key atmosphere; compact lamps are metered separately.
        val lowKeyWeight = o.shadowFraction.coerceIn(0.0, 1.0) *
            ((contrastEv - 3) / 5).coerceIn(0.0, 1.0)
        val naturalUpperMid = sqrt(sceneKey).coerceIn(0.015, 0.65) *
            (1 - 0.12 * lowKeyWeight - 0.12 * brightRegionFraction)
        val subjectTarget: Double
        val protectedProduct: Double
        val clipping = projectedDiffuseClipping(o, 1.0) ?: o.channelClipFractions.maxOrNull() ?: 0.0
        val urgentClip = if (spatial != null) spatial.clipped >= .25
            else clipping >= .25 || (clipping >= .025 && o.spatialHighlightFraction >= .30)
        val user = evBias.takeIf { it.isFinite() } ?: 0f
        val profile = profileEv.takeIf { it.isFinite() } ?: 0f
        val compensation = (user+profile).coerceIn(-4f,4f).toDouble()
        var adaptive = 0.0
        if (spatial != null) {
            // Suppress periodic illumination without averaging across composition changes.
            val reference = if (motionEvidence == BnAutoMotionEvidence.Status.LIGHT_MODULATION)
                medianRadiance else radiance
            adaptive = SpatialMetering.adaptiveEv(reference,spatial.bodyConfidence)
            subjectTarget = subjectProduct(reference,spatial.baselineEv,adaptive)
            protectedProduct = subjectTarget * 2.0.pow(SpatialMetering.highlightEv(o,spatial,subjectTarget/product))
        } else if (diffuseFallback && medianRadiance > 0) {
            // With a lost grid retain the room estimate. On legacy producers that
            // never supply a region, use the absolute channel peak for a broad
            // window even if the diffuse mask changes with exposure.
            adaptive = SpatialMetering.adaptiveEv(medianRadiance,confidence)
            subjectTarget = subjectProduct(medianRadiance,0.0,adaptive)
            val area = o.spatialHighlightFraction
            val broad = if (intent == null) SpatialMetering.smooth((area-.20)/.05)
                else SpatialMetering.smooth((area-.28)/.16)
            val peak = o.channelP98Maximum.takeIf { it.isFinite() && it > 0 } ?: diffuse98
            val bound = if (peak.isFinite() && peak > 0) minOf(subjectTarget,product*.85/peak) else subjectTarget
            val safe = if (urgentClip) minOf(bound,product*.5) else bound
            protectedProduct = if (broad >= 1.0) safe else
                subjectTarget*2.0.pow(-.12*area*(1-broad) + broad*log2(safe/subjectTarget))
        } else {
            // Quantile-only input or no measurable scene body. Keep black frames
            // finite and allow the next bounded sensor step to recover real signal.
            val floor = 1.0/65536
            val separation = log2(maxOf(floor,diffuse80)/maxOf(floor,diffuse50))
            val bodyWeight = ((separation-1)/2).coerceIn(0.0,1.0) *
                confidence*(1-lowKeyWeight)*(1-brightRegionFraction)
            val meteredBody = diffuse80/2.0.pow(bodyWeight*minOf(.75,separation*.30))
            subjectTarget = product*naturalUpperMid/maxOf(floor,meteredBody)
            val bound = if (diffuse98.isFinite() && diffuse98 > 0) minOf(subjectTarget,product*.85/diffuse98)
                else subjectTarget
            protectedProduct = if (urgentClip) minOf(bound,product*.5) else bound
        }
        val highlightEv = log2(protectedProduct/subjectTarget)
        val contextEv = log2(protectedProduct) - (spatial?.baselineEv ?: 0.0) + compensation
        val desired = protectedProduct*2.0.pow(compensation + (spatial?.correctionEv ?: 0.0))
        val sceneClass = when {
            brightRegionFraction > 0.08 && contrastEv > 4 -> "BACKLIT"
            naturalUpperMid < 0.025 -> "NIGHT"
            naturalUpperMid < 0.045 -> "DIM_INTERIOR"
            naturalUpperMid > 0.50 -> "BRIGHT"
            else -> "NORMAL"
        }
        val bounds = limits.physicalBounds
        var longDetailEvidence = "not_proven"
        val stabilityCeiling = if (stabilitySpan >= 750_000_000L && !holdMoving && uncertainMotion == 0.0)
            BnAutoMotionEvidence.detailSafeCeiling(state.stabilityAnchor, o) { longDetailEvidence = it }
                ?.let { minOf(it, stabilitySpan / 2) }
            else null
        val recovery = state.quietFrames >= 5 && o.timestampNs - state.quietSinceNs >= 350_000_000L &&
            !holdMoving && midSnr != null && midSnr < 12 && o.sensorLumaSamples?.size == 3072
        val exploration = if (recovery) {
            val progress = ((o.timestampNs - state.quietSinceNs - 350_000_000L) / 1e9).coerceIn(0.0, 1.0)
            (limits.fallbackHandheldNs * (1 + .5 * progress)).toLong()
        } else limits.fallbackHandheldNs
        val suppressNoisyFlow = priorObservation?.focusChanging == true || motionEvidence == BnAutoMotionEvidence.Status.NOISE_DOMINATED ||
            // Coherent light modulation must not reuse false legacy luma-flow ceilings.
            motionEvidence == BnAutoMotionEvidence.Status.LIGHT_MODULATION ||
            motionEvidence == BnAutoMotionEvidence.Status.STABLE || o.focusChanging
        val cameraCeiling = if (holdMoving) state.movingCameraCeilingNs else
            o.cameraMotionCeilingNs.takeIf { !suppressNoisyFlow && o.cameraMotionConfidence >= .6f }
        val subjectCeiling = if (holdMoving) state.movingSubjectCeilingNs else
            o.subjectMotionCeilingNs.takeIf { !suppressNoisyFlow && o.subjectMotionConfidence >= .6f }
        val cameraSafe = minOf(cameraCeiling ?: bounds.maxExposureNs,
            stabilityCeiling ?: exploration, evidence.driftNs ?: bounds.maxExposureNs,
            // A recent two-axis displacement measurement can veto old stability.
            // Noise-only adjacent pairs have no ceiling and do not veto.
            if (stabilityCeiling == null || recentDrift) adjacentStability ?: bounds.maxExposureNs else bounds.maxExposureNs)
        val originalCeiling = minOf(bounds.maxExposureNs, cameraSafe,
            subjectCeiling ?: bounds.maxExposureNs).coerceAtLeast(bounds.minExposureNs)
        val ceiling = BnAutoFlickerSafetyPolicy.ceilingNs(
            originalCeilingNs = originalCeiling,
            lightPeriodNs = flicker.periodNs,
            minStreamFrameDurationNs = limits.minStreamFrameDurationNs,
            maxFrameDurationNs = limits.maxFrameDurationNs,
            sustainedNonMotionNs = if (state.nonMotionSinceNs > 0L)
                (o.timestampNs - state.nonMotionSinceNs).coerceAtLeast(0L) else 0L,
            recentMotion = holdMoving || recentDrift || evidence.driftNs != null || uncertainMotion > 0 || motionEvidence == BnAutoMotionEvidence.Status.MOVING,
            measuredCameraCeilingNs = o.cameraMotionCeilingNs.takeIf {
                motionEvidence != BnAutoMotionEvidence.Status.LIGHT_MODULATION && o.cameraMotionConfidence >= 0.18f
            },
            measuredSubjectCeilingNs = o.subjectMotionCeilingNs.takeIf {
                motionEvidence != BnAutoMotionEvidence.Status.LIGHT_MODULATION && o.subjectMotionConfidence >= 0.18f
            }
        ).coerceAtMost(bounds.maxExposureNs)
        // Corrections are bounded against the exposure that generated this RAW frame.
        // A submitted target is not evidence that the HAL has realized that product.
        val errorEv = log2(desired / product)
        val deadbandEv = when {
            revised -> .004
            spatial != null -> .018 + .035*(1-spatial.bodyConfidence)
            else -> maxOf(.08, midSnr?.takeIf { it > 0 }?.let { log2(1+1/it).coerceAtMost(.25) } ?: .08)
        }
        // Fast on a proven scene step; conservative around the noise floor. All steps
        // are measured in EV and stay bounded to prevent request/feedback oscillation.
        val riseEv = if (errorEv >= 0.60) maxOf(0.75, 1.40 * confidence) else 0.75 * confidence
        val fallEv = if (errorEv <= -0.60) -maxOf(0.90, 1.60 * confidence) else -1.0 * confidence
        val correction = if (abs(errorEv) < deadbandEv) 0.0 else errorEv.coerceIn(
            if (urgentClip) -2.0 else fallEv, riseEv)
        val clipAuthority = spatial?.let { SpatialMetering.smooth((it.clipped-.20)/.30) }
            ?: if (urgentClip) 1.0 else 0.0
        val previewMaximumProduct = limits.minStreamFrameDurationNs.toDouble() * bounds.maxIso
        // Once warm preview is physically saturated, additional photons belong to the exact
        // single still exposure. Do not repeatedly rebuild the same saturated preview request.
        val targetProduct = if (product >= previewMaximumProduct * 0.98 && desired > product)
            desired else if (continuousTransitions) {
                // Filter noise at the physical endpoint, not by holding each intermediate ramp
                // point. A 0.20 EV submission threshold would discard the small smooth steps.
                val goal = if (abs(errorEv) < deadbandEv &&
                    abs(log2(previous.exposureProduct / product)) < deadbandEv) previous.exposureProduct else desired
                val next = BnAutoExposureTrajectory.nextProduct(previous.exposureProduct, product, goal,
                    feedbackIntervalNs, observedFramePeriodNs, confidence, urgentClip,
                    touchActive = spatial?.intent?.target != null,
                    clipAuthority = clipAuthority)
                // The allocator rounds sensitivity up. At a held shutter a descending
                // sub-ISO step would round back to the same request forever.
                if (next < previous.exposureProduct && previous.targetISO > bounds.minIso) {
                    val oneStep = previous.targetExposureNs.toDouble()*(previous.targetISO-1)
                    minOf(next,maxOf(goal,oneStep))
                } else next
            } else product * 2.0.pow(correction)
        val conservative = requireNotNull(DefaultRawExposureAllocator.allocate(
            targetProduct, minOf(ceiling, limits.fallbackHandheldNs), bounds, flicker,
            preferHeldFlickerShutter = false))
        // Measurements are scoped by generation, physical sensor and RAW format.
        val samples = state.isoSamples
        o.measuredSo?.takeIf { it.size == 8 && it.all { x -> x.isFinite() && x >= 0 } }?.let {
            if (samples.size >= 48 && !samples.containsKey(o.iso)) samples.clear()
            samples[o.iso] = it
        }
        val limit = limits.analogLimitIso
        fun excess(iso: Int) = if (limit > 0) maxOf(0.0, log2(iso.toDouble()/limit)) else 0.0
        data class Prediction(val snr: Double, val chroma: Double, val source: String)
        val predictions = HashMap<DefaultRawExposureAllocation, Prediction>()
        fun predict(candidate: DefaultRawExposureAllocation): Prediction? {
            predictions[candidate]?.let { return it }
            val iso = candidate.sensitivityIso
            val ratio = candidate.realizedExposureProduct / product
            val signal = maxOf(1e-6, diffuse50 * ratio)
            val shadow = (o.p20 * ratio).coerceIn(1e-6, signal)
            val gain = iso.toDouble()/o.iso
            val param = o.candidateModel?.invoke(iso)?.takeIf { it.size == 8 && it.all { x -> x.isFinite() && x >= 0 } }
            val low = samples.floorEntry(iso)
            val high = samples.ceilingEntry(iso)
            val measured = low != null && high != null && high.key <= low.key*2.0 &&
                !(limit > 0 && low.key <= limit && high.key > limit)
            val left = param ?: if (measured) low!!.value else samples[o.iso]
            val right = if (param == null && measured) high!!.value else left
            val t = if (measured && low!!.key != high!!.key) (iso-low.key).toDouble()/(high.key-low.key) else 0.0
            val calibrated = param != null || measured
            val scale = if (calibrated) 1.0 else gain
            if (left == null && (noiseS == null || noiseO == null)) return null
            var yVar = 0.0
            var chromaVar = 0.0
            val m = o.colorMatrixWb?.takeIf { it.size == 9 }
            for (k in 0..3) {
                val col = if (k == 3) 2 else minOf(1,k)
                val r = m?.get(col) ?: if (col == 0) 1.0 else 0.0
                val g = m?.get(3+col) ?: if (col == 1) 1.0 else 0.0
                val b = m?.get(6+col) ?: if (col == 2) 1.0 else 0.0
                val y = .2126*r + .7152*g + .0722*b
                val w2 = if (col == 1) .25 else 1.0
                val s = (if (left == null) noiseS!! else left[2*k]*(1-t)+right!![2*k]*t)*scale
                val offset = maxOf((if (left == null) noiseO!! else left[2*k+1]*(1-t)+right!![2*k+1]*t)*scale*scale, o.quantizationVariance)
                yVar += w2*y*y*(s*signal+offset)
                chromaVar += w2*((r-g)*(r-g)+(b-g)*(b-g))*.5*(s*shadow+offset)
            }
            if (!yVar.isFinite() || !chromaVar.isFinite() || yVar <= 0 || chromaVar <= 0) return null
            return Prediction(signal/sqrt(yVar), sqrt(chromaVar),
                if (param != null) "PARAMETRIC" else if (measured) "OEM" else "LOCAL").also { predictions[candidate]=it }
        }
        val reference = predict(conservative)
        val scores = HashMap<DefaultRawExposureAllocation, Double>()
        val snrShort = reference?.snr
        val candidates = linkedMapOf<Pair<Long, Int>, DefaultRawExposureAllocation>()
        val rejected = linkedMapOf<String, Int>()
        var attempts = 0
        fun addCandidate(kind: String, ns: Long) {
            attempts++
            fun reject(why: String) {
                val key = "$kind/$why"
                rejected[key] = (rejected[key] ?: 0) + 1
            }
            if (ns !in bounds.minExposureNs..ceiling) return reject("bounds")
            val candidate = DefaultRawExposureAllocator.allocate(targetProduct, ns, bounds, flicker,
                preferHeldFlickerShutter = false) ?: return reject("invalid")
            if (candidate.frameDurationNs > limits.maxFrameDurationNs) return reject("frame")
            val key = candidate.exposureTimeNs to candidate.sensitivityIso
            if (candidates.putIfAbsent(key, candidate) != null) reject("duplicate")
        }
        val shortest = kotlin.math.ceil(targetProduct / bounds.maxIso).toLong()
            .coerceIn(bounds.minExposureNs, ceiling)
        val longest = kotlin.math.ceil(targetProduct / bounds.minIso).toLong()
            .coerceIn(shortest, ceiling)
        addCandidate("hand", conservative.exposureTimeNs)
        addCandidate("motion", ceiling)
        addCandidate("current", o.exposureNs)
        addCandidate("previous", previous.targetExposureNs)
        state.lastStableNs?.let { addCandidate("stable", it) }
        addCandidate("minIso", longest)
        if (limit > 0) addCandidate("analog", kotlin.math.ceil(targetProduct / limit).toLong())
        flicker.periodNs?.let { period ->
            for (i in 1..minOf(8L, ceiling / period)) addCandidate("period", i * period)
        }
        val span = log2(longest.toDouble() / shortest)
        val steps = kotlin.math.ceil(span * 3).toInt().coerceIn(1, 24)
        for (i in 0..steps) addCandidate("range", (shortest * 2.0.pow(span * i / steps)).toLong())
        // Shorter, ISO-limited alternatives remain comparable under real motion.
        if (shortest > bounds.minExposureNs) addCandidate("fast", maxOf(bounds.minExposureNs, shortest / 2))
        // A validated complete light period is no longer penalized as if it violated the
        // generic fallback shutter, but known camera/subject motion still limits it.
        val scoreCameraBound = if (ceiling > originalCeiling) maxOf(cameraSafe, ceiling) else cameraSafe
        val motionBound = minOf(scoreCameraBound, subjectCeiling ?: scoreCameraBound)
            .coerceAtLeast(bounds.minExposureNs)
        fun score(candidate: DefaultRawExposureAllocation): Double = scores.getOrPut(candidate) {
            val prediction = predict(candidate)
            val snr = prediction?.snr
            val gain = if (snr != null && snrShort != null && snrShort > 0) snr / snrShort else null
            val validatedLightPeriod = ceiling > originalCeiling &&
                candidate.exposureTimeNs <= (flicker.periodNs ?: 0L) &&
                flicker.isExposureAligned(candidate.exposureTimeNs)
            val extensionCost = if (candidate.exposureTimeNs > limits.fallbackHandheldNs && !validatedLightPeriod)
                (.10 - ((gain ?: 1.0) - 1)).coerceAtLeast(0.0) else 0.0
            val detailRisk = (candidate.exposureTimeNs.toDouble() / motionBound).pow(2)
            val baseRisk = (conservative.exposureTimeNs.toDouble() / motionBound).pow(2)
            val latency = maxOf(candidate.frameDurationNs, limits.minStreamFrameDurationNs).toDouble()
            val baseLatency = maxOf(conservative.frameDurationNs, limits.minStreamFrameDurationNs).toDouble()
            // The product already incorporates the measured highlight risk. Penalizing
            // projected clip a second time can select a much darker ISO-limited candidate.
            val naturalError = abs(log2(candidate.realizedExposureProduct / targetProduct))
            // Exposure is a box integration filter: at a known modulation period, its
            // residual sinusoidal response is |sin(pi*t/P)/(pi*t/P)|. Penalize that
            // physical flicker response rather than an arbitrary aligned-shutter bonus.
            val flickerResponse = flicker.periodNs?.let { period ->
                val phase = Math.PI * candidate.exposureTimeNs / period
                if (flicker.isExposureAligned(candidate.exposureTimeNs)) 0.0
                else abs(kotlin.math.sin(phase) / phase)
            } ?: 0.0
            val ev = excess(candidate.sensitivityIso)
            val analogCost = analogPenalty(ev, prediction != null && prediction.source != "LOCAL")
            val chromaGain = if (reference != null && prediction != null)
                ln(reference.chroma/prediction.chroma).coerceIn(-1.0,1.0) else 0.0
            val blurCost = when {
                holdMoving -> .35
                stabilityCeiling != null -> .7
                recovery -> .17
                else -> .10
            } + uncertainMotion
            val change = abs(log2(candidate.exposureTimeNs.toDouble() / previous.targetExposureNs))
            val photonGain = gain ?: sqrt(candidate.exposureTimeNs.toDouble() / conservative.exposureTimeNs)
            .8*ln(photonGain) + .2*chromaGain - analogCost - blurCost * (detailRisk - baseRisk) -
                extensionCost - .008 * change -
                0.08 * ln(latency / baseLatency) - naturalError -
                0.8 * flickerResponse * flickerResponse
        }
        // Choose among safe, equally exposed candidates. A tiny SNR or
        // hysteresis advantage must not reintroduce a sub-period shutter.
        val period = flicker.periodNs
        fun aligned(c: DefaultRawExposureAllocation): Boolean = period != null &&
            c.exposureTimeNs >= period && flicker.isExposureAligned(c.exposureTimeNs) &&
            abs(log2(c.realizedExposureProduct / targetProduct)) <= 0.04 && score(c).isFinite()
        fun even(c: DefaultRawExposureAllocation): Boolean = period != null &&
            ((c.exposureTimeNs + period / 2) / period) % 2L == 0L
        val alignedBest = if (period != null) candidates.values.asSequence().filter(::aligned)
            .maxByOrNull(::score) else null
        val cycleBest = if (fullCycle && alignedBest != null) candidates.values.asSequence()
            .filter { aligned(it) && even(it) }.maxByOrNull(::score) else null
        val best = cycleBest ?: alignedBest ?: candidates.values.maxByOrNull(::score) ?: conservative
        // Retain a close candidate only on the same safe timing raster.
        val held = candidates.values.firstOrNull { it.exposureTimeNs == previous.targetExposureNs }
            ?.takeIf { (alignedBest == null || aligned(it)) && (cycleBest == null || even(it)) &&
                score(it).isFinite() && score(it) >= score(best) - 0.04 }
        val allocation = held ?: best
        if (stabilityCeiling != null) state.lastStableNs = allocation.exposureTimeNs
        val selected = predict(allocation)
        val snrLong = selected?.snr
        val snrGain = if (snrShort != null && snrLong != null && snrShort > 0) snrLong / snrShort else null
        val snrRejected = stabilityCeiling != null && ceiling > limits.fallbackHandheldNs &&
            allocation.exposureTimeNs <= limits.fallbackHandheldNs && (snrGain ?: 1.0) < 1.10
        val frameDuration = maxOf(allocation.exposureTimeNs, limits.minStreamFrameDurationNs,
            allocation.frameDurationNs).coerceAtMost(limits.maxFrameDurationNs)
        val requestError = log2(desired/previous.exposureProduct)
        val urgency = BnAutoExposureTrajectory.urgency(requestError,clipAuthority)
        val effectiveGain = if (abs(requestError) > 1e-6)
            log2(targetProduct/previous.exposureProduct)/requestError else 0.0
        val result = BnAutoExposureDecision(allocation.exposureTimeNs, allocation.sensitivityIso,
            frameDuration,
            when {
                urgentClip -> "SENSOR_CLIPPING"
                snrRejected -> "NO_MEANINGFUL_PREDICTED_SNR_GAIN"
                stabilityCeiling != null && ceiling == stabilityCeiling -> "MEASURED_DETAIL_STABILITY"
                adjacentStability != null && ceiling == adjacentStability -> "RAW_DETAIL_MOTION_BOUND"
                subjectCeiling != null && ceiling == subjectCeiling -> "SUBJECT_MOTION"
                cameraCeiling != null && ceiling == cameraCeiling -> "CAMERA_MOTION"
                cameraCeiling == null && allocation.exposureTimeNs >= ceiling -> "LENS_STABILITY_FALLBACK"
                limit > 0 && allocation.sensitivityIso > limit -> "ABOVE_ANALOG_GAIN_LIMIT"
                else -> allocation.limitingConstraint
            }, confidence.toFloat(),
            "natural_distribution;sceneClass=$sceneClass;contrastEv=$contrastEv;pointSources=${o.pointSourceFraction};" +
                "sceneBody=$sceneBody;diffuse98=$diffuse98;focusChanging=${o.focusChanging};" +
                "fallback=$fallback;actualProduct=$product;adaptiveEv=$adaptive;profileEv=$profile;" +
                (spatial?.summary(contextEv, log2(product))?.plus(";") ?: "") +
                "channelClip=${o.channelClipFractions};urgent=$urgentClip;subjectErrorEv=${log2(subjectTarget/product)};" +
                "clipAuthority=$clipAuthority;trajectoryGain=$effectiveGain;attackEvPerSec=${3+9*urgency};releaseEvPerSec=3;" +
                "goalEv=$errorEv;plannedEv=${log2(allocation.realizedExposureProduct/product)};" +
                "subjectTarget=$subjectTarget;highlightEv=$highlightEv;diffuseClip=$clipping;userEv=$user;" +
                "targetProduct=$desired;trajectoryProduct=$targetProduct;plannedProduct=${allocation.realizedExposureProduct};" +
                "targetErrorEv=${log2(allocation.realizedExposureProduct / desired)};unconstrainedNs=${desired / bounds.minIso};" +
                "cameraCeilingNs=$cameraSafe;subjectCeilingNs=$subjectCeiling;finalCeilingNs=$ceiling;" +
                "beforeFilter=$attempts;rejected=$rejected;lowLightRecovery=$recovery;flowAgeNs=${o.flowAgeNs};" +
                "cameraConfidence=${o.cameraMotionConfidence};subjectConfidence=${evidence.strength};" +
                "motionReliability=${evidence.reliability};normalizedResidual=${evidence.residual};" +
                "stabilityConfidence=${evidence.reliability * (stabilitySpan / 750e6).coerceIn(0.0,1.0)};" +
                "analogLimit=$limit;analogExcessEv=${excess(allocation.sensitivityIso)};candidateNoise=${selected?.source};" +
                "lumaSnr=$snrLong;shadowChromaSigma=${selected?.chroma};candidateCount=${candidates.size};selectedUtility=${score(allocation)};held=${held != null};" +
                "referenceExposureNs=${conservative.exposureTimeNs};referenceIso=${conservative.sensitivityIso};bounded_feedback;noiseModel=${noiseS != null && noiseO != null};motionEvidence=$motionEvidence;" +
                "detailSafeCeilingNs=$stabilityCeiling;detailEvidence=$detailEvidence;flickerCeilingNs=$ceiling;originalCeilingNs=$originalCeiling;" +
                "stabilitySpanNs=$stabilitySpan;longDetailEvidence=$longDetailEvidence;" +
                "flickerFrequency=${flicker.frequency};fullCycle=$fullCycle;" +
                "predictedShadowSnrShort=$snrShort;predictedShadowSnrLong=$snrLong;predictedSnrGain=$snrGain",
            meteringRevision = intent?.generation ?: -1L,
            fullCycleFrequency = if (fullCycle) flicker.frequency else RawFlickerFrequency.NONE)
        state.decision = result
        return result
    }
    private fun projectedDiffuseClipping(o: BnAutoObservation, ratio: Double): Double? {
        val channels = o.channelSamples ?: return null
        if (channels.size != 4 || channels.any { it.size != o.sampleCount }) return null
        val mask = o.pointSourceMask?.takeIf { it.size == o.sampleCount }
        var count = 0
        val clipped = IntArray(4)
        for (i in 0 until o.sampleCount) {
            if (mask?.get(i) == true) continue
            count++
            for (channel in 0..3) if (channels[channel][i] * ratio >= 0.98) clipped[channel]++
        }
        return if (count > 0) clipped.max().toDouble() / count else null
    }
}

/** Significance test in the physical RAW domain; camera/subject flow remains the motion estimator. */
object BnAutoMotionEvidence {
    // LIGHT_MODULATION is neither motion nor proof of a stable scene.
    enum class Status { UNAVAILABLE, MOVING, STABLE, NOISE_DOMINATED, LIGHT_MODULATION }

    /** Noise-weighted displacement bound in full sensor pixels, never compact-grid pixels.
     * Both axes and at least eight scene regions must contain significant local gradients.
     * Flat/noisy scenes and the aperture problem deliberately cannot authorize a long shutter.
     */
    fun detailSafeCeiling(previous: BnAutoObservation?, current: BnAutoObservation,
        onSignificantDrift: (() -> Unit)? = null,
        diagnostic: ((String) -> Unit)? = null): Long? {
        val prior = previous ?: return null
        val a = prior.sensorLumaSamples ?: return null
        val b = current.sensorLumaSamples ?: return null
        val gx = prior.sensorGradientX ?: return null
        val gy = prior.sensorGradientY ?: return null
        val s0 = prior.noiseSlope ?: return null
        val o0 = prior.noiseOffset ?: return null
        val s1 = current.noiseSlope ?: return null
        val o1 = current.noiseOffset ?: return null
        val dt = current.timestampNs - prior.timestampNs
        if (a.size != 3072 || b.size != a.size || gx.size != a.size || gy.size != a.size ||
            dt !in 5_000_000L..2_000_000_000L || listOf(s0, o0, s1, o1).any { !it.isFinite() || it < 0 }) return null
        val ratio = current.exposureNs.toDouble() * current.iso / (prior.exposureNs.toDouble() * prior.iso)
        if (!ratio.isFinite() || ratio !in 0.25..4.0) return null
        var xx = 0.0; var yy = 0.0; var xy = 0.0; var xd = 0.0; var yd = 0.0
        val regions = BooleanArray(12)
        var count = 0
        var changed = 0
        for (i in a.indices) {
            val expected = a[i] * ratio
            if (!expected.isFinite() || !b[i].isFinite() || expected !in 0.0..0.85 || b[i] !in 0.0..0.85) continue
            val variance = ((s1 * b[i] + o1 + current.quantizationVariance) +
                ratio * ratio * (s0 * a[i] + o0 + prior.quantizationVariance)) / 4
            val x = gx[i] * ratio; val y = gy[i] * ratio
            if (!x.isFinite() || !y.isFinite() || variance <= 0) continue
            // Two independent CFA-cell means, each averaging four sites, divided by 4 pixels.
            val gradientNoise = ratio * ratio * (s0 * a[i] + o0 + prior.quantizationVariance) / 32
            if (x * x + y * y < 8 * gradientNoise) continue
            val delta = b[i] - expected
            if (abs(delta) > 3 * sqrt(variance)) changed++
            xx += x * x / variance; yy += y * y / variance; xy += x * y / variance
            xd += x * delta / variance; yd += y * delta / variance
            regions[(i / 64 / 16) * 4 + (i % 64 / 16)] = true
            count++
        }
        diagnostic?.invoke("samples:$count,regions:${regions.count { it }},changed:$changed")
        if (count < 128 || regions.count { it } < 8 || changed.toDouble() / count > 0.02) return null
        val determinant = xx * yy - xy * xy
        val smallestEigenvalue = (xx + yy - sqrt((xx - yy) * (xx - yy) + 4 * xy * xy)) / 2
        if (determinant <= 0 || smallestEigenvalue < 25) return null
        val dx = (yy * xd - xy * yd) / determinant
        val dy = (xx * yd - xy * xd) / determinant
        // 99% displacement uncertainty plus measured drift, with a <1 sensor-pixel detail budget.
        val drift = sqrt(dx * dx + dy * dy)
        val uncertainty = 2.58 * sqrt((xx + yy) / determinant)
        if (drift > uncertainty) onSignificantDrift?.invoke()
        val displacementUpper = drift + uncertainty
        if (!displacementUpper.isFinite() || displacementUpper <= 0) return null
        diagnostic?.invoke("samples:$count,regions:${regions.count { it }},changed:$changed," +
            "blurUpperPx:${displacementUpper * current.exposureNs / dt}")
        return (0.75 * dt / displacementUpper).toLong().takeIf { it > 0 }
    }

    class Measurement {
        var regions = 0
        var strength = 0.0
        var reliability = 0.0
        var residual = 0.0
        var driftNs: Long? = null
    }

    fun evaluate(previous: BnAutoObservation?, current: BnAutoObservation,
        measurement: Measurement = Measurement()): Status {
        if (current.focusChanging || previous?.focusChanging == true) return Status.UNAVAILABLE
        val prior = previous ?: return Status.UNAVAILABLE
        val a = prior.sensorLumaSamples ?: return Status.UNAVAILABLE
        val b = current.sensorLumaSamples ?: return Status.UNAVAILABLE
        val s0 = prior.noiseSlope ?: return Status.UNAVAILABLE
        val o0 = prior.noiseOffset ?: return Status.UNAVAILABLE
        val s1 = current.noiseSlope ?: return Status.UNAVAILABLE
        val o1 = current.noiseOffset ?: return Status.UNAVAILABLE
        if (a.size != b.size || a.size < 128 || listOf(s0, o0, s1, o1).any { !it.isFinite() || it < 0 } ||
            current.timestampNs - prior.timestampNs !in 1..500_000_000L) return Status.UNAVAILABLE
        val ratio = (current.exposureNs.toDouble() * current.iso) / (prior.exposureNs.toDouble() * prior.iso)
        if (!ratio.isFinite() || ratio !in 0.25..4.0) return Status.UNAVAILABLE
        // A coherent light pulse can change every RAW cell by >3 sigma without any motion.
        // Never use such a pulse to grant longer exposures; also never place a motion hold on it.
        if (RawIlluminationChangePolicy.consistentGlobalShift(
                a, b, ratio, s0, o0, s1, o1,
                prior.quantizationVariance, current.quantizationVariance
            )) return Status.LIGHT_MODULATION
        // Fit a small global translation on the previous frame's sensor gradients.
        // Subtract only a well-conditioned subpixel fit. Larger changes retain full authority.
        val gx = prior.sensorGradientX
        val gy = prior.sensorGradientY
        var dx = 0.0
        var dy = 0.0
        if (gx?.size == a.size && gy?.size == a.size) {
            var xx = 0.0
            var xy = 0.0
            var yy = 0.0
            var xd = 0.0
            var yd = 0.0
            for (i in a.indices) {
                val x = gx[i] * ratio
                val y = gy[i] * ratio
                val d = b[i] - a[i] * ratio
                val v = (s1*b[i] + maxOf(o1,current.quantizationVariance) +
                    ratio*ratio*(s0*a[i]+maxOf(o0,prior.quantizationVariance))) / 4 + 1e-14
                if (x*x+y*y < v || abs(d) > 5*sqrt(v + x*x+y*y)) continue
                xx += x*x/v
                xy += x*y/v
                yy += y*y/v
                xd += x*d/v
                yd += y*d/v
            }
            val det = xx*yy - xy*xy
            if (det > 25*(xx+yy)) {
                val u = (yy*xd-xy*yd)/det
                val v = (xx*yd-xy*xd)/det
                val shift = sqrt(u*u+v*v)
                if (shift > 3*sqrt((xx+yy)/det) && shift <= 1) {
                    dx = u
                    dy = v
                    measurement.driftNs = (.75*(current.timestampNs-prior.timestampNs)/shift).toLong()
                }
            }
        }
        val width = if (a.size == 3072) 64 else 16
        val row = BooleanArray(width)
        val pairs = IntArray(12)
        var left = false
        var changed = 0
        var count = 0
        var sum = 0.0
        var sumSq = 0.0
        var noise = 0.0
        for (i in b.indices) {
            val expected = if (measurement.driftNs == null) a[i]*ratio else
                (a[i] + dx*gx!![i] + dy*gy!![i])*ratio
            val actual = b[i]
            val x = i % width
            val above = row[x]
            row[x] = false
            if (x == 0) left = false
            if (!actual.isFinite() || !expected.isFinite() || actual >= .95 || expected >= .95) {
                left = false
                continue
            }
            val variance = ((s1*actual + maxOf(o1,current.quantizationVariance)) +
                ratio*ratio*(s0*a[i] + maxOf(o0,prior.quantizationVariance))) / 4
            val z = abs(actual - expected) / sqrt(maxOf(variance, 1e-14))
            measurement.residual += minOf(z, 12.0)
            row[x] = z > 3.5
            if (row[x]) {
                changed++
                if (left || above) pairs[(i*3/a.size)*4 + x*4/width]++
            }
            left = row[x]
            sum += actual
            sumSq += actual * actual
            noise += (s1 * actual + o1) / 4
            count++
        }
        if (count < 128) return Status.UNAVAILABLE
        measurement.residual /= count
        for (i in pairs.indices) if (pairs[i] >= 3) measurement.regions = measurement.regions or (1 shl i)
        measurement.strength = (pairs.max() / 12.0).coerceAtMost(1.0)
        if (pairs.max() >= 10 || (changed > .02*count && pairs.sum() >= .008*count)) {
            measurement.reliability = 1.0
            return Status.MOVING
        }
        val variance = (sumSq / count - (sum / count).pow(2)).coerceAtLeast(0.0)
        measurement.reliability = (1 - noise / count / maxOf(variance,1e-14)).coerceIn(0.0,1.0)
        return if (variance > 4 * noise / count && variance > 4.0 / (1023 * 1023)) Status.STABLE
            else Status.NOISE_DOMINATED
    }
}
