import com.bncam.core.capture.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Radiances below are relative to 10 ms, ISO 100. No display signal enters the loop.
private val modes = MeteringMode.entries
private val bounds = ExposureBounds(50,6400,10000L,100000000L)
private val tap = NormalizedPoint(.82f,.24f)

private fun sweep() {
    val policy = DefaultRawShutterManualFallbackPolicy
    val plan = policy.initial(1e9,.18f,25000000L,bounds)!!
    for (line in generateSequence(::readLine)) {
        val x = line.toFloat()
        val p = DefaultRawExposureTargetModel.highlightPenaltyEv(x)
        val d = policy.adapt(plan,.18f,x,25000000L,bounds)
        println("S,$line,$p,${policy.gain(p)},${policy.maxStep(p)},${d.lastCorrectionEv},${d.exposureTimeNs},${d.sensitivityIso},${d.exposureProduct}")
    }
    for (mode in modes) for (limit in 0..3) for (point in listOf(null,tap)) {
        val plan = CameraMeteringPolicy.plan(mode,limit,point)
        val regions = plan.regions.joinToString("|") { "${it.left}:${it.top}:${it.right}:${it.bottom}:${it.weight}" }
        println("M,${mode.name},$limit,${point!=null},$regions")
    }
    for (hz in RawFlickerFrequency.entries) for (i in -90..90) {
        val product = 1e9 * 2.0.pow(i/30.0)
        val a = DefaultRawExposureAllocator.allocate(product,33333333,bounds,RawFlickerConstraint(hz))!!
        println("F,$hz,$i,${a.exposureTimeNs},${a.sensitivityIso},${a.residualProductErrorEv}")
    }
}

private fun simulate(kind: String, fps: Int, delay: Int, closed: Boolean) {
    val period = 1000000000L/fps
    val limits = BnAutoSensorLimits(bounds,100000000,period,20000000,1600)
    val engine = BnAutoExposureEngine()
    val queue = java.util.ArrayDeque<BnAutoExposureDecision>()
    val raw = ByteBuffer.allocate(128*96*2).order(ByteOrder.LITTLE_ENDIAN)
    val rng = java.util.Random(17L)
    var key = "main"
    var requested = engine.current(key,limits)
    var actual = requested
    for (frame in 0 until 8*fps) {
        val t = frame.toDouble()/fps
        val on = t>=2 && t<5
        if (kind=="lens" && t>=2 && key=="main") {
            key = "tele"
            requested = engine.current(key,limits)
            actual = requested
            queue.clear()
        }
        if (closed && queue.size>=delay) actual = queue.removeFirst()
        // Preview feedback comes from the stream allocation, not a long still.
        val warm = actual.warmAllocation(limits, RawFlickerConstraint())
        val ns = warm.exposureTimeNs
        val iso = warm.sensitivityIso
        val product = warm.realizedExposureProduct
        val slope = .00008*iso/100
        val offset = (.00035*iso/100).pow(2) + 1.0/(12*4095*4095)
        val mode = when {
            kind=="mode" -> modes[(t/2).toInt()]
            kind.startsWith("meter") -> modes[kind.last().digitToInt()]
            else -> modes.first()
        }
        val point = if (on && kind.startsWith("tap")) tap else null
        val intent = MeteringIntent(mode,point, if (kind=="mode") mode.ordinal.toLong()
            else if (!kind.startsWith("tap") && kind!="zoom") 0 else if(t<2) 0 else if(on) 1 else 2,
            zoom=if (kind=="zoom" && on) 1.6f else 1f)
        val ramp = (t-2).coerceIn(0.0,1.0)
        val room = when(kind) {
            "daylight" -> .012*2.0.pow(7*ramp)
            "interior" -> 1.536*2.0.pow(-7*ramp)
            "switch" -> if(on) 2.0 else .012
            "night" -> .00022
            "lens" -> if(key=="main") .012 else .004
            "tv1","tv2","grey" -> .0324
            else -> .012
        }
        raw.clear()
        for (j in 0 until 96) for (i in 0 until 128) {
            val x = (i/2+.5)/64
            val y = (j/2+.5)/48
            val center = abs(x-.5)<.2 && abs(y-.5)<.20
            val corner = abs(x-.82)<.10 && abs(y-.24)<.1
            val channel = (i%2)+2*(j%2)
            val radiance = when {
                (kind=="mode" || kind.startsWith("meter") || kind=="zoom") && center -> if(abs(x-.5)<.08) .002 else .005
                kind=="tapDark" && corner -> .0016
                kind=="tapLight" && corner -> .18
                kind=="pan" -> if (x + .42*sin(t*1.35) > .84) .16 else room
                !on -> room
                kind=="entry" && x>1-.16*ramp && y<.22 -> 1.5
                kind=="content" && corner -> if(t<2.8) .0002 else 1.8
                kind=="corner" && corner -> 1.3
                kind=="backTV" && y<.20 && x in .28.. .72 -> 1.2
                kind=="lamp" && x<.05 && y<.07 -> 8.0
                kind=="tree" && ((i/2)*113+(j/2)*59)%103==0 -> 3.0
                kind=="sky" && y<.43 -> .20
                kind=="sunlitSky" && y<.43 -> .115
                kind=="window" && x>.72 -> 1.5
                kind=="silhouette" && !center -> .55
                kind=="portrait" && center -> .20
                kind=="reflection" && abs(y-x)<.008 -> 3.0
                kind=="tv1" && x>.90 && y<.10 -> 1.0
                kind=="tv2" && x>.80 && y<.10 -> 1.0
                kind=="redWall" && x>.55 && channel==0 -> 2.0
                kind=="rgb" && corner && (if(channel==0) 0 else if(channel==3) 2 else 1)==t.toInt()-2 -> 4.0
                else -> room
            }
            val mu = radiance * product/1e9
            val noisy = mu + rng.nextGaussian()*sqrt(slope*mu+offset)
            raw.putShort((noisy.coerceIn(0.0,1.0)*4095).roundToInt().toShort())
        }
        raw.flip()
        val motion = if (kind=="pan" && on) RawMotionMeasurement(true,320f,220f,1f,1f,
            10000000L,10000000L,period,"lab") else null
        val o = BnAutoRawMeter.sample(raw,128,96,256,2,false,DoubleArray(4),4095.0,
            1000000000L+frame*period,ns,iso,slope,offset,motion,intent)!!
        requested = engine.observe(key,limits,o,committedDecision=requested,
            continuousTransitions=true,observedFramePeriodNs=period)
        if(closed) queue.addLast(requested)
        val target = requested.reason.substringAfter(";targetProduct=").substringBefore(';').toDouble()
        val high = requested.reason.substringAfter(";highlightEv=").substringBefore(';').toDouble()
        val signal = room*product/1e9
        fun snr(y: Double) = y/sqrt(slope*y+offset)
        println("T,$kind,$closed,$fps,$delay,$frame,$ns,$iso,${requested.exposureProduct},$target,$high,${o.spatial?.correctionEv ?: 0.0},${o.spatial?.nearClip ?: -1.0},$signal,${snr(signal)},${snr(signal/8)},${sqrt(2*(slope*signal/8+offset))}")
    }
}

fun main() {
    sweep()
    val scenes = "room entry content corner backTV lamp tree sky sunlitSky window silhouette portrait rgb reflection pan daylight interior switch tapDark tapLight mode lens night grey tv1 tv2 redWall zoom meter0 meter1 meter2 meter3"
    for (scene in scenes.split(" ")) {
        simulate(scene,20,2,false)
        simulate(scene,20,2,true)
        simulate(scene,30,4,true)
    }
}
