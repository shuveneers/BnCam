package com.bncam.core.runners

import com.bncam.core.buffer.ZslFramePair
import com.bncam.core.capture.FrameGenerationId
import com.bncam.core.engine.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class RawQualityTest {
    @Before fun init() {
        FrameGenerationId.reset()
        FrameGenerationId.forceWarmState()
    }

    private fun photo(detail: Double, confidence: Double = .90, clip: Double = 0.0, peak: Double = clip,
                      info: Double = .95, subject: Double? = null, shake: Double? = null,
                      error: Double = .01, image: FloatArray? = null, tracked: Boolean = false): RawAssessment {
        val domain = RawAnalysisDomain(RawBox(0,0,4096,3072), subject?.let { RawBox(800,800,400,400) },
            if (tracked) "TRACK_PINNED" else "TAP", emptyList(), "OEM", null, null)
        val raw = RawQualityEvidence(FloatArray(5000).apply {
            this[0]=1f
            this[8]=clip.toFloat()
            this[12]=peak.toFloat()
            for (i in 16..19) this[i]=clip.toFloat()
            this[33]=detail.toFloat()
            this[34]=confidence.toFloat()
            this[39]=error.toFloat()
            this[41]=info.toFloat()
            if (subject != null) {
                this[68]=12f
                this[69]=subject.toFloat()
                this[70]=confidence.toFloat()
                this[77]=info.toFloat()
            }
        },domain,0)
        return RawAssessment(raw,raw.region(true,true),shake?.let { ProjectedShake(it,.8) },.9,image)
    }
    @Test fun sparsePresenceAndRefinementDoNotOverrideGlobalClippingPenalty() {
        val domain=photo(.8).raw.domain
        fun score(frac: Float, full: Float, local: Float): Double {
            val raw=RawQualityEvidence(FloatArray(5012).apply {
                this[5000]=49152f
                this[5005]=local
                this[12]=1f
                this[26]=frac
                this[27]=full
                for (i in 28..31) this[i]=frac
            },domain,3)
            return raw.clipping(raw.global)
        }
        assertEquals(1.0,score(0f,0f,2000f),0.0)
        val lamp = score(.004664f,.002607f,100f)
        assertTrue(lamp > .98 && lamp < 1)
        assertEquals(lamp,score(.004664f,.002607f,0f),0.0)
        assertTrue(score(.3f,.25f,0f)<lamp)
    }

    private fun select(a: RawAssessment, b: RawAssessment, bias: String = "Balanced", delta: Double = 28.0,
                       tracked: Boolean = false): FrameSelectionResult {
        val rows = listOf(a,b).mapIndexed { i,p ->
            HeuristicCandidate(ZslFramePair().apply { generationId=1 },i,100L-i,-8.0-i*delta,
                p.region.sharpness,p.motion,evScore=p.raw.exposure(p.region,1.0,1.0),alignabilityScore=1.0,
                clippingScore=p.raw.clipping(p.region),isStable=true,metadataComplete=true,exposureProduct=1.0,quality=p)
        }
        val context = if (tracked) FocusCaptureContext(FocusOwner.TRACK_PINNED,FocusTrackingPhase.TRACKING,.95f,true)
            else FocusCaptureContext()
        return FrameSelectionEngine.selectBestCandidate(rows,120.0,rawShutter=true,focusCaptureContext=context,
            settings=SingleFrameSelectionSettingsResolver.resolve(bias,"Auto",false,false,false))
    }
    @Test fun clearGainBeatsRecencyButWeakEvidenceDoesNot() {
        val sharp=photo(.387)
        val blurred=photo(.096)
        val win=select(blurred,sharp).selected
        println("Balanced detail comparison ${win.comparison}")
        assertEquals(1,win.candidate.index)
        assertEquals("detail",win.comparison!!.dominant)
        assertEquals(0,select(blurred,sharp,"Recency").selected.candidate.index)
        assertEquals(0,select(photo(.383),sharp,delta=1.0).selected.candidate.index)
        assertEquals(0,select(photo(.0,.0),sharp).selected.candidate.index)
        assertEquals(0,select(photo(.30,error=.12),sharp,delta=1.0).selected.candidate.index)
        assertEquals(1,select(blurred,sharp,"Sharpness").selected.candidate.index)
    }
    @Test fun focusWinsEvenAgainstSharperBackground() {
        for (tracked in listOf(false,true)) {
            val a=photo(.255,subject=.118,tracked=tracked)
            val b=photo(.177,subject=.380,tracked=tracked)
            assertEquals(1,select(a,b,tracked=tracked).selected.candidate.index)
            assertEquals(0,select(b,a,tracked=tracked).selected.candidate.index)
            assertSame(a.raw.global,a.raw.region(false,true))
            if (tracked) assertSame(a.raw.global,a.raw.region(true,false))
        }
    }
    @Test fun exposureProtectsShadowsAndIntentWithoutCrushingSmallLights() {
        val dark=photo(.3)
        val tv=photo(.3,clip=.02,peak=1.0)
        val full=photo(.3,clip=.85)
        val lamp=photo(.3,clip=.001,peak=.1)
        assertTrue(full.raw.clipping(full.region) in .1.. .3)
        assertTrue(tv.raw.clipping(tv.region)>.94 && lamp.raw.clipping(lamp.region)>.99)
        assertTrue(dark.raw.exposure(dark.region,1.0,1.0)>.9)
        assertTrue(dark.raw.exposure(dark.region,.25,1.0)<.25)
        assertEquals(0,select(tv,dark,"Exposure").selected.candidate.index)
        assertEquals(1,select(full,dark,"Exposure").selected.candidate.index)
        assertEquals(1,select(photo(.3,info=.1),dark,"Exposure").selected.candidate.index)
    }
    @Test fun motionNeedsPhysicalOrDirectionalEvidence() {
        val moved=photo(.3,image=floatArrayOf(.95f,4f,0f,30f,0f,0f,0f,0f))
        assertEquals(0,select(photo(.3),moved,"Motion").selected.candidate.index)
        assertEquals(1,select(photo(.3,shake=10.0),photo(.3,shake=.1),"Motion").selected.candidate.index)
        assertEquals(0,select(photo(.3),photo(.3,shake=.1),"Motion").selected.candidate.index)
    }
    @Test fun clocksCoverageAndPhysicalProjection() {
        val start=1_000_000_000L
        val samples=(0..12).map { AngularRate(start+5_000_000L*it,.1,0.0,0.0) }
        fun estimate(rates: List<AngularRate> = samples, realtime: Boolean = true, focal: Double = 5.0,
                     duration: Long = 10_000_000, skew: Long = 15_000_000, ois: Int = 0) =
            RawMotionContext(rates,10.0).project(realtime,start,duration,skew,focal,4000,ois)
        assertNull(estimate(emptyList()))
        assertNull(estimate(realtime=false))
        assertNull(estimate(listOf(samples.first(),samples.last())))
        assertNull(estimate(skew=55_000_000))
        assertEquals(2.0,estimate()!!.pathPixels,1e-6)
        assertEquals(8.0,estimate(focal=20.0)!!.pathPixels,1e-6)
        assertEquals(4.0,estimate(duration=20_000_000)!!.pathPixels,1e-6)
        assertTrue(estimate(ois=1)!!.confidence<estimate()!!.confidence)
    }
}
