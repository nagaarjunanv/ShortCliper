package com.digiclips.pro

import com.digiclips.pro.audio.SherpaTimingHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaTimingTest {
    @Test
    fun usesRealTokenTimestampsWhenProvided() {
        val tokens = arrayOf(" hello", " world")
        val timestamps = floatArrayOf(0.2f, 0.9f)
        val (cues, exact) = SherpaTimingHelper.buildWordCuesFromResult("hello world", tokens, timestamps, 16000L, 32000)
        assertTrue(exact)
        assertEquals(2, cues.size)
        assertFalse(cues[0].isEstimatedTiming)
        assertEquals(1_200_000L, cues[0].startUs)
    }

    @Test
    fun flagsEstimatedTimingWhenModelReturnsNoTimestamps() {
        val (cues, exact) = SherpaTimingHelper.buildWordCuesFromResult("hello hello world", emptyArray(), FloatArray(0), 0L, 32000)
        assertFalse(exact)
        assertEquals(2, cues.size) // repeated "hello" deduplicated
        assertTrue(cues.all { it.isEstimatedTiming })
    }
    @Test
    fun finalWordDoesNotRemainVisibleUntilVadSegmentEnd() {
        val tokens = arrayOf(" hello", " world")
        val timestamps = floatArrayOf(0.2f, 0.9f)
        val (cues, _) = SherpaTimingHelper.buildWordCuesFromResult("hello world", tokens, timestamps, 0L, 48_000)
        assertEquals(2, cues.size)
        assertTrue(cues.last().endUs - cues.last().startUs <= 750_000L)
        assertTrue(cues.last().endUs < 3_000_000L)
    }

}
