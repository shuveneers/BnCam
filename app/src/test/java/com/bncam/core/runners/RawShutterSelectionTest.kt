package com.bncam.core.runners

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.TotalCaptureResult
import android.media.RawFixtureImage
import com.bncam.core.buffer.*
import com.bncam.core.capture.*
import com.bncam.core.engine.*
import com.bncam.core.quality.*
import com.bncam.core.isp.raw.materializeWithOptionalObserver
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import sun.misc.Unsafe
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger

class RawShutterSelectionTest {
    private val now = 2_000_000_000L
    private val ring = FrameRingBuffer(6)
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").run {
        isAccessible = true
        get(null) as Unsafe
    }
    private val settings = CaptureSelectionSettings("Auto", 1, true, "Balanced", 0f, 5, "Auto",
        false, true, true, true, false, true)
    private val calls = AtomicInteger()

    @Before fun init() {
        FrameGenerationId.reset()
        FrameGenerationId.forceWarmState()
        ring.activateGeneration(1)
    }

    // Only Camera2/AHB delivery and the native sample are synthetic. Selection, version checks,
    // cache, timing, ownership, observer lookup and generation retirement run production code.
    @Suppress("UNCHECKED_CAST")
    private fun add(age: Long, epoch: Long = 7, format: Int = ImageFormat.RAW_SENSOR,
                    type: CameraRequestSubmissionType = CameraRequestSubmissionType.REPEATING): ZslFramePair {
        val ts = now - (age + 30) * 1_000_000
        val entries = ring.javaClass.getDeclaredField("buffer").run {
            isAccessible = true
            get(ring) as Array<ZslFramePair>
        }
        val index = ring.javaClass.getDeclaredField("completeByTimestamp").run {
            isAccessible = true
            get(ring) as TreeMap<Long,ZslFramePair>
        }
        val id = CameraRequestIdentity(1, epoch)
        val snapshot = ControlRequestSnapshot(id, ControlRequestState.create(), type, "test", "auto", "auto", 1)
        return entries.first { it.timestamp == 0L }.apply {
            timestamp = ts
            frameVersion = ts
            this.format = format
            generationId = 1
            sensorTimestampComparableToElapsedRealtime = true
            pairCompleteElapsedNs = ts + 30_000_000
            rollingShutterSkewNs = 10_000_000
            controlRequestEpoch = epoch
            requestProvenance = FrameRequestProvenance(id, snapshot)
            sensorMetadataSnapshot = rawTestMetadata(ts)
            image = (unsafe.allocateInstance(RawFixtureImage::class.java) as RawFixtureImage).apply { timestamp = ts }
            hardwareBuffer = unsafe.allocateInstance(HardwareBuffer::class.java) as HardwareBuffer
            metadata = unsafe.allocateInstance(TotalCaptureResult::class.java) as TotalCaptureResult
            index[ts] = this
        }
    }

    private fun domain(frame: ZslFramePair): RawFrameDomain {
        check(frame.isLeased && frame.image!!.timestamp == frame.timestamp)
        val m = frame.sensorMetadataSnapshot!!
        return RawFrameDomain(frame.frameVersion, frame.timestamp, frame.generationId, frame.controlRequestEpoch,
            m.sensorIdentity, m.staticFingerprint, frame.format, 0, listOf(4096, 3072), 4095, List(4) { 64f },
            m.exposureTimeNs!!, m.sensitivityIso!!, 100, 1.8f, m.colorCorrectionGains, 0,
            frame.requestProvenance!!.snapshot.submissionType == CameraRequestSubmissionType.REPEATING, m.frameNumber)
    }

    @Test fun clippingReferenceRequiresIdenticalPublicationAndCoverage() {
        val frame = add(10)
        val view = RawAnalysisDomain(RawBox(0,0,4096,3072),null,"AUTO",emptyList(),"OEM",null,null)
        val key = ring.leaseFrame(frame)!!.use {
            domain(frame).copy(geometry=listOf(4096,3072,0,0,4096,3072),analysis=view)
        }
        val stats = mapOf("framesUsedForDng" to "1","singleFrameAnchorPayloadPreserved" to "1",
            "payloadWhiteLevel" to "4095","width" to "4096","height" to "3072",
            "raw16FullStatsSource" to "BOUNDED_SAMPLE_SINGLE_GPU_FAST_PATH","fullRaw16SaturatedCount" to "29")
        val gpu = mapOf("rawPublicationTimestampNs" to key.timestamp.toString(),"rawWorkingLeft" to "0","rawWorkingTop" to "0","rawWorkingWidth" to "4096",
            "rawWorkingHeight" to "3072","rawPublicationWhite" to "4095","rawOriginalAtPayloadWhite" to "58684")
        assertNull(highlightReference(key,stats,emptyMap()))
        assertNull(highlightReference(key.copy(timestamp=key.timestamp+1),stats,gpu))
        assertEquals(58684.0/(4096*3072),highlightReference(key,stats,gpu)!!.second,1e-12)
        val exact = stats + ("raw16FullStatsSource" to "FULL_FRAME_CPU_EXACT")
        assertEquals(29.0/(4096*3072),highlightReference(key,exact,gpu)!!.second,1e-12)
        assertNull(highlightReference(key.copy(white=1023),exact,gpu))
        assertNull(highlightReference(key.copy(format=ImageFormat.RAW10),exact,gpu))
        assertNull(highlightReference(key,exact+("framesUsedForDng" to "2"),gpu))
        assertNull(highlightReference(key,stats,gpu+("rawWorkingLeft" to "1")))
        assertNull(highlightReference(key.copy(analysis=view.copy(view=RawBox(2,0,4094,3072))),exact,gpu))
    }

    private fun pixels(sharp: Double) = FrameCandidatePixelMetrics(true, sharp, .28, .01, .01, .2, .1, "fixture")
    private fun pin(p: ZslFramePair) = FrameRingBuffer.LeasedCandidate(p, ring.leaseFrame(p)!!, p.frameVersion, p.timestamp)

    private suspend fun select(p: ZslFramePair, bias: String = "Balanced", transition: Long = -1, logging: Boolean = true,
                               sample: (ZslFramePair) -> Double = { if (it === p) .2 else .9 }): FrameRingBuffer.LeasedCandidate {
        val held = pin(p)
        return try {
            RawShutterSelection.choose(ring, held, now, settings.copy(frameBias = bias), FocusCaptureContext(), logging,
                { c, age -> ZslCaptureCandidateEvidence(c.frameVersion, age, false, false, false, transition == 0L || c.timestampNs == transition, false) },
                ::domain, { _, frame -> calls.incrementAndGet(); pixels(sample(frame)) }).first
        } catch (e: Throwable) {
            held.lease.release()
            throw e
        }
    }

    @Test fun bayerMeasurementDeterminesActualLeaseAndReportsMargin() = runBlocking {
        for (fmt in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            val recent = add(10, format = fmt)
            val older = add(38, format = fmt)
            val data = RawAnalysisDomain(RawBox(0,0,4096,3072), null, "AUTO", emptyList(), "OEM", null, 1)
            for (profile in listOf("Balanced","Recency")) {
                val (winner, decision) = RawShutterSelection.choose(ring, pin(recent), now,
                    settings.copy(frameBias = profile), FocusCaptureContext(), true,
                    { c, age -> ZslCaptureCandidateEvidence(c.frameVersion, age, false, false, false, false, false) },
                    ::domain, { _, frame ->
                        val sharp = if (frame === recent) .096 else .387
                        val raw = RawQualityEvidence(FloatArray(5000).apply {
                            this[0]=1f
                            this[33]=sharp.toFloat()
                            this[34]=.90f
                            this[39]=.01f
                            this[41]=.95f
                        }, data, 0)
                        pixels(sharp).copy(raw = raw)
                    })
                winner.lease.use {
                    val d = checkNotNull(decision)
                    assertSame(if (profile == "Recency") recent else older, it.pair)
                    assertSame(it.pair, d.analysis.frame)
                    assertSame(it.pair, d.result.selected.candidate.frame)
                    assertEquals("margin_vs_nearest", d.metrics["rawScoreBasis"])
                    assertEquals(1, d.result.ranked.size)
                    assertEquals(2, d.metrics["rawEligibleCandidateCount"])
                    assertEquals(2, d.metrics["rawQualityEvaluatedCandidateCount"])
                    val firstAge = d.metrics["rawNewestScoredAgeMs"] as Double
                    val lastAge = d.metrics["rawOldestScoredAgeMs"] as Double
                    assertEquals(28.0, lastAge - firstAge, .001)
                    assertEquals(if (profile == "Recency") firstAge else lastAge,
                        d.metrics["rawAnchorAgeAtShutterMs"] as Double, .001)
                    assertEquals(0, d.metrics["candidateLeaseOutstandingCount"])
                    if (profile == "Balanced") {
                        assertEquals("detail", d.metrics["rawDominantFactor"])
                        assertTrue((d.metrics["rawSelectedScore"] as Double) > 0)
                    } else assertEquals(2, d.metrics["rawQualityCacheHits"])
                }
            }
            assertEquals(0, ring.leasedFrameCount())
            ring.clear()
        }
    }

    @Test fun nearbySharpWinnerAndCacheHitForBothRawFormats() = runBlocking {
        for (fmt in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            val recent = add(10, format = fmt)
            val sharp = add(42, format = fmt)
            add(145, format = fmt)
            add(20, epoch = 9, format = fmt)
            add(24, format = fmt, type = CameraRequestSubmissionType.ONE_SHOT)
            calls.set(0)
            for (bias in listOf("Balanced", "Sharpness", "Recency")) {
                val winner = select(recent, bias)
                assertSame(if (bias == "Recency") recent else sharp, winner.frame)
                assertEquals(1, ring.leasedFrameCount())
                assertEquals(1, winner.frame.pinCount)
                winner.lease.release()
            }
            assertEquals(2, calls.get())
            assertEquals(0, ring.leasedFrameCount())
            ring.clear()
        }
    }

    @Test fun exposureTransitionDoesNotWinThroughSharpness() = runBlocking {
        val recent = add(8)
        val older = add(30)
        val result = select(recent, transition = older.timestamp)
        assertSame(recent, result.frame)
        result.lease.release()
        assertEquals(1, calls.get())
    }

    @Test fun stableTierWinsThenBestTransitionThenNearestEvenWithoutPixels() = runBlocking {
        for (fmt in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            val recent = add(6, format = fmt)
            val sharper = add(33, format = fmt)
            select(recent, transition = sharper.timestamp).lease.use { assertSame(recent, it.pair) }
            select(recent, transition = 0L).lease.use { assertSame(sharper, it.pair) }
            recent.qualityEvidence.clear()
            sharper.qualityEvidence.clear()
            select(recent, transition = 0L) { Double.NaN }.lease.use { assertSame(recent, it.pair) }
            assertEquals(0, ring.leasedFrameCount())
            ring.clear()
        }
    }

    @Test fun shutterSafeIsoMismatchRemainsAdmissibleAsLastResort() {
        val p = add(8)
        val m = p.sensorMetadataSnapshot!!
        ring.setSelectionExposureConstraint(1, p.format, m.exposureTimeNs!!, m.sensitivityIso!! * 2, "test")
        assertFalse(ring.realizesSelectionTarget(p))
        ring.leaseWarmWindow(now, 1, p.format, 4).single().lease.use { assertSame(p, it.pair) }
        ring.setSelectionExposureConstraint(1, p.format, m.exposureTimeNs!!, m.sensitivityIso, "test")
        assertTrue(ring.realizesSelectionTarget(p))
    }

    @Test fun invalidReferenceAndMissingEvidenceKeepShutter() = runBlocking {
        val recent = add(8)
        add(35)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 1.1)) {
            val winner = select(recent) { if (it === recent) bad else 1.0 }
            assertSame(recent, winner.frame)
            winner.lease.release()
        }
    }

    @Test fun noCandidatesSingleAndDegradedFallback() = runBlocking {
        assertTrue(ring.leaseWarmWindow(now, 1, ImageFormat.RAW_SENSOR, 4).isEmpty())
        val recent = add(10)
        select(recent).lease.use { assertSame(recent, it.pair) }
        assertFalse(RawShutterSelection.nearby(121.0, 8.0, 0))
        assertFalse(RawShutterSelection.nearby(18.0, 8.0, -300_000_000))
        assertFalse(RawShutterSelection.canCompare(true, true, false, true))
        assertFalse(RawShutterSelection.canCompare(false, false, false, false))
    }

    @Test fun exactFlashLongExposureEpochAndBurstAreIsolated() = runBlocking {
        for (type in listOf(CameraRequestSubmissionType.ONE_SHOT, CameraRequestSubmissionType.BURST)) {
            val exact = add(5, 47, type = type)
            val neighbor = add(9, 48)
            assertFalse(RawShutterSelection.canCompare(true, false, true, false))
            assertFalse(RawShutterSelection.canCompare(true, true, true, false))
            ring.awaitAndLeaseExactRequestFrame(exact.timestamp, 1, 47, exact.format)!!.use { assertSame(exact, it.pair) }
            ring.awaitAndLeaseExactRequestEpochFrame(1, 47, exact.format, 5)!!.use { assertSame(exact, it.pair) }
            ring.leaseWarmWindow(now, 1, exact.format, 4).single().lease.use { assertSame(neighbor, it.pair) }
            select(exact).lease.use { assertSame(exact, it.pair) }
            assertEquals(0, calls.get())
            ring.clear()
        }
    }

    @Test fun firstValidColdRawPairExcludesStillAndStaleAndKeepsOnePin() {
        for (fmt in listOf(ImageFormat.RAW10, ImageFormat.RAW_SENSOR)) {
            fun first() = ring.leaseFirstValidRepeating(now, now + 90_000_000, 1, fmt, 180.0, 220.0)
            assertNull(first())
            add(-5, format = fmt, type = CameraRequestSubmissionType.ONE_SHOT)
            add(600, format = fmt).pairCompleteElapsedNs = now + 6_000_000
            assertNull(first())
            val earlier = add(-20, format = fmt)
            add(-50, format = fmt)
            first()!!.lease.use {
                assertSame(earlier, it.pair)
                assertFalse(NearZslEligibilityPolicy.isFullyPreShutter(it.pair, now))
                val boundary = NearZslAnchorAdmissionPolicy.effectiveShutterForFirstValidRepeatingFrame(
                    now, NearZslEligibilityPolicy.calculateFullExposureEndNs(it.pair), it.pair.pairCompleteElapsedNs, true)
                assertTrue(NearZslEligibilityPolicy.isFullyPreShutter(it.pair, boundary.timestampNs, boundary.domain))
                assertEquals(1, ring.leasedFrameCount())
            }
            assertEquals(0, ring.leasedFrameCount())
            ring.clear()
        }
    }

    @Test fun clockDomainsAndRollingExposureStaySeparate() {
        val p = add(12)
        assertEquals(12.0, NearZslEligibilityPolicy.ageMs(p, now)!!, .0001)
        assertFalse(NearZslEligibilityPolicy.isFullyPreShutter(p, now - 13_000_000))
        p.sensorTimestampComparableToElapsedRealtime = false
        p.pairCompleteElapsedNs = 700_000_000_000
        assertEquals(5.0, NearZslEligibilityPolicy.ageMs(p, 700_005_000_000)!!, .0001)
        assertFalse(NearZslEligibilityPolicy.isFullyPreShutter(p, now))
        assertTrue(NearZslEligibilityPolicy.notStale(p, 701_999_999_999))
        assertFalse(NearZslEligibilityPolicy.notStale(p, 702_000_000_000))
    }

    @Test fun cancellationNativeErrorAndLensSwitchReleaseEveryLease() = runBlocking {
        val raw = add(3)
        add(35)
        select(raw) { error("optional native sample") }.lease.use { assertSame(raw, it.pair) }
        assertEquals(0, ring.leasedFrameCount())
        ring.clear()
        supervisorScope {
            val failure = CancellationException("cancel")
            val p = add(4)
            add(34)
            val attempt = async { select(p) { throw failure } }
            assertTrue(runCatching { attempt.await() }.isFailure)
            assertEquals(0, ring.leasedFrameCount())
            ring.clear()
        }
        val p = add(6)
        add(40)
        val image = p.image as RawFixtureImage
        val result = runCatching { select(p) {
            ring.activateGeneration(2)
            assertFalse(image.closed)
            .9
        } }
        assertTrue(result.isFailure)
        assertTrue(image.closed)
        assertEquals(0, ring.leasedFrameCount())
        assertEquals(ring.deferredCloseCount, ring.completedDeferredCloseCount)
    }

    @Test fun anchorLastAndQueueRejectionAfterOwnershipTransfer() = runBlocking {
        val recent = add(4)
        add(26)
        add(50)
        val winner = select(recent)
        val supports = ring.queryAndLeaseCandidates(now, 2, excludeFrameVersions = setOf(winner.frameVersion),
            expectedFormat = recent.format)
        val burst = supports + winner
        assertEquals(3, burst.distinctBy { it.timestampNs }.size)
        assertSame(winner.frame, burst.last().frame)
        val moved = burst.map { it.lease.transfer() }
        burst.forEach { it.lease.release() }
        assertTrue(moved.all { it.pair.pinCount == 1 })
        ring.clear()
        moved.forEach { it.release(); it.release() }
        assertEquals(0, ring.leasedFrameCount())
        assertEquals(3, ring.completedDeferredCloseCount)
    }

    @Test fun observerIsIndependentAndReleasedEvenOnNativeFailure() {
        val anchor = add(12)
        pin(anchor).lease.use {
            fun render(throws: Boolean = false) = SpectraObserver.withObserver(ring, anchor, true, true,
                null, null, ::domain) { other, consumed ->
                if (throws) error("native")
                val timestamp = other?.timestamp
                assertTrue(other == null || other.isLeased)
                consumed()
                assertFalse(other?.isLeased == true)
                timestamp
            }
            assertNull(render())
            val earlier = add(42)
            add(15, epoch = 8)
            assertEquals(earlier.timestamp, render())
            assertTrue(runCatching { render(true) }.isFailure)
            assertEquals(1, ring.leasedFrameCount())
        }
        assertEquals(0, ring.leasedFrameCount())
    }

    @Test fun observerRequiresMatchingPhysicalDomainAndUniqueIdentity() {
        val p = add(12)
        val a = pin(p).lease.use { domain(p) }
        val q = add(22)
        val b = pin(q).lease.use { domain(q) }
        assertNull(a.rejection(b, true))
        for (bad in listOf(a, b.copy(sensor = SensorIdentity("5","5",null,SensorAuthorityType.STANDALONE)),
            b.copy(epoch = 8), b.copy(generation = 2), b.copy(geometry = listOf(1,2)), b.copy(cfa = 3),
            b.copy(white = 1023), b.copy(black = listOf(0f)), b.copy(exposure = 1), b.copy(iso = 800),
            b.copy(gains = null), b.copy(gains = List(4) { 1f }), b.copy(boost = 120), b.copy(format = ImageFormat.RAW10), b.copy(timestamp = 1))) {
            assertNotNull(a.rejection(bad, true))
        }
    }

    @Test fun preferencesChangeWinnerAndMarginalOldGainLoses() {
        fun candidate(index: Int) = HeuristicCandidate(ZslFramePair(), index, now - index, -10.0 - 20*index, .6, .6,
            evScore = .6, alignabilityScore = .7, clippingScore = .6, isStable = true, metadataComplete = true,
            focusState = 2, aeState = 2, awbState = 2)
        val near = candidate(0)
        val old = candidate(1)
        fun winner(bias: String, other: HeuristicCandidate, track: Boolean = false, focus: Boolean = true) =
            FrameSelectionEngine.selectBestCandidate(listOf(near, other), 120.0, rawShutter = true,
                nearZslFocusSelectionEnabled = focus,
                focusCaptureContext = if (track) FocusCaptureContext(FocusOwner.TRACK_PINNED,
                    FocusTrackingPhase.TRACKING, .9f) else FocusCaptureContext(),
                settings = settings.copy(frameBias = bias).resolveBias()).selected.candidate.index
        assertEquals(1, winner("Motion", old.copy(motionScore = 1.0, sharpnessScore = .4)))
        assertEquals(0, winner("Balanced", old.copy(motionScore = 1.0, sharpnessScore = .4)))
        assertEquals(1, winner("Exposure", old.copy(evScore = 1.0, clippingScore = 1.0, sharpnessScore = .4)))
        assertEquals(0, winner("Sharpness", old.copy(evScore = 1.0, clippingScore = 1.0, sharpnessScore = .4)))
        assertEquals(1, winner("Balanced", old.copy(trackedRoi = true, measuredFocus = .96, sharpnessScore = .3), true))
        assertEquals(0, winner("Balanced", old.copy(trackedRoi = true, measuredFocus = .96, sharpnessScore = .3), true, false))
        assertEquals(0, winner("Balanced", old.copy(deltaMs = -117.0, sharpnessScore = .61)))
        assertEquals(0, winner("Sharpness", old.copy(deltaMs = -130.0, sharpnessScore = 1.0)))
        val pool = listOf(near, old, candidate(2), candidate(3))
        val profile = settings.resolveBias()
        fun run() = FrameSelectionEngine.selectBestCandidate(pool, 120.0, rawShutter = true, settings = profile)
        repeat(2000) { run() }
        val ns = kotlin.system.measureNanoTime { repeat(10000) { check(run().selected.candidate.index == 0) } }
        println("RAW four-candidate scoring ns/decision=" + ns / 10000)
    }

    @Test fun observerRetryUsesOnlyTheAnchorAndNeverSwallowsCancellation() {
        for (outcome in listOf("success", "null", "exception", "cancel", "disabled")) {
            var released = false
            val attempts = mutableListOf<Boolean>()
            val result = runCatching {
                materializeWithOptionalObserver(outcome != "disabled", { released = true }) { dual ->
                    attempts.add(dual)
                    assertEquals(!dual, released)
                    if (!dual) "anchor" else when (outcome) {
                        "null" -> null
                        "exception" -> error("optional import")
                        "cancel" -> throw CancellationException()
                        else -> "anchor"
                    }
                }
            }
            assertTrue(released)
            if (outcome == "cancel") assertTrue(result.exceptionOrNull() is CancellationException)
            else assertEquals("anchor", result.getOrThrow())
            assertEquals(when (outcome) {
                "cancel", "success" -> listOf(true)
                "disabled" -> listOf(false)
                else -> listOf(true, false)
            }, attempts)
        }
    }

    @Test fun focusEvidenceDistinguishesConfidentSoftFromSharp() {
        val sharp = FocusMetrics(.8f, .9f, FocusConfidenceState.CONFIDENT_SHARP, 2, 1f, 0, null, now)
        assertTrue(RawShutterSelection.focusEvidence(sharp)!! > 0)
        assertTrue(RawShutterSelection.focusEvidence(sharp.copy(confidenceState = FocusConfidenceState.CONFIDENT_SOFT))!! < 0)
        assertNull(RawShutterSelection.focusEvidence(sharp.copy(confidenceState = FocusConfidenceState.INDETERMINATE)))
        assertNull(RawShutterSelection.focusEvidence(sharp.copy(isNoiseDominated = true)))
    }

    @Test fun cacheNeverRetainsFailedSamplesOrCrossesFrameOrCalibrationBoundaries() {
        val frame = add(10)
        val key = pin(frame).lease.use { domain(frame) }
        val cache = frame.qualityEvidence
        repeat(2) { assertFalse(cache.read(key) { pixels(Double.NaN) }.second) }
        for (change in listOf(key.copy(version = 3), key.copy(epoch = 4), key.copy(generation = 8),
            key.copy(geometry = listOf(20)), key.copy(fingerprint = "different"), key.copy(white = 1023),
            key.copy(format = ImageFormat.RAW10), key.copy(timestamp = key.timestamp - 3))) {
            assertFalse(cache.read(key) { pixels(.4) }.second)
            assertTrue(cache.read(key) { error("duplicate measurement") }.second)
            assertFalse(cache.read(change) { pixels(.7) }.second)
        }
        ring.clear()
        assertFalse(cache.read(key.copy(timestamp = key.timestamp - 3)) { pixels(.2) }.second)
    }

    @Test fun fourCachedFramesBoundedShutterBenchmark() = runBlocking {
        val recent = add(5)
        for (age in listOf(25L, 45L, 65L, 85L, 105L)) add(age)
        suspend fun run() {
            select(recent, logging = false).lease.release()
        }
        repeat(150) { run() }
        val ns = LongArray(1000)
        for (i in ns.indices) ns[i] = kotlin.system.measureNanoTime { run() }
        ns.sort()
        assertEquals(4, calls.get())
        assertEquals(0, ring.leasedFrameCount())
        println("RAW cached lease-to-release ns p50=" + ns[499] + " p95=" + ns[949])
    }
}
