package com.bncam.core.capture

import com.bncam.ui.screens.capture.PreviewTapTransform
import com.bncam.ui.screens.capture.RawPreviewAspectFitTransform
import com.bncam.ui.screens.capture.RawPreviewTextureTransform
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class SpatialMeteringTest {
    private val middle = NormalizedPoint(.5f,.5f)
    private val edge = NormalizedPoint(.125f,.5f)
    private val spot = MeteringMode.SPOT
    private val average = MeteringMode.FRAME_AVERAGE
    private fun scene(subject: Double, room: Double = .14, cx: Int = 8) =
        DoubleArray(3072) { if (it%64 in cx-6 until cx+6 && it/64 in 19..28) subject else room }
    private fun read(s: DoubleArray, mode: MeteringMode = spot, tap: NormalizedPoint? = edge) =
        requireNotNull(SpatialMetering.evaluate(MeteringIntent(mode,tap),s))

    @Test fun uniformAndMidtoneStayNeutral() {
        for (m in MeteringMode.entries) for (p in listOf(null,middle,edge)) {
            val r = read(scene(.14),m,p)
            assertEquals(.14,r.local,1e-8)
            assertEquals(0.0,r.totalEv,1e-8)
        }
    }

    @Test fun equalHistogramsDifferentPlacement() {
        for (value in listOf(.55,.025)) {
            val a = scene(value,cx=32)
            val b = scene(value)
            assertArrayEquals(a.sortedArray(),b.sortedArray(),0.0)
            val x = read(a,spot,null)
            val y = read(b,spot,null)
            assertEquals(value,x.spot,1e-8)
            assertEquals(.14,y.spot,1e-8)
            assertEquals(read(a,average,null).global, read(b,average,null).global,1e-10)
            assertTrue(abs(x.center-.14)>abs(x.global-.14))
            assertTrue((x.totalEv-y.totalEv)*(value-.14) < 0)
            assertTrue(abs(x.totalEv)>abs(read(a,MeteringMode.CENTER_WEIGHTED,null).totalEv))
        }
    }

    @Test fun lampAndShadowLoseConfidence() {
        val lamp = read(scene(1.0,.03))
        val shadow = read(scene(.00001))
        assertTrue(lamp.confidence < .1 && abs(lamp.correctionEv)<.08)
        assertTrue(shadow.confidence < .1 && abs(shadow.correctionEv)<.08)
        repeat(40) { assertTrue(abs((if (it%2 == 0) lamp else shadow).totalEv)<.15) }
    }

    @Test fun televisionTableAndWhiteWallKeepTheirTonality() {
        for (m in MeteringMode.entries) {
            val tv = read(scene(.58,.035),m)
            val table = read(scene(.035),m)
            val wall = read(scene(.65),m)
            assertTrue(tv.toString(),tv.correctionEv < 0 && .58*2.0.pow(tv.correctionEv)>.30)
            assertTrue(table.toString(),table.correctionEv>0 && .035*2.0.pow(table.correctionEv)<.08)
            assertTrue(wall.correctionEv<0 && .65*2.0.pow(wall.correctionEv)>.33)
            for (r in listOf(tv,table,wall)) {
                assertTrue(abs(r.correctionEv)<=r.intent.limit)
                assertTrue(abs(r.totalEv)<=r.intent.limit)
            }
        }
    }

    @Test fun backlitFaceAndNewClipping() {
        val face = scene(.045,.15)
        face.indices.filter { it%64>43 }.forEach { face[it]=.89 }
        val r = read(face)
        assertTrue(r.correctionEv > 0 && r.correctionEv < .55)
        assertTrue(r.additionalClip > .20 && r.highlightSafety < .7)
        face.indices.filter { it%64>43 }.forEach { face[it]=1.0 }
        val existing = read(face)
        assertEquals(0.0,existing.additionalClip,1e-10)
        assertTrue(existing.clipped > read(scene(1.0)).clipped)
    }

    @Test fun touchReplacementAndFreshness() {
        val first = MeteringIntent(spot,edge,1,7,10)
        val second = first.copy(target=middle,generation=2,minEpoch=12)
        assertFalse(second.accepts(7,11))
        assertFalse(second.accepts(8,12))
        assertTrue(second.accepts(7,12))
        val s = scene(.4)
        assertTrue(SpatialMetering.evaluate(first,s)!!.correctionEv < 0)
        assertEquals(0.0,SpatialMetering.evaluate(second,s)!!.correctionEv,1e-8)
        assertEquals(read(s,spot,null).baselineEv,read(s).baselineEv,1e-9)
    }

    @Test fun invalidSamplesAndFractionalEdges() {
        val intent = MeteringIntent(spot)
        for (s in listOf(doubleArrayOf(), DoubleArray(3072),DoubleArray(3072){1.0},
            DoubleArray(3072){Double.NaN},DoubleArray(3072){if(it<42) .5 else Double.NaN}))
            assertNull(SpatialMetering.evaluate(intent,s))
        val gradient = DoubleArray(3072) { .02 + (it%64)*.01 }
        val a = read(gradient,spot,NormalizedPoint(0f,0f))
        val b = read(gradient,spot,NormalizedPoint(.5001f,.5f))
        assertTrue(a.spot in .06.. .08)
        assertTrue(abs(b.spot-read(gradient,spot,middle).spot)<.001)
    }

    @Test fun delayedRealizationAndRepeatedTapsConvergeThenRelease() {
        val history = mutableListOf(1.0)
        val s = scene(.29)
        val expected = read(s).totalEv
        repeat(240) { k ->
            val actual = history[(history.lastIndex-3).coerceAtLeast(0)]
            val measured = DoubleArray(s.size) { s[it]*actual*(1+.004*sin(k.toDouble())) }
            val r = read(measured,tap=if(k<150) edge else null)
            val goal = 2.0.pow(r.totalEv)
            val next = BnAutoExposureTrajectory.nextProduct(history.last(),actual,goal,33_000_000,33_000_000,
                .85,false,k<150)
            assertTrue(abs(log2(next/history.last()))<.10)
            if (k in 50..149) assertEquals(expected,log2(next),.002)
            history.add(next)
        }
        assertEquals(read(s,spot,null).totalEv,log2(history.last()),.002)
    }

    @Test fun regionCountsAndContext() {
        for (m in MeteringMode.entries) for (n in 0..4) {
            val p = CameraMeteringPolicy.plan(m,n,edge)
            assertEquals(n>0,p.supported)
            assertTrue(p.regions.size<=n)
            if (n>1) assertEquals(1f,p.regions.first().right,0f)
            if (n>0) {
                val local = p.regions.last()
                assertEquals(.125f, local.right - local.left, .0001f)
                assertTrue(edge.x in local.left..local.right && edge.y in local.top..local.bottom)
            }
        }
    }

    @Test fun priorityRetainsFixedAxisAndManualStaysFixed() {
        val bounds = ExposureBounds(50,3200,10000,500_000_000)
        for (iso in listOf(null,400)) {
            val p = CameraExposurePolicy.resolve(iso,if (iso==null) 10_000_000 else null,200,10_000_000,bounds)
            val r = CameraExposurePolicy.priority(p,iso!=null,4e9,bounds)
            assertEquals(400,r.sensitivityIso)
            assertEquals(10_000_000L,r.exposureTimeNs)
        }
        val manual = CameraExposurePolicy.resolve(640,8_000_000,200,5_000_000,bounds)
        assertEquals(640,manual.sensitivityIso)
        assertEquals(8_000_000L,manual.exposureTimeNs)
    }

    @Test fun inverseRenderedQuadRejectsBarsAndAppliesZoomOnce() {
        for (rotation in listOf(0,90,180,270)) for (zoom in listOf(1f,3.7f)) {
            val v = RawPreviewAspectFitTransform.vertices(rotation,4000,3000,1000,1000)
            val uv = RawPreviewTextureTransform.coordinates(rotation,false,zoom)
            val mapper = PreviewTapTransform(v,uv,null)
            assertNull(mapper.map(.01f,.01f,false))
            val center = mapper.map(.5f,.5f,false)!!
            assertEquals(.5f,center.x,.0001f)
            val left = mapper.map(.25f,.40f,false)!!
            assertEquals(left,mapper.map(.75f,.40f,true))
            if (rotation==90) {
                assertEquals(.4f,left.x,.001f)
                assertEquals(5f/6,left.y,.001f)
            }
        }
    }

    @Test fun yuvStrideAndRange() {
        val buf = ByteBuffer.allocate(80*48)
        repeat(48) { y -> repeat(64) { x -> buf.put(y*80+x,126.toByte()) } }
        val r = SpatialMetering.yPlane(buf,64,48,80,1,false,false,MeteringIntent(average))!!
        assertEquals(.262,r.global,.004)
        assertNull(SpatialMetering.yPlane(buf,64,48,500,1,true,true,MeteringIntent(spot)))
    }

    @Test fun raw10And16MatchAndRespectCfaAndZoom() {
        val w = 256
        val h = 192
        val raw = ByteBuffer.allocate(w*h*2).order(ByteOrder.LITTLE_ENDIAN)
        val packed = ByteBuffer.allocate(w*h*5/4)
        repeat(w*h) { i ->
            val v = if (i%w<64) 800 else if (i%2==0 && i/w%2==0) 403 else 103
            raw.putShort(2*i,v.toShort())
            val j = i/4*5
            packed.put(j+i%4,(v shr 2).toByte())
            packed.put(j+4,(packed.get(j+4).toInt() or ((v and 3) shl (2*(i%4)))).toByte())
        }
        fun sample(ten: Boolean,cfa: Int,zoom: Float) = BnAutoRawMeter.sample(if(ten) packed else raw,
            w,h,if(ten) w*5/4 else w*2,2,ten,DoubleArray(4){64.0},1023.0,1,10000000,100,
            intent=MeteringIntent(average), cfa=cfa, zoom=zoom)!!.spatial!!.global
        assertEquals(sample(false,0,1f),sample(true,0,1f),1e-10)
        assertTrue(sample(true,0,1f)>sample(true,0,2f))
        assertTrue(sample(true,0,2f)>sample(true,3,2f))
    }

    @Test fun controllerCompensatesOnceAndSceneChangeExceedsTouchLimits() {
        val limits = BnAutoSensorLimits(ExposureBounds(100,6400,100000,2_000_000_000),
            2_000_000_000,33_000_000,40_000_000,800)
        fun goal(room: Double, ev: Float, target: NormalizedPoint?): Double {
            val r = read(scene(room*1.6,room),spot,target)
            val o = BnAutoObservation(1,10000000,100,room,room,room*1.6,List(4){0.0},3072,0.0,spatial=r)
            val result = BnAutoExposureEngine().observe("test",limits,o,evBias=ev)
            return result.reason.substringAfter("targetProduct=").substringBefore(";").toDouble()
        }
        assertEquals(2.0,goal(.12,1f,edge)/goal(.12,0f,edge),1e-6)
        assertTrue(goal(.12,0f,edge)<goal(.12,0f,null))
        assertTrue(log2(goal(.008,0f,edge)/goal(.45,0f,edge))>2)
    }
}
