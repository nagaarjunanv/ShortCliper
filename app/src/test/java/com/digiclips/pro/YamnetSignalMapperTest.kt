package com.digiclips.pro

import com.digiclips.pro.ai.YamnetSignalMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YamnetSignalMapperTest {
    @Test fun laughterClassesBecomeTimestampedLaughterSignals() {
        val scores = FloatArray(521)
        scores[13] = 0.71f
        val signals = YamnetSignalMapper.map(scores, 160_000L)
        assertEquals(1, signals.size)
        assertEquals("laughter", signals.single().kind)
        assertEquals(10_000L, signals.single().startMs)
        assertTrue(signals.single().confidence > 0f)
    }

    @Test fun applauseAndVocalReactionsRemainDistinct() {
        val scores = FloatArray(521)
        scores[62] = 0.68f
        scores[39] = 0.74f
        val signals = YamnetSignalMapper.map(scores, 0L)
        assertTrue(signals.any { it.kind == "applause" })
        assertTrue(signals.any { it.kind == "vocal_reaction" })
    }

    @Test fun lowConfidenceNoiseDoesNotCreateEvents() {
        val scores = FloatArray(521)
        scores[13] = 0.08f
        scores[62] = 0.10f
        assertTrue(YamnetSignalMapper.map(scores, 0L).isEmpty())
    }
}
