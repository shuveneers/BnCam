package com.bncam.core.quality

import org.junit.Assert.*
import org.junit.Test

class NeutralYuvToneMapperTest {
    @Test fun cameraToneIsPreservedAcrossEveryCode() {
        assertArrayEquals(IntArray(256) { it }, NeutralYuvToneMapper.buildLut())
        for (code in 0..255) {
            val value = code / 255f
            assertEquals(value, NeutralYuvToneMapper.map(value), 0f)
        }
    }

    @Test fun rangeIsBoundedWithoutLiftingBlackOrReducingWhite() {
        assertEquals(0f, NeutralYuvToneMapper.map(-.1f), 0f)
        assertEquals(1f, NeutralYuvToneMapper.map(1.1f), 0f)
        assertTrue(NeutralYuvToneMapper.toneModeDescription().contains("rawToneDefaultsUsed=false"))
    }
}
