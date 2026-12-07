package com.digiclips.pro

import com.digiclips.pro.ai.CueClipper
import com.digiclips.pro.video.WordCue
import org.junit.Assert.assertEquals
import org.junit.Test

class CueClipperTest {
    @Test
    fun selectsIntersectingCuesAndComputesRelativeTimestamps() {
        val cues = listOf(
            WordCue("before", 1_000_000L, 4_000_000L),
            WordCue("crossing_start", 4_500_000L, 5_800_000L),
            WordCue("inside", 6_000_000L, 7_000_000L),
            WordCue("crossing_end", 9_500_000L, 11_000_000L),
            WordCue("after", 12_000_000L, 13_000_000L)
        )
        val clipped = CueClipper.clipCuesToWindow(cues, clipStartMs = 5_000L, clipEndMs = 10_000L)
        assertEquals(3, clipped.size)
        assertEquals("crossing_start", clipped[0].word)
        assertEquals(0L, clipped[0].startUs)
        assertEquals(800_000L, clipped[0].endUs)
        assertEquals("inside", clipped[1].word)
        assertEquals(1_000_000L, clipped[1].startUs)
        assertEquals("crossing_end", clipped[2].word)
        assertEquals(5_000_000L, clipped[2].endUs)
    }
}
