package com.bncam.ui.screens.capture

import com.bncam.core.quality.RawColorHistory
import org.junit.Assert.*
import org.junit.Test

class RawPreviewColorWindowTest {
    private val window = RawPreviewColorWindow()
    private val history = RawColorHistory()
    private val source = ViewfinderEffectiveSource.RAW_SENSOR
    private val t = RawColorHistory.Frame("wide", 4, 800_000_000L, 400, 8_000_000L)
    private fun frame(ms: Int) = t.copy(timestamp = t.timestamp + ms * 1_000_000L)
    private val cool = floatArrayOf(2.008789f, 1f, 1f, 1.7167969f)
    private val warm = floatArrayOf(2.27832f, 1f, 1f, 1.50684f)
    private val first = floatArrayOf(1.2f,-.2f,0f,0f,1f,0f,0f,-.1f,1.1f)
    private val second = floatArrayOf(1.5f,-.5f,0f,0f,1f,0f,0f,-.2f,1.2f)

    private fun observe(ms: Int, wb: FloatArray, ccm: FloatArray, trusted: Boolean = true): RawColorHistory.Decision {
        val f = frame(ms)
        history.observe(f, wb, ccm, trusted)
        window.record(f, source, wb, ccm, trusted)
        return window.select(f, source, true, history.recent(f, wb, ccm))
    }

    private fun delayed(f: RawColorHistory.Frame, stream: ViewfinderEffectiveSource = source): RawColorHistory.Decision {
        val render = f.copy(iso = 0, exposureNs = 0)
        return window.select(render, stream, false, history.recent(render, null, null))
    }

    @Test fun delayedMetadataUsesCompletePairButNeverChangesCaptureEvidence() {
        observe(0, warm, second)
        val f = frame(40).copy(iso = 0, exposureNs = 0)
        val original = history.recent(f, null, null)
        assertEquals("DISPLAY_CONFIG", history.forDisplay(original, cool, first, null, null, false).owner)
        val display = delayed(f)
        assertEquals(RawPreviewColorWindow.RECENT, display.owner)
        assertEquals(t.timestamp, display.timestamp)
        assertArrayEquals(warm, display.gains, 0f)
        assertArrayEquals(second, display.matrix, 0f)
        assertFalse(display.paired)
        assertFalse(display.exactGains)
        assertEquals("SCENE_FALLBACK", history.recent(f, null, null).owner)
        assertEquals(1, history.snapshot(t.sensor, t.generation)!!.pairs.size)
    }

    @Test fun unstableStartupUsesOneRealPairUntilNewPairIsConfirmed() {
        val outputs = listOf(cool,warm,cool,warm,cool,warm,warm,warm).mapIndexed { i,g ->
            observe(33*i, g, if (g === cool) first else second, trusted = false)
        }
        assertEquals(1, outputs.zipWithNext().count { (a,b) -> !a.gains!!.contentEquals(b.gains!!) })
        for (z in outputs.dropLast(1)) {
            assertArrayEquals(cool,z.gains,0f)
            assertArrayEquals(first,z.matrix,0f)
        }
        assertEquals(RawPreviewColorWindow.SETTLING,outputs[1].owner)
        assertEquals("CAMERA2_EXACT",outputs.last().owner)
        assertArrayEquals(second,outputs.last().matrix,0f)
        assertTrue(history.snapshot(t.sensor,t.generation)!!.pairs.isEmpty())
    }

    @Test fun reusingALateObservationDoesNotCountAsMoreConfirmations() {
        observe(0,cool,first)
        observe(33,warm,second)
        repeat(5) { assertArrayEquals(cool,delayed(frame(40+it)).gains,0f) }
        assertArrayEquals(cool,observe(66,warm,second).gains,0f)
        assertArrayEquals(warm,observe(99,warm,second).gains,0f)
        assertArrayEquals(cool,delayed(frame(70)).gains,0f)
        assertArrayEquals(warm,delayed(frame(100)).gains,0f)
    }

    @Test fun currentTrustedPairWinsAfterStartupAndSmallChangesPassImmediately() {
        observe(0,cool,first)
        val small = cool.copyOf().apply { this[0] += .02f }
        assertEquals("CAMERA2_EXACT",observe(30,small,first).owner)
        observe(2499,cool,first)
        assertArrayEquals(warm,observe(2500,warm,second).gains,0f)
        assertArrayEquals(cool,observe(2533,cool,first).gains,0f)
    }

    @Test fun diagnosticFollowsPublicationAndSurvivesOnlyWithinOneRoute() {
        observe(0,cool,first)
        fun trace(ms: Int) = window.startup(frame(ms),source,RawPreviewColorWindow.RECENT,t.timestamp,cool)
        assertEquals("0,D,40,2008,1716|",trace(40))
        val s = trace(85)
        assertEquals("0,D,40,2008,1716|45,D,85,2008,1716|",s)
        assertEquals(s,trace(83))
        assertEquals(s,trace(3000))
        assertNull(window.startup(frame(3010),ViewfinderEffectiveSource.RAW10,"DISPLAY_CONFIG",0L,cool))
        window.clear()
        assertNull(trace(3200))
    }

    @Test fun stableMatrixChangeIsHeldWithItsGainsAndExpiresEvenDuringSearch() {
        observe(0,cool,first)
        assertArrayEquals(first,observe(80,cool,second,false).matrix,0f)
        assertArrayEquals(first,observe(160,warm,second,false).matrix,0f)
        assertArrayEquals(second,observe(270,cool,second,false).matrix,0f)
    }

    @Test fun noCrossingTimeSensorSessionFormatOrFlash() {
        observe(0,cool,first)
        assertNull(delayed(frame(-1)).gains)
        assertNull(delayed(frame(251)).gains)
        assertNull(delayed(frame(1).copy(sensor = "tele")).gains)
        assertNull(delayed(frame(1).copy(generation = 5)).gains)
        assertNull(delayed(frame(1),ViewfinderEffectiveSource.RAW10).gains)
        assertNull(delayed(frame(1).copy(flash = true)).gains)
        window.record(frame(20).copy(flash = true),source,warm,second,true)
        assertNull(delayed(frame(25)).gains)
        assertArrayEquals(warm,observe(30,warm,second).gains,0f)
        window.clear()
        assertNull(delayed(frame(60)).gains)
    }

    @Test fun partialResultsBreakTheChainAndLateOldCallbacksCannotRollBack() {
        observe(0,cool,first)
        window.record(frame(12),source,warm,null,true)
        assertNull(delayed(frame(20)).gains)
        observe(35,warm,second)
        window.record(frame(26),source,cool,first,true)
        assertArrayEquals(warm,delayed(frame(36)).gains,0f)
        window.record(frame(50),source,warm,FloatArray(9),true)
        assertNull(delayed(frame(51)).gains)
        window.record(frame(52),source,FloatArray(4) { Float.NaN },first,true)
        assertNull(delayed(frame(53)).gains)
    }

    @Test fun raw10StartsWithItsOwnPairAndCannotBeResetByPreviousGeneration() {
        observe(0,cool,first)
        val ten = ViewfinderEffectiveSource.RAW10
        val f = t.copy(sensor="tele",generation=5)
        window.record(f,ten,warm,second,true)
        window.record(frame(22),source,cool,first,true)
        val next = f.copy(timestamp = f.timestamp+1000L)
        val pair = delayed(next,ten)
        assertArrayEquals(warm,pair.gains,0f)
        pair.gains!![0] = 4f
        assertArrayEquals(warm,delayed(next,ten).gains,0f)
        assertNull(delayed(frame(32)).gains)
    }
}
