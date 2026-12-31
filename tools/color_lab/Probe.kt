import com.bncam.core.quality.*
import com.bncam.core.capture.*

fun main() {
    val e = RawColorTransformEngine
    println("d50 " + e.xyzD50ToLinearSrgbMatrix().joinToString(" "))
    val m=floatArrayOf(1.13f,-.21f,.08f,-.07f,1.26f,-.19f,.04f,-.37f,1.33f)
    for (i in 0..2) println("basis " + e.multiplyMatrixVector(m,FloatArray(3){if(it==i)1f else 0f}).joinToString(" "))
    val f=RawColorHistory.Frame("main",4,500_000_000L,100,10_000_000)
    val g=floatArrayOf(1.42321f,1f,1f,2.51388f)
    val p=listOf(RawColorHistory.Pair(f.copy(timestamp=300_000_000L),g,m))
    val routes=listOf(f,f,f.copy(sensor="tele"),f.copy(generation=5),f.copy(timestamp=550_000_001),f.copy(flash=true))
    routes.forEachIndexed { i,r -> println("owner "+RawColorHistory.resolve(r,g,if(i==0)m else null,p).owner) }
    println("owner "+RawColorHistory.resolve(f,null,null,emptyList()).owner)
    check(RawColorHistory.resolve(f,null,m,emptyList()).matrix == null)
    val cache=RawColorHistory()
    cache.observe(f,g,m,true)
    check(cache.snapshot("tele",4)==null)
    cache.observe(f.copy(sensor="tele"),null,null,true)
    check(cache.snapshot("main",4)==null)
    cache.observe(f.copy(generation=5),null,null,true)
    cache.observe(f,g,m,true)
    check(cache.snapshot("main",5)!!.pairs.isEmpty())
    for (s in generateSequence(::readLine)) {
        val a=s.split(" ").map { it.toFloat() }.toFloatArray()
        when(a.size) {
          2 -> {
            val meter=DefaultRawMeteringSnapshot(1,"lab",a[1],a[0],10000,1L,0L,DefaultRawMeteringFreshness.FRESH,true,"lab")
            val t=DefaultRawExposureTargetModel.resolve(.18f,meter,1000000000.0)!!
            val b=ExposureBounds(50,6400,10000L,100000000L)
            val prev=DefaultRawShutterManualFallbackPolicy.initial(1e9,.18f,25000000L,b)!!
            val step=DefaultRawShutterManualFallbackPolicy.adapt(prev,a[1],a[0],25000000L,b)
            println("ae "+t.highlightProtectionEv+" "+t.finalExposureProduct/1e9+" "+step.lastCorrectionEv+" "+step.exposureTimeNs+" "+step.sensitivityIso)
          }
          256 -> {
            val empty=IntArray(64)
            val h=a.map { it.toInt() }.toIntArray()
            val s=ExposureStatistics("raw",empty,empty,empty,empty,h.sum(),0f,0f,0f,0f,0f,null,h)
            println("meter "+s.exposureControllerLuma())
          }
          18, 25 -> println("static "+(e.resolveActualSensorForwardMatrixToLinearSrgb(
              a.take(9).toFloatArray(),a.sliceArray(9..17), if (a.size == 25) a.sliceArray(18..21) else null,
              if (a.size == 25) a.sliceArray(22..24) else floatArrayOf(1f,1f,1f)).values?.joinToString(" ")?:"rejected"))
        }
    }
}
