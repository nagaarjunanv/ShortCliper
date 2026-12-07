package com.digiclips.pro

import com.digiclips.pro.ai.TimedCaptionEvent
import com.digiclips.pro.ai.YouTubeCaptionCueAdapter
import org.junit.Assert.*
import org.junit.Test

class YouTubeCaptionCueAdapterTest {
    @Test fun convertsTimestampedCaptionSegmentsToEstimatedWordCues() {
        val result = YouTubeCaptionCueAdapter.toWordCues(
            listOf(TimedCaptionEvent(1_000, 2_500, "Wait this is actually funny"))
        )
        assertEquals(5, result.cues.size)
        assertEquals("Wait", result.cues.first().word)
        assertTrue(result.cues.all { it.isEstimatedTiming && it.endUs > it.startUs })
        assertEquals(1_000L, result.speechIntervals.single().startMs)
    }

    @Test fun ignoresEmptyCaptionEvents() {
        val result = YouTubeCaptionCueAdapter.toWordCues(listOf(TimedCaptionEvent(0, 0, "   ")))
        assertTrue(result.cues.isEmpty())
        assertTrue(result.speechIntervals.isEmpty())
    }
}
