package com.digiclips.pro

import com.digiclips.pro.ai.CaptionCueTiming
import com.digiclips.pro.video.WordCue
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionCueTimingTest {
    @Test
    fun captionsAreHiddenBeforeSpeechDuringGapsAndAtEndBoundary() {
        val cues = listOf(
            WordCue("HELLO", 1_000_000L, 1_300_000L),
            WordCue("THERE", 1_400_000L, 1_700_000L)
        )
        assertEquals(-1, CaptionCueTiming.activeIndex(cues, 999_999L))
        assertEquals(0, CaptionCueTiming.activeIndex(cues, 1_000_000L))
        assertEquals(-1, CaptionCueTiming.activeIndex(cues, 1_300_000L))
        assertEquals(1, CaptionCueTiming.activeIndex(cues, 1_400_000L))
        assertEquals(-1, CaptionCueTiming.activeIndex(cues, 1_700_000L))
    }

    @Test
    fun groupedCaptionsRestartAfterMeaningfulPause() {
        val cues = listOf(
            WordCue("ONE", 0L, 200_000L),
            WordCue("TWO", 250_000L, 450_000L),
            WordCue("THREE", 1_000_000L, 1_200_000L)
        )
        assertEquals(0, CaptionCueTiming.visibleStartIndex(cues, 1, false))
        assertEquals(2, CaptionCueTiming.visibleStartIndex(cues, 2, false))
        assertEquals(2, CaptionCueTiming.visibleStartIndex(cues, 2, true))
    }

    @Test
    fun playbackSpeedScalesCaptionTimeline() {
        val cues = listOf(WordCue("FAST", 1_000_000L, 2_000_000L))
        assertEquals(-1, CaptionCueTiming.activeIndex(cues, 499_999L, 2f))
        assertEquals(0, CaptionCueTiming.activeIndex(cues, 500_000L, 2f))
        assertEquals(-1, CaptionCueTiming.activeIndex(cues, 1_000_000L, 2f))
    }
}
