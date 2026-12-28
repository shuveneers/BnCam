package com.bncam.core.capture

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RoomExposureTest {
    private val limits = BnAutoSensorLimits(ExposureBounds(100, 6400, 100000, 500000000),
        500000000, 33000000, 30000000, 800)
    private val auto = MeteringIntent(MeteringMode.AUTO_DEFAULT_AE)

    // Linear irradiance relative to 10 ms at ISO 100. One 4x4 Bayer patch per grid cell.
    private inner class Camera(private val packed: Boolean = false) {
        val engine = BnAutoExposureEngine()
        var d = engine.current("room", limits)
        val raw = ByteBuffer.allocate(256*192*2).order(ByteOrder.LITTLE_ENDIAN)
        var time = 0L
        fun frame(width: Int = 0, left: Int = 0, light: Double = .5, room: Double = .004,
            height: Int = 24, top: Int = (48-height)/2, intent: MeteringIntent = auto,
            ev: Float = 0f, missing: Boolean = false, moving: Boolean = false,
            noGrid: Boolean = false, profile: Float = 0f): Double {
            time += 33000000
            val warm = d.warmAllocation(limits, RawFlickerConstraint())
            val gain = warm.realizedExposureProduct / 1e9
            val white = if (packed) 1023 else 16383
            for (y in 0..47) for (x in 0..63) {
                val signal = if (x in left until left+width && y in top until top+height) light
                    else room * (.8 + .1*((x+y)%5))
                val code = (signal*gain*white).roundToInt().coerceIn(0,white)
                for (j in 0..3) {
                    val offset = (4*y+j)*64+x
                    if (packed) {
                        for (i in 0..3) raw.put(5*offset+i,(code shr 2).toByte())
                        raw.put(5*offset+4,((code and 3)*0x55).toByte())
                    } else for (i in 0..3) raw.putShort(8*offset+2*i,code.toShort())
                }
            }
            val o = BnAutoRawMeter.sample(raw,256,192,if (packed) 320 else 512,2,packed,DoubleArray(4),white.toDouble(),
                time,warm.exposureTimeNs,warm.sensitivityIso,1e-6,1e-8,intent=intent)!!
            d = engine.observe("room",limits,o.copy(spatial=if (missing || noGrid) null else o.spatial,
                channelSamples=if (noGrid) null else o.channelSamples,
                subjectMotionCeilingNs=if (moving) 4000000L else null,
                subjectMotionConfidence=if (moving) 1f else 0f),
                evBias=ev,profileEv=profile,continuousTransitions=true)
            return log2(d.exposureProduct/1e9)
        }
    }

    @Test fun roomAndTelevision() {
        val camera = Camera()
        repeat(90) { camera.frame() }
        val room = camera.frame()
        println("EV room $room")
        var largest = 0.0
        for (w in listOf(1,6,13,26)) for (x in listOf(0,64-w)) {
            repeat(66) { camera.frame(w,x) }
            val delta = camera.frame(w,x)-room
            println("EV width=$w left=$x $delta")
            largest = max(largest,abs(delta))
        }
        repeat(60) { camera.frame(13) }
        val alternating = List(80) { camera.frame(13,light=if (it%2 == 0) .001 else .5) }
        println("EV content ${alternating.min()-room} ${alternating.max()-room}")
        repeat(60) { camera.frame(13) }
        val fallback = List(8) { camera.frame(13,missing=true) }
        println("EV fallback ${fallback.last()-room}")
        assertTrue("fallback=rebuilt_grid" in camera.d.reason)
        assertTrue("edge $largest",largest < .20)
        assertTrue(alternating.max()-alternating.min() < .12)
        assertTrue(abs(fallback.last()-room) < .20)
    }

    @Test fun packedRawAndSensorAgreeWithAndWithoutScreen() {
        val packed = Camera(packed=true)
        val sensor = Camera()
        for (width in listOf(0,13,26,0)) {
            repeat(90) {
                packed.frame(width)
                sensor.frame(width)
            }
            assertEquals(sensor.frame(width),packed.frame(width),.06)
        }
    }

    @Test fun lampMovingScreenAndBacklitFurniture() {
        val camera = Camera()
        repeat(90) { camera.frame() }
        val room = camera.frame()
        repeat(45) { camera.frame(5,30,height=5,top=0) }
        assertEquals(room,camera.frame(5,30,height=5,top=0),.08)
        val positions = (0..26 step 2).map { x ->
            repeat(32) { camera.frame(12,x) }
            camera.frame(12,x)
        }
        assertTrue(positions.toString(),positions.first()-positions.last() in .08.. .55)
        assertTrue(positions.zipWithNext().all { (a,b) -> abs(a-b)<.15 })
        repeat(60) { camera.frame(64,height=13,top=0) }
        assertEquals(room,camera.frame(64,height=13,top=0),.40)
    }

    @Test fun exposureLossWithoutChannelsAndIndependentBiases() {
        val camera = Camera()
        repeat(95) { camera.frame() }
        val base = camera.frame()
        repeat(10) { camera.frame(13,noGrid=true) }
        assertTrue("fallback=diffuse_only" in camera.d.reason)
        assertEquals(base,camera.frame(13,noGrid=true),.15)
        for ((user,profile) in listOf(1f to 0f, .5f to .5f, -.5f to .5f, -1f to 0f)) {
            repeat(66) { camera.frame(ev=user,profile=profile) }
            assertEquals(base+user+profile,camera.frame(ev=user,profile=profile),.06)
        }
        val warm = camera.d.warmAllocation(limits, RawFlickerConstraint())
        assertEquals(camera.d.exposureProduct,warm.realizedExposureProduct,3e7)
    }

    @Test fun nightToOutdoorAndMotionLimits() {
        val camera = Camera()
        repeat(125) { camera.frame(room=.00010) }
        val night = camera.frame(room=.00010)
        assertTrue(.00010*2.0.pow(night) in .010.. .022)
        val outdoors = List(110) { camera.frame(room=.45) }
        assertTrue(outdoors.first() < night-.20)
        assertTrue(outdoors[40]<1.3)
        assertTrue(outdoors.last() in .35.. .70)
        assertTrue(outdoors.takeLast(15).let { it.max()-it.min() } < .05)
        repeat(60) { camera.frame(room=.004) }
        // Moving subject, fixed 4 ms ceiling, enough ISO to maintain indoor brightness.
        val moving = List(30) {
            camera.frame(if (it%2 == 0) 10 else 16,light=.015,moving=true).also {
                assertTrue(camera.d.summary(),camera.d.targetExposureNs<=4000000L)
                assertTrue(camera.d.targetISO in 100..6400)
                assertTrue(camera.d.frameDurationNs>=camera.d.targetExposureNs)
            }
        }
        assertTrue(moving.takeLast(10).let { it.max()-it.min() } < .12)
    }

    @Test fun liveModesAndTapReplacementSettleFromRealizedFrames() {
        val camera = Camera()
        var revision = 0L
        fun settled(mode: MeteringMode, light: Double, tap: NormalizedPoint? = null): Double {
            val intent = MeteringIntent(mode,tap,++revision)
            val left = if (tap == null) 21 else 0
            repeat(75) { camera.frame(22,left,light,intent=intent) }
            assertEquals(revision,camera.d.meteringRevision)
            return camera.frame(22,left,light,intent=intent)
        }
        val modes = listOf(MeteringMode.FRAME_AVERAGE,auto.mode,MeteringMode.CENTER_WEIGHTED,MeteringMode.SPOT)
        val darkCenter = modes.map { settled(it,.001) }
        assertTrue(darkCenter.toString(),darkCenter.zipWithNext().all { (a,b) -> b>a })
        val tap = NormalizedPoint(.15f,.5f)
        for (light in listOf(.001,.02)) {
            val tapped = settled(auto.mode,light,tap)
            val clear = auto.copy(generation=++revision)
            repeat(70) { camera.frame(22,0,light,intent=clear) }
            val change = tapped-camera.frame(22,0,light,intent=clear)
            assertTrue("tap $light $change",abs(change) in .10.. .65 && change*(light-.004)<0)
        }
    }

    @Test fun camera2StepSupportAndSymmetricRounding() {
        fun steps(ev: Float) = CameraExposurePolicy.compensationIndex(ev,.5f,-3,4)
        assertEquals(1,steps(.25f))
        assertEquals(-1,steps(-.25f))
        assertEquals(-3,steps(-2f))
        assertEquals(4,steps(3f))
        assertNull(CameraExposurePolicy.compensationIndex(1f,0f,-1,1))
        assertNull(CameraExposurePolicy.compensationIndex(1f,.33f,0,0))
        assertNull(CameraExposurePolicy.compensationIndex(1f,Float.NaN,-1,1))
    }
}
