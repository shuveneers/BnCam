package com.bncam.core.capture

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RawMeteringLoopTest {
    private val limits = BnAutoSensorLimits(ExposureBounds(100,6400,100000,2_000_000_000),
        2_000_000_000,33_000_000,40_000_000,800)
    private val spot = MeteringMode.SPOT
    private val average = MeteringMode.FRAME_AVERAGE
    private val auto = MeteringMode.AUTO_DEFAULT_AE
    private val center = MeteringMode.CENTER_WEIGHTED
    private val counts = listOf(0,3,15,31,32,33,61,77,92,154,246,307,614,1229)
    private fun corner(count: Int) = DoubleArray(3072) {
        if (it/64*32+it%64<count && it%64<32) 1.0 else .06
    }

    private fun sample(grid: DoubleArray, intent: MeteringIntent, frame: Long = 1,
        exposure: Long = 10_000_000, iso: Int = 100): BnAutoObservation {
        val raw = ByteBuffer.allocate(256*192*2).order(ByteOrder.LITTLE_ENDIAN)
        val gain = exposure.toDouble()*iso/1e9
        for (i in grid.indices) {
            val value = (64 + 16319*(grid[i]*gain).coerceIn(0.0,1.0)).roundToInt().toShort()
            for (y in 0..3) for (x in 0..3)
                raw.putShort(2*((4*(i/64)+y)*256+4*(i%64)+x), value)
        }
        return BnAutoRawMeter.sample(raw,256,192,512,2,false,DoubleArray(4){64.0},16383.0,
            frame*33_000_000,exposure,iso,intent=intent)!!
    }

    private fun BnAutoExposureDecision.goal() =
        log2(reason.substringAfter("targetProduct=").substringBefore(";").toDouble()/1e9)
    private fun goal(grid: DoubleArray, mode: MeteringMode, tap: NormalizedPoint? = null) =
        BnAutoExposureEngine().observe("rear",limits,sample(grid,MeteringIntent(mode,tap))).goal()
    private val portrait = DoubleArray(3072) {
        if (it%64 in 20..43 && it/64 in 14..33) .035 else if (it<15) 1.0 else .18
    }

    @Test fun uniformAndOppositeCompositions() {
        val light = DoubleArray(3072) { if (it%64 in 20..43 && it/64 in 14..33) .38 else .045 }
        val uniform = MeteringMode.entries.map { goal(corner(0),it) }
        assertEquals(uniform.min(),uniform.max(),1e-8)
        val modes = listOf(average,auto,center,spot)
        assertTrue(modes.map { goal(portrait,it) }.zipWithNext().all { (a,b) -> b>a+.05 })
        assertTrue(modes.map { goal(light,it) }.zipWithNext().all { (a,b) -> b<a-.05 })
    }

    @Test fun fourCornersAndSpeculars() {
        for (m in MeteringMode.entries) {
            val base = goal(corner(0),m)
            for (x in listOf(0,60)) for (y in listOf(0,44)) {
                val grid = DoubleArray(3072) { if (it%64 in x..x+3 && it/64 in y..y+3) 1.0 else .06 }
                assertEquals(base,goal(grid,m),.05)
            }
            val flecks = DoubleArray(3072) { if (it%137==0) 1.0 else .06 }
            assertEquals(base,goal(flecks,m),.05)
        }
    }

    @Test fun movingSameSourceChangesSpotNotFrameAverage() {
        fun source(x:Int,y:Int) = DoubleArray(3072) {
            if (it%64 in x..x+7 && it/64 in y..y+5) .93 else .08
        }
        val corner = source(0,0)
        val television = source(28,21)
        assertEquals(goal(corner,average),goal(television,average),.001)
        assertTrue(goal(corner,spot)-goal(television,spot) > .7)
        assertTrue(goal(corner,center)-goal(television,center) > .02)
        val sky = DoubleArray(3072) { if (it/64<15) .96 else .065 }
        assertTrue(goal(sky,spot)>goal(sky,average))
        assertTrue(goal(sky,spot)<goal(corner(0),spot))
        val broad = DoubleArray(3072) { if (it%64<48) 1.0 else .12 }
        val decision = BnAutoExposureEngine().observe("rear",limits,sample(broad,MeteringIntent(auto)))
        assertTrue(decision.goal()<0.0)
        assertEquals("SENSOR_CLIPPING",decision.limitingConstraint)
    }

    @Test fun tapResponseUsesUntouchedAnchorAndReleases() {
        val tap = NormalizedPoint(.1875f,.5f)
        for (v in listOf(.03,.12,.48,1.0)) {
            val grid = DoubleArray(3072) { if (it%64 in 6..17 && it/64 in 19..28) v else .12 }
            val baseline = goal(grid,auto)
            val delta = goal(grid,auto,tap)-baseline
            println("RAW_TAP value=$v delta=$delta")
            when {
                v == .12 -> assertEquals(0.0,delta,.001)
                v < .12 -> assertTrue(delta in .25.. .65)
                else -> assertTrue(delta in -.65..-.25)
            }
            val e = BnAutoExposureEngine()
            repeat(10) {
                val target = MeteringIntent(auto,if (it<9) tap else null,it.toLong())
                val d = e.observe("main",limits,sample(grid,target,it+1L))
                assertEquals(if (it<9) delta else 0.0,d.goal()-baseline,.001)
            }
        }
    }

    @Test fun rapidChangesReweightOnlySameRecentVisibleSensor() {
        val e = BnAutoExposureEngine()
        val frame = 33_000_000L
        val initial = MeteringIntent(average,owner=5)
        val prev = e.observe("rear",limits,sample(portrait,initial))
        val next = initial.copy(mode=spot,generation=1)
        fun cached(intent: MeteringIntent, key: String = "rear", age: Long = frame) =
            e.retarget(key,intent,age,frame,prev,limits,RawFlickerConstraint(),0f)
        assertEquals(goal(portrait,spot),cached(next)!!.goal(),1e-6)
        assertTrue(cached(next)!!.exposureProduct > prev.exposureProduct)
        assertNull(cached(next,"tele"))
        assertNull(cached(next.copy(owner=6)))
        assertNull(cached(next.copy(zoom=2f)))
        assertNull(cached(next.copy(generation=2)))
        assertNull(cached(next,age=frame*3))
        repeat(24) {
            val mode = MeteringMode.entries[it%4]
            val active = next.copy(mode=mode,generation=it+1L)
            val d = e.observe("rear",limits,sample(portrait,active,it+2L),continuousTransitions=true)
            assertEquals(active.generation,d.meteringRevision)
            assertEquals(goal(portrait,mode),d.goal(),.001)
        }
    }

    @Test fun manualAndLockedSensorRejectUpdatesAndCensoredFramesKeepRevision() {
        val intent = MeteringIntent(center,generation=11,owner=3,minEpoch=5)
        assertFalse(intent.allowsSensorUpdate(3,5,aeLocked=true,manual=false))
        assertFalse(intent.allowsSensorUpdate(3,5,aeLocked=false,manual=true))
        assertFalse(intent.allowsSensorUpdate(3,4,aeLocked=false,manual=false))
        assertTrue(intent.allowsSensorUpdate(3,5,aeLocked=false,manual=false))
        for (signal in listOf(0.0,1.0)) {
            val o = sample(DoubleArray(3072){signal},intent)
            val d = BnAutoExposureEngine().observe("rear",limits,o,continuousTransitions=true)
            assertEquals(11L,d.meteringRevision)
            assertTrue(if (signal==1.0) d.exposureProduct<1e9 else d.exposureProduct>1e9)
        }
    }

    @Test fun oneCamera2RegionDistinguishesSpotFromAutoAndFallsBackWithoutSupport() {
        val single = CameraMeteringPolicy.plan(spot,1).regions.single()
        assertEquals(.158f,single.right-single.left,.001f)
        assertEquals(.158f,single.bottom-single.top,.001f)
        val middle = CameraMeteringPolicy.plan(auto,1).regions.single()
        assertEquals(.74f,middle.right-middle.left,.001f)
        assertEquals(.74f,middle.bottom-middle.top,.001f)
        assertTrue(CameraMeteringPolicy.plan(auto,0).restoreInitialAeRegions)
        assertFalse(CameraMeteringPolicy.plan(spot,0).supported)
    }

    @Test fun identicalHardwareControlsStillReachANewSelectionFloor() {
        val tracker = ControlRequestEpochTracker()
        val state = ControlRequestState.create(aeMode=0)
        fun submit(revision: Long): Long {
            val request = tracker.prepare(7,state,CameraRequestSubmissionType.REPEATING,
                "mode","meter","manual",12L,meteringRevision=revision)
            tracker.commit(request)
            return request.tag.controlRequestEpoch
        }
        val epoch = submit(1)
        val intent = MeteringIntent(spot,generation=2,owner=7,minEpoch=epoch+1)
        assertFalse(intent.accepts(7,epoch))
        assertFalse(intent.accepts(6,epoch+1))
        assertTrue(intent.accepts(7,submit(2)))
        assertEquals(epoch+1,submit(2))
    }

    @Test fun delayedFeedbackSettlesAndRecoversFromWindow() {
        val e = BnAutoExposureEngine()
        val products = mutableListOf(e.current("main",limits))
        val normal = corner(0)
        val window = corner(1229)
        val intent = MeteringIntent(auto)
        repeat(210) { i ->
            val w = products[max(0,products.lastIndex-2)].warmAllocation(limits,RawFlickerConstraint())
            val o = sample(if (i in 70..139) window else normal,intent,i+1L,w.exposureTimeNs,w.sensitivityIso)
            products += e.observe("main",limits,o,committedDecision=products.last(),continuousTransitions=true)
        }
        val ev = products.map { log2(it.exposureProduct/1e9) }
        for (i in listOf(70,140,210)) {
            val tail = ev.subList(i-10,i)
            assertTrue(tail.toString(),tail.max()-tail.min()<.05)
        }
        assertTrue(ev[70]-ev[140]>.5)
        assertTrue(ev[141]>ev[140])
        assertEquals(ev[70],ev.last(),.08)
    }

    @Test fun cropOffsetsStrideAndZoomExcludeInvisibleSources() {
        val raw = ByteBuffer.allocate(16+600*208).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until 208) for (x in 0 until 288)
            raw.putShort(16+y*600+x*2,(if (x in 80..207 && y in 56..151) 100 else 1000).toShort())
        val o = BnAutoRawMeter.sample(raw,288,208,600,2,false,DoubleArray(4),1000.0,
            1,10_000_000,100,intent=MeteringIntent(average),zoom=2f,
            activeLeft=16,activeTop=8,activeRight=272,activeBottom=200,bufferOffset=16)!!
        assertEquals(.1,o.spatial!!.global,1e-6)
        assertEquals(0.0,o.spatialHighlightFraction,0.0)
    }

    @Test fun matchedPreviewRatioNeverCrossesSensorOrFrame() {
        val cache = com.bncam.ui.screens.capture.RawPreviewFrameMetadataCache()
        val key = com.bncam.ui.screens.capture.RawPreviewFrameMetadataCache.Key(3,"tele",
            com.bncam.ui.screens.capture.ViewfinderEffectiveSource.RAW_SENSOR,44)
        cache.record(key, com.bncam.ui.screens.capture.RawPreviewFrameMetadataCache.Entry(
            null,null,postRawBoost=120,exposureNs=33_000_000,iso=6400,previewRatio=2f),1L)
        assertEquals(2.4f,cache.match(key,2L).displayGain(1f),.001f)
        for (stale in listOf(key.copy(generation=4),key.copy(sensorId="wide"),key.copy(timestampNs=45))) {
            assertNull(cache.match(stale,2L).exact)
            assertEquals(1f,cache.match(stale,2L).displayGain(1f),0f)
        }
    }

    @Test fun motionFlickerAndLongPreviewUseRealizedTiming() {
        val flicker = RawFlickerConstraint(RawFlickerFrequency.HZ_50)
        val o = sample(corner(0),MeteringIntent(spot))
        val d = BnAutoExposureEngine().observe("rear",limits,o,flicker)
        assertTrue(flicker.isExposureAligned(d.targetExposureNs))
        val fast = BnAutoExposureEngine().observe("tele",limits,o.copy(
            subjectMotionCeilingNs=2_000_000L,subjectMotionConfidence=.95f),flicker)
        assertTrue(fast.targetExposureNs<=2_000_000L)
        val still = d.copy(targetExposureNs=99_000_000L,targetISO=6400)
        val warm = still.warmAllocation(limits,RawFlickerConstraint())
        fun ratio(revision:Long, iso:Int) = still.previewRatio(limits,revision,warm.exposureTimeNs,
            warm.sensitivityIso,warm.exposureTimeNs,iso)
        assertEquals(3f,ratio(0,6400),.001f)
        assertEquals(1f,ratio(1,6400),.001f)
        assertEquals(1f,ratio(0,3200),.001f)
        assertEquals(still.exposureProduct,warm.realizedExposureProduct*ratio(0,6400),1.0)
        assertEquals(1f,d.previewRatio(limits,0,d.targetExposureNs,d.targetISO,d.targetExposureNs,d.targetISO),0f)
    }

    @Test fun numericalReference() {
        for (mode in MeteringMode.entries) {
            val clear = goal(corner(0),mode)
            val changes = counts.map { goal(corner(it),mode)-clear }
            val engine = BnAutoExposureEngine()
            val intent = MeteringIntent(mode)
            engine.observe("a",limits,sample(corner(307),intent))
            val recovery = engine.observe("a",limits,sample(corner(0),intent,2)).goal()-clear
            println("RAW_EV $mode portrait=${goal(portrait,mode)} recovery=$recovery changes=$changes")
            assertTrue(changes.all(Double::isFinite))
            assertEquals(0.0,recovery,.001)
            for (i in 0..8) assertTrue("$mode ${counts[i]} $changes",abs(changes[i]) < .05)
            assertTrue(abs(changes[3]-changes[5]) < .003)
            assertTrue(changes[10] in -.30..0.0)
            assertTrue(changes[12] < changes[10] && changes.last() < -1)
            assertEquals(32/3072.0,sample(corner(32),intent).spatialHighlightFraction,1e-10)
        }
    }
}
