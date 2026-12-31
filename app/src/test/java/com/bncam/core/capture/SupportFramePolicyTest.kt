package com.bncam.core.capture

import org.junit.Assert.*
import org.junit.Test

class SupportFramePolicyTest {
    @Test fun disabledCannotStartSupportPromptOrReuseSavedBias() {
        for (bias in SupportFramePolicy.choices) {
            assertNull(SupportFramePolicy.activeBias("Disabled", bias))
            assertNull(SupportFramePolicy.activeBias(null, bias))
            assertEquals(bias, SupportFramePolicy.activeBias("Enabled", bias))
        }
        assertEquals("Auto", SupportFramePolicy.activeBias("Enabled", null))
        assertEquals("Auto", SupportFramePolicy.activeBias("Enabled", "unsupported"))
    }

    @Test fun requestsAreQueuedBeforeWaitingAndReportedInOrder() = kotlinx.coroutines.runBlocking {
        val events = mutableListOf<Long>()
        val submitted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val result = kotlinx.coroutines.withTimeout(2000L) {
            SupportFramePolicy.collect(listOf(10L, 80L), 4) { time ->
                events.add(time)
                if (time == 10L) submitted.await() else submitted.complete(Unit)
                events.add(-time)
                time.toString()
            }
        }
        assertEquals(listOf(10L,80L,-80L,-10L),events)
        assertEquals(listOf("10","80"),result)
        events.clear()
        SupportFramePolicy.collect(listOf(10L,80L),3) {
            events.add(it)
            kotlinx.coroutines.yield()
            events.add(-it)
            "ok"
        }
        assertEquals(listOf(10L,-10L,80L,-80L),events)
    }

    @Test fun durationAndBias() {
        fun plan(bias:String, clip:Double=0.0,ns:Long=10_000_000L) =
            SupportFramePolicy.durations(bias,ns,10000,100_000_000,.5,clip,RawFlickerConstraint())
        assertEquals(listOf(30_000_000L),plan("Shadow"))
        assertEquals(listOf(2_500_000L),plan("Clipping"))
        assertEquals(plan("Clipping")+plan("Shadow"),plan("+1"))
        assertEquals(plan("Shadow"),plan("Auto"))
        assertEquals(plan("Clipping"),plan("Auto",.2))
        assertTrue(plan("Shadow",ns=80_000_000).isEmpty())
        assertTrue(plan("Clipping",ns=10_000).isEmpty())
        assertEquals(plan("Clipping",ns=80_000_000),plan("+1",ns=80_000_000))
        assertEquals(plan("Shadow",ns=10_000),plan("+1",ns=10_000))
    }
}
