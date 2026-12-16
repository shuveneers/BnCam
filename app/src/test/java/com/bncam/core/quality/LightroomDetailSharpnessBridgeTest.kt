package com.bncam.core.quality

import com.bncam.data.settings.ProfileDetailDefaults
import org.junit.Assert.assertEquals
import org.junit.Test

class LightroomDetailSharpnessBridgeTest {
    @Test
    fun `profile detail defaults remain stable`() {
        val settings = ProfileDetailTuning().sanitized()
        assertEquals(ProfileDetailDefaults.AMOUNT, settings.amount, 0f)
        assertEquals(ProfileDetailDefaults.EDGE_SHARPNESS, settings.edge, 0f)
        assertEquals(ProfileDetailDefaults.DETAIL, settings.detail, 0f)
        assertEquals(ProfileDetailDefaults.ANTI_ZIPPER, settings.antiZipper, 0f)
    }

    @Test
    fun `amount zero remains a valid hard off request`() {
        val settings = ProfileDetailTuning(amount = 0f).sanitized()
        assertEquals(0f, settings.amount, 0f)
    }

    @Test
    fun `detail controls clamp to profile ranges`() {
        val settings = ProfileDetailTuning(
            amount = 2f,
            edge = 8f,
            detail = -2f,
            antiZipper = 4f
        ).sanitized()
        assertEquals(1f, settings.amount, 0f)
        assertEquals(1f, settings.edge, 0f)
        assertEquals(-1f, settings.detail, 0f)
        assertEquals(1f, settings.antiZipper, 0f)
    }

    @Test
    fun `non finite values sanitize to profile defaults`() {
        val settings = ProfileDetailTuning(
            amount = Float.NaN,
            edge = Float.POSITIVE_INFINITY,
            detail = Float.NEGATIVE_INFINITY,
            antiZipper = Float.NaN
        ).sanitized()
        assertEquals(ProfileDetailDefaults.AMOUNT, settings.amount, 0f)
        assertEquals(ProfileDetailDefaults.EDGE_SHARPNESS, settings.edge, 0f)
        assertEquals(ProfileDetailDefaults.DETAIL, settings.detail, 0f)
        assertEquals(ProfileDetailDefaults.ANTI_ZIPPER, settings.antiZipper, 0f)
    }
}
