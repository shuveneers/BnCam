package com.bncam.ui.screens.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreviewGpuInteropStateMachineTest {
    @Test fun fallbackIsStickyUntilThePipelineOrEglGenerationChanges() {
        for (boundary in listOf(2 to 1, 1 to 2)) {
            for (permanent in listOf(false, true)) {
                val state = RawPreviewGpuInteropController()
                assertEquals(RawPreviewGpuUseDecision.PROBE_ALLOWED, state.decision(1, 1, true, ""))
                assertTrue(state.beginProbe(1, 1))
                assertTrue(state.markGpuActive(1, 1))
                assertTrue(state.markFailure(1, 1, "egl", permanent))
                assertFalse(state.markGpuActive(1, 1))
                repeat(30) {
                    assertEquals(RawPreviewGpuUseDecision.CPU_FALLBACK, state.decision(1, 1, true, ""))
                }
                val (camera, egl) = boundary
                assertEquals(RawPreviewGpuUseDecision.PROBE_ALLOWED, state.decision(camera, egl, true, ""))
                assertTrue(state.beginProbe(camera, egl))
                assertFalse(state.beginProbe(camera, egl))
                assertTrue(state.markGpuActive(camera, egl))
                assertFalse(state.markFailure(1, 1, "stale", false))
                assertEquals(RawPreviewGpuUseDecision.GPU_ACTIVE, state.decision(camera, egl, true, ""))
            }
        }
    }

    @Test fun missingCapabilitiesDoNotConsumeTheFirstProbe() {
        val state = RawPreviewGpuInteropController()
        assertEquals(RawPreviewGpuUseDecision.CPU_FALLBACK, state.decision(1, 1, false, "warming"))
        assertEquals(RawPreviewGpuUseDecision.PROBE_ALLOWED, state.decision(1, 1, true, ""))
        assertTrue(state.beginProbe(1, 1))
    }

    @Test fun interruptedFirstFrameCannotBlockNewSubmissions() {
        val controller = RawPreviewGpuInteropController()
        fun decide() = controller.decision(12, 4, true, "")
        assertEquals(RawPreviewGpuUseDecision.PROBE_ALLOWED, decide())
        assertTrue(controller.beginProbe(12, 4))
        controller.recoverAbandonedProbe(hasNativeOwner = true)
        assertFalse(controller.beginProbe(12, 4))
        controller.recoverAbandonedProbe(hasNativeOwner = false)
        assertEquals(RawPreviewGpuUseDecision.PROBE_ALLOWED, decide())
        assertTrue(controller.beginProbe(12, 4))
        controller.markGpuActive(12, 4)
        controller.recoverAbandonedProbe(hasNativeOwner = false)
        assertEquals(RawPreviewGpuUseDecision.GPU_ACTIVE, decide())
        controller.markFailure(12, 4, "failed import", true)
        controller.recoverAbandonedProbe(hasNativeOwner = false)
        assertEquals(RawPreviewGpuUseDecision.CPU_FALLBACK, decide())
    }
}
