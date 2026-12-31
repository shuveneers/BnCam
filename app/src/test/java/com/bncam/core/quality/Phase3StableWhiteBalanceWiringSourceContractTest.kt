package com.bncam.core.quality

import org.junit.Assert.*
import org.junit.Test

class Phase3StableWhiteBalanceWiringSourceContractTest {
    @Test fun stableGainsAndGreenRatioUseTheSameSnapshot() {
        val history = RawColorHistory()
        val frame = RawColorHistory.Frame("wide", 4, 400000000L, 400, 8000000L)
        val gains = floatArrayOf(1.42321f, 1.02f, 0.98f, 2.51388f)
        val matrix = floatArrayOf(1.2f,-.2f,0f,0f,1f,0f,0f,-.1f,1.1f)
        history.observe(frame, gains, matrix, true)
        val snapshot = history.snapshot("wide",4)!!
        gains.fill(1f)
        matrix.fill(0f)
        val selected = frame.copy(timestamp = frame.timestamp + 30000000L)
        val capture = RawColorHistory.resolve(selected, null, null, snapshot.pairs)
        val preview = history.recent(selected, null, null)
        assertEquals("CAMERA2_RECENT", capture.owner)
        assertArrayEquals(capture.gains, preview.gains, 0f)
        assertArrayEquals(capture.matrix, preview.matrix, 0f)
        assertEquals(1.02f / 0.98f, capture.gains!![1] / capture.gains!![2], 0f)
        assertEquals(1.2f, capture.matrix!![0], 0f)
    }
}
