package com.bncam.core.runners

import com.bncam.core.buffer.ZslFramePair
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameSelectionQualityTest {
    @Test
    fun clippingScoreBreaksOtherwiseEqualCandidateTie() {
        val clipped = candidate(index = 0, clippingScore = 0.05)
        val protected = candidate(index = 1, clippingScore = 0.95)

        val result = FrameSelectionEngine.selectBestCandidate(
            candidates = listOf(clipped, protected),
            freshnessWindowMs = 350.0
        )

        assertEquals(1, result.selected.candidate.index)
    }

    @Test
    fun darkerOlderFrameCannotWinByProtectingTheScreen() {
        val room = candidate(0,.01).copy(exposureProduct=2e10,evScore=.2)
        val darker = candidate(1,.99).copy(exposureProduct=1e10,deltaMs=-21.0,evScore=.99)
        for (pair in listOf(listOf(room,darker),listOf(darker,room))) {
            val result = FrameSelectionEngine.selectBestCandidate(pair,350.0)
            assertEquals(0,result.selected.candidate.index)
        }
        // An intentional decrease in exposure must be respected just as well.
        val recent = darker.copy(deltaMs=-19.0,clippingScore=.01,evScore=.2)
        val older = room.copy(clippingScore=.99,evScore=.99)
        assertEquals(1,FrameSelectionEngine.selectBestCandidate(listOf(older,recent),350.0).selected.candidate.index)
    }

    private fun candidate(index: Int, clippingScore: Double) = HeuristicCandidate(
        frame = ZslFramePair(),
        index = index,
        timestampNs = 1_000L + index,
        deltaMs = -20.0,
        sharpnessScore = 0.75,
        motionScore = 0.8,
        evScore = 0.75,
        alignabilityScore = 0.8,
        clippingScore = clippingScore,
        isStable = true,
        metadataComplete = true,
        aeState = 2,
        awbState = 2,
        focusState = 2
    )
}
